package almond.amm

import ammonite.compiler.DefaultPreprocessor
import ammonite.util.Name
import fastparse.Parsed

import scala.reflect.internal.Flags
import scala.tools.nsc.{Global => G}

object AlmondPreprocessor {

  /** Code replacing a definition, `before + rhs + after`, with `rhs` on the same lines as in the
    * definition
    *
    * That way, the lines of the code that follows (and of `rhs`) are the same as in the user code,
    * in the byte code (where debuggers look for them) and in compilation errors.
    *
    * @param code
    *   the definition, like `var n = 0`
    * @param rhsIdx
    *   index in `code` from which `rhs` starts, maybe after whitespace or comments
    * @param rhs
    *   the right-hand side of the definition
    */
  def sameLines(code: String, rhsIdx: Int, rhs: String)(before: String, after: String): String = {
    // the RHS the parser captures can end with whitespace and new lines (statements in cells
    // aren't followed by separators), that we keep after `after`
    val rhs0     = rhs.reverse.dropWhile(_.isWhitespace).reverse
    val trailing = rhs.substring(rhs0.length)
    val start    = code.indexOf(rhs, rhsIdx)
    val newLinesBefore =
      if (start < 0) 0
      else code.substring(0, start).count(_ == '\n')
    val rest =
      if (start < 0) "\n"
      else code.substring(start + rhs.length)
    before + "\n" * newLinesBefore + rhs0 + after + trailing + rest
  }

  def customPprintSignature(
    ident: String,
    customMsg: Option[String],
    modOpt: Option[String],
    modErrOpt: Option[String]
  ) = {
    val customCode    = customMsg.fold("_root_.scala.None")(x => s"""_root_.scala.Some("$x")""")
    val modOptCode    = modOpt.fold("_root_.scala.None")(x => s"""_root_.scala.Some($x)""")
    val modErrOptCode = modErrOpt.fold("_root_.scala.None")(x => s"""_root_.scala.Some($x)""")
    s"""_root_.almond
       |  .api
       |  .JupyterAPIHolder
       |  .value
       |  .Internal
       |  .printOnChange($ident, ${fastparse.internal.Util.literalize(
        ident
      )}, $customCode, $modOptCode, $modErrOptCode)""".stripMargin
  }

}

class AlmondPreprocessor(
  parse: => String => Either[String, Seq[G#Tree]],
  autoUpdateLazyVals: Boolean,
  autoUpdateVars: Boolean,
  silentImports: Boolean,
  variableInspectorEnabled: () => Boolean,
  outputStyle: () => almond.OutputStyle,
  logCtx: almond.logger.LoggerContext,
  logCode: Boolean
) extends DefaultPreprocessor(parse) {

  // useful when debugging
  // this prints the code after pre-processing, that is the code that is actually passed to scalac for compilation
  private lazy val log = logCtx(getClass)
  override def transform(
    stmts: Seq[String],
    resultIndex: String,
    leadingSpaces: String,
    codeSource: ammonite.util.Util.CodeSource,
    indexedWrapperName: Name,
    imports: ammonite.util.Imports,
    printerTemplate: String => String,
    extraCode: String,
    skipEmpty: Boolean,
    markScript: Boolean,
    codeWrapper: ammonite.compiler.iface.CodeWrapper
  ) = {
    val printerTemplate0 =
      if (outputStyle() == almond.OutputStyle.Python)
        lastExpressionPrinter(stmts, resultIndex) match {
          case Some(printer) =>
            // the printers we get here only contain the variable inspector stuff
            (printers: String) =>
              printerTemplate(if (printers.isEmpty) printer else s"$printers, $printer")
          case None =>
            printerTemplate
        }
      else
        printerTemplate
    val r = super.transform(
      stmts,
      resultIndex,
      leadingSpaces,
      codeSource,
      indexedWrapperName,
      imports,
      printerTemplate0,
      extraCode,
      skipEmpty,
      markScript,
      codeWrapper
    )
    if (logCode)
      r.map { o =>
        val nl = System.lineSeparator()
        log.info(s"Compiling ${indexedWrapperName.encoded}.sc$nl---$nl${o.code}$nl---")
      }
    r
  }

  /** In the Python output style, code printing the result of the last statement, if it's an
    * expression and the cell doesn't end with a semicolon
    */
  private def lastExpressionPrinter(stmts: Seq[String], resultIndex: String): Option[String] =
    if (PythonOutputStyle.endsWithSemicolon(stmts.mkString)) None
    else {
      val it = stmts.indices.reverseIterator.flatMap { idx =>
        parse(stmts(idx)) match {
          case Right(trees) if trees.nonEmpty => Iterator.single((trees, idx))
          case _                              => Iterator.empty
        }
      }
      if (!it.hasNext) None
      else
        it.next() match {
          case (Seq(tree), idx) if isExpression(tree) =>
            Some(
              PythonOutputStyle.printerCode(PythonOutputStyle.resultName(
                resultIndex,
                idx,
                stmts.length
              ))
            )
          case _ => None
        }
    }

  /** Whether the Ammonite preprocessor handles a tree as an expression, whose result it puts in a
    * `res…` variable
    */
  private def isExpression(tree: G#Tree): Boolean =
    tree match {
      case _: G#ModuleDef | _: G#ClassDef | _: G#DefDef | _: G#TypeDef | _: G#ValDef |
          _: G#Import =>
        false
      case _ =>
        true
    }

  import AlmondPreprocessor._

  override protected def lazyValuePlaceholder: String = "[lazy]"

  val CustomLazyDef = Processor {
    case (_, code, t: G#ValDef)
        if autoUpdateLazyVals &&
        !DefaultPreprocessor.isPrivate(t) &&
        !t.name.decoded.contains("$") &&
        t.mods.hasFlag(Flags.LAZY) =>
      val (code0, modOpt) = fastparse.parse(code, AlmondParsers.PatVarSplitter(_)) match {
        case Parsed.Success((lhs, tpeOpt, (rhsIdx, rhs)), _) if lhs.startsWith("lazy val ") =>
          val mod     = Name.backtickWrap(t.name.decoded + "$value")
          val tpePart = tpeOpt.fold("")(t => "[" + t + "]")
          val c = sameLines(code, rhsIdx, rhs)(
            s"val $mod = new _root_.almond.api.internal.Lazy$tpePart(() => ",
            s"); import $mod.{value => ${Name.backtickWrap(t.name.decoded)}}"
          )
          (c, Some(mod + ".onChange"))
        case _ =>
          (code, None)
      }
      DefaultPreprocessor.Expanded(
        code0,
        Seq(customPprintSignature(
          Name.backtickWrap(t.name.decoded),
          Some(lazyValuePlaceholder),
          None,
          modOpt
        ))
      )
  }

  val CustomVarDef = Processor {

    case (_, code, t: G#ValDef)
        if autoUpdateVars &&
        AlmondCompilerLifecycleManager.isAtLeast_2_12_7 && // https://github.com/scala/bug/issues/10886
        t.mods.hasFlag(Flags.MUTABLE) &&
        !DefaultPreprocessor.isPrivate(t) &&
        !t.name.decoded.contains("$") &&
        !t.mods.hasFlag(Flags.LAZY) =>
      val (code0, modOpt) = fastparse.parse(code, AlmondParsers.PatVarSplitter(_)) match {
        case Parsed.Success((lhs, tpeOpt, (rhsIdx, rhs)), _) if lhs.startsWith("var ") =>
          val mod     = Name.backtickWrap(t.name.decoded + "$value")
          val tpePart = tpeOpt.fold("")(t => "[" + t + "]")
          val c = sameLines(code, rhsIdx, rhs)(
            s"val $mod = new _root_.almond.api.internal.Modifiable$tpePart(",
            s"); import $mod.{value => ${Name.backtickWrap(t.name.decoded)}}"
          )
          (c, Some(mod + ".onChange"))
        case _ =>
          (code, None)
      }
      DefaultPreprocessor.Expanded(
        code0,
        Seq(customPprintSignature(Name.backtickWrap(t.name.decoded), None, modOpt, None))
      )

  }

  /** Whether a definition should be listed in the variable inspector
    *
    * Like the Ammonite preprocessor does for printing, private definitions and synthetic ones (like
    * the `x$1` val holding the tuple in `val (a, _) = (1, 2)`) are left aside. So are wildcard
    * vals, like `val _ = …`, that define a val named `_` in Scala 2.12.
    */
  private def isInspected(t: G#MemberDef): Boolean = {
    val name = t.name.decoded
    !DefaultPreprocessor.isPrivate(t) && name != "_" && !name.contains("$")
  }

  /** Code declaring the variable a statement defines to the variable inspector, if any
    *
    * Like the processors in `decls`, this is passed the code of the statement, then the name of the
    * variable an expression is assigned to (like `res2`), then the statement tree.
    */
  val extraCode: (String, String, G#Tree) => Option[String] = {
    case (_, _, t: G#ValDef) if isInspected(t) && !t.mods.hasFlag(Flags.LAZY) =>
      val ident = Name.backtickWrap(t.name.decoded)
      val extraCode0 =
        s"""_root_.almond
           |  .api
           |  .JupyterAPIHolder
           |  .value
           |  .Internal
           |  .declareVariable(${fastparse.internal.Util.literalize(ident)}, $ident)""".stripMargin
      Some(extraCode0)
    case (_, _, t: G#ValDef) if isInspected(t) && t.mods.hasFlag(Flags.LAZY) =>
      val ident = Name.backtickWrap(t.name.decoded)
      val extraCode0 =
        s"""_root_.almond
           |  .api
           |  .JupyterAPIHolder
           |  .value
           |  .Internal
           |  .declareVariable(${fastparse.internal.Util.literalize(
            ident
          )}, $ident, "$lazyValuePlaceholder")""".stripMargin
      Some(extraCode0)
    case (_, _, t: G#DefDef) =>
      if (isInspected(t) && t.tparams.isEmpty && t.vparamss.isEmpty) {
        val ident = Name.backtickWrap(t.name.decoded)
        val extraCode0 =
          s"""_root_.almond
             |  .api
             |  .JupyterAPIHolder
             |  .value
             |  .Internal
             |  .declareVariable(${fastparse.internal.Util.literalize(
              ident
            )}, $ident, "[def]")""".stripMargin
        Some(extraCode0)
      }
      else
        None
    case (_, _, _: G#ValDef)    => None
    case (_, _, _: G#ModuleDef) => None
    case (_, _, _: G#ClassDef)  => None
    case (_, _, _: G#TypeDef)   => None
    case (_, _, _: G#Import)    => None
    case (_, name, _)           =>
      // expression, assigned to a val named `name` by the Expr processor
      val extraCode0 =
        s"""_root_.almond
           |  .api
           |  .JupyterAPIHolder
           |  .value
           |  .Internal
           |  .declareVariable(${fastparse.internal.Util.literalize(name)}, $name)""".stripMargin
      Some(extraCode0)
  }

  val SilenceImport = Processor {
    case (_, code, _: G#Import) =>
      DefaultPreprocessor.Expanded(code, Seq("_root_.scala.Iterator[String]()"))
  }

  private val baseDecls = Seq[(String, String, G#Tree) => Option[DefaultPreprocessor.Expanded]](
    CustomLazyDef,
    CustomVarDef,
    // same as super.decls, but for Import / SilenceImport
    ObjectDef,
    ClassDef,
    TraitDef,
    DefDef,
    TypeDef,
    PatVarDef,
    if (silentImports) SilenceImport else Import,
    Expr
  )

  // the Ammonite preprocessor calls these with the code of the statement, then the name of the
  // variable an expression is assigned to (like `res2`), then the statement tree
  override val decls = baseDecls.map { f => (code: String, name: String, t: G#Tree) =>
    val resOpt =
      if (outputStyle() == almond.OutputStyle.Python)
        // nothing gets printed for individual statements - transform adds
        // a printer for the last expression of the cell
        f(code, name, t).map(_.copy(printer = Nil))
      else
        f(code, name, t)
    def withExtra = {
      val extraOpt = extraCode(code, name, t)
      (resOpt, extraOpt) match {
        case (None, _)         => None
        case (Some(res), None) => Some(res)
        case (Some(res), Some(extra)) =>
          Some(res.copy(printer = s"{ $extra; _root_.scala.Iterator[String]() }" +: res.printer))
      }
    }
    if (variableInspectorEnabled()) withExtra
    else resOpt
  }
}
