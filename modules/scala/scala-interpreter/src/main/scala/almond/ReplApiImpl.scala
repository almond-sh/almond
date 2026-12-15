package almond

import almond.api.JupyterApi
import almond.display.ResultDisplay
import almond.interpreter.ExecuteError
import almond.interpreter.api.{DisplayData, OutputHandler}
import ammonite.repl.api.{FrontEnd, ReplLoad}
import ammonite.repl.{FullReplAPI, SessionApiImpl}
import ammonite.runtime.Storage
import ammonite.util.{Colors, CompilationError, Ref, Res}
import ammonite.util.Util.normalizeNewlines
import fansi.Attr
import jupyter.{Displayer, Displayers}
import pprint.{TPrint, TPrintColors}

import scala.collection.mutable
import scala.reflect.{ClassTag, classTag}

/** Actual [[ammonite.repl.api.ReplAPI]] instance */
final class ReplApiImpl(
  execute0: Execute,
  storage: Storage,
  colors0: Ref[Colors],
  ammInterp: => ammonite.interp.Interpreter,
  sess0: SessionApiImpl,
  outputStyle: () => OutputStyle = () => OutputStyle.Default
) extends ammonite.repl.ReplApiImpl { self =>

  private val defaultDisplayer = Displayers.registration().find(classOf[almond.ReplApiImpl.Foo])

  // Defer rendering (including rich displays and update subscriptions) until
  // combinePrints selects the value to display. Earlier values still execute.
  private class ValuePrinter(render: () => Iterator[String]) extends Iterator[String] {
    private lazy val underlying = render()
    def force(): this.type      = { underlying; this }
    def hasNext: Boolean        = underlying.hasNext
    def next(): String          = underlying.next()
  }

  private[almond] def printValue(render: => Iterator[String]): Iterator[String] =
    if (outputStyle() == OutputStyle.Last) new ValuePrinter(() => render)
    else render

  // Names Ammonite gives to the results of bare expressions, like "res2" or "res2_1"
  private def isExpressionResultName(ident: String): Boolean =
    ReplApiImpl.isExpressionResultName(ident)

  // Whether values of type T are rendered via rich displays (almond.display.Display, jvm-repr)
  private def isRichDisplay[T](classTagT: ClassTag[T]): Boolean =
    classTagT != null && (
      classOf[almond.display.Display].isAssignableFrom(classTagT.runtimeClass) ||
      (Displayers.registration().find(classTagT.runtimeClass) ne defaultDisplayer)
    )

  // How values of type T are shown (see almond.display.ResultDisplay)
  private def resultDisplayMode[T](
    classTagT: ClassTag[T],
    expression: Boolean
  ): ResultDisplay.Mode =
    if (classTagT == null) ResultDisplay.Mode.Default
    else ResultDisplay.mode(classTagT.runtimeClass, expression)

  def printSpecial[T](
    value: => T,
    ident: String,
    custom: Option[String],
    onChange: Option[(T => Unit) => Unit],
    onChangeOrError: Option[(Either[Throwable, T] => Unit) => Unit],
    pprinter: Ref[pprint.PPrinter],
    updatableResultsOpt: Option[JupyterApi.UpdatableResults]
  )(implicit
    tprint: TPrint[T],
    tcolors: TPrintColors,
    classTagT: ClassTag[T]
  ): Option[Iterator[String]] =
    execute0.currentPublishOpt match {
      case None =>
        None
      case Some(p) =>
        val isExpr = isExpressionResultName(ident)
        val displayedOpt =
          resultDisplayMode(classTagT, isExpr) match {
            case ResultDisplay.Mode.Hidden => Some(Iterator())
            case ResultDisplay.Mode.Text   => None
            case ResultDisplay.Mode.Default =>
              displayRich(value, p, definition = !isExpr)(classTagT)
          }
        displayedOpt.orElse {
          for (
            updatableResults <- updatableResultsOpt
            if (onChange.nonEmpty && custom.isEmpty) || (onChangeOrError.nonEmpty && custom.nonEmpty)
          ) yield {

            // Pre-compute how many lines and how many columns the prefix of the
            // printed output takes, so we can feed that information into the
            // pretty-printing of the main body
            val prefix = new pprint.Truncated(
              Iterator(
                colors0().ident()(ident).render,
                ": ",
                implicitly[pprint.TPrint[T]].render(tcolors),
                " = "
              ),
              pprinter().defaultWidth,
              pprinter().defaultHeight
            )
            val output = mutable.Buffer.empty[fansi.Str]

            prefix.foreach(output.+=)

            val rhs = custom match {
              case None =>
                var currentValue = value // FIXME May be better to only hold weak references here
                //       (in case we allow to wipe previous values at some point)

                val id = updatableResults.updatable {
                  pprinter().tokenize(
                    currentValue,
                    height = pprinter().defaultHeight - prefix.completedLineCount,
                    initialOffset = prefix.lastLineLength
                  ).map(_.render).mkString
                }

                // Rendering the latest value of the variable (evaluating `value` again) rather than
                // the one passed to the listener: updates are coalesced and computed later on,
                // possibly from another thread, and only the latest value matters then.
                // This listener is called upon each change of the variable, which can happen
                // many times per second, so it has to be cheap.
                onChange.foreach(_ { value0 =>
                  if (value0 != currentValue) {
                    currentValue = value0
                    updatableResults.updateLazily(
                      id,
                      () =>
                        pprinter().tokenize(
                          value,
                          height = pprinter().defaultHeight - prefix.completedLineCount,
                          initialOffset = prefix.lastLineLength
                        ).map(_.render).mkString,
                      last = false
                    )
                  }
                })

                id

              case Some(s) =>
                val messageColor = Some(pprinter().colorLiteral)
                  .filter(_ == fansi.Attrs.Empty)
                  .getOrElse(fansi.Color.LightGray)

                val id = updatableResults.updatable {
                  messageColor(s).render
                }

                onChangeOrError.foreach(_ {
                  case Left(ex) =>
                    val messageColor = Some(pprinter().colorLiteral)
                      .filter(_ == fansi.Attrs.Empty)
                      .getOrElse(fansi.Color.LightGray)

                    val err =
                      ExecuteError.showException(
                        ex,
                        colors0().error(),
                        Attr.Reset,
                        colors0().literal()
                      )
                    val s =
                      messageColor("[last attempt failed]").render + System.lineSeparator() + err
                    updatableResults.update(id, s, last = false)
                  case Right(value0) =>
                    val s = pprinter().tokenize(
                      value0,
                      height = pprinter().defaultHeight - prefix.completedLineCount,
                      initialOffset = prefix.lastLineLength
                    )
                    updatableResults.update(id, s.map(_.render).mkString, last = true)
                })

                id
            }

            output.iterator.map(_.render) ++ Iterator(rhs)
          }
        }
    }

  /** Displays values that have a rich representation ([[almond.display.Display]] instances, and
    * values with a jvm-repr displayer) via `p`
    *
    * @return
    *   an empty iterator if the value was displayed, `None` if it doesn't have a rich
    *   representation
    */
  private def displayRich[T](value: => T, p: OutputHandler, definition: Boolean)(implicit
    classTagT: ClassTag[T]
  ): Option[Iterator[String]] = {
    val isUpdatableDisplay =
      classTagT != null &&
      classOf[almond.display.Display]
        .isAssignableFrom(classTagT.runtimeClass)

    val jvmReprDisplayer: Displayer[_] =
      if (classTagT == null) defaultDisplayer
      else Displayers.registration().find(classTagT.runtimeClass)

    val useJvmReprDisplay =
      jvmReprDisplayer ne defaultDisplayer

    if (isUpdatableDisplay) {
      val d = value.asInstanceOf[almond.display.Display]
      val alreadyDisplayed = definition && (d match {
        // Definitions of updatable displays that the cell already displayed, like `bar` in
        // `val bar = ProgressBar(0, 10); bar.display(); …`, aren't displayed again: displaying
        // them again would add a second output with the same display id, showing the state
        // the definition holds, rather than the latest one
        case u: almond.display.UpdatableDisplay => execute0.displayedInCurrentCell(u.displayId)
        case _                                  => false
      })
      if (!alreadyDisplayed)
        d.display()(p)
      Some(Iterator())
    }
    else if (useJvmReprDisplay) {
      import scala.jdk.CollectionConverters._
      val m = jvmReprDisplayer
        .asInstanceOf[Displayer[T]]
        .display(value)
        .asScala
      if (m == null) None
      else {
        p.display(
          DisplayData().withDetailedData(
            m.map { case (k, v) => (k, DisplayData.Value.String(v)) }.toMap
          )
        )
        Some(Iterator())
      }
    }
    else
      None
  }

  /** Prints a value alone, without a name or a type, like the Python kernel does for the last
    * expression of a cell
    */
  private[almond] def printValueOnly[T](value: => T)(implicit
    classTagT: ClassTag[T]
  ): Iterator[String] =
    // Like Ammonite, rely on the ClassTag rather than on the value to detect Unit
    if (classTagT == classTag[Unit]) Iterator()
    else
      resultDisplayMode(classTagT, expression = true) match {
        case ResultDisplay.Mode.Hidden =>
          Iterator()
        case mode =>
          execute0.currentPublishOpt
            .filter(_ => mode == ResultDisplay.Mode.Default)
            .flatMap(displayRich(value, _, definition = false))
            .getOrElse {
              pprinter().tokenize(value).map(_.render)
            }
      }

  def printer = execute0.printer

  def sess                     = sess0
  val prompt                   = Ref("nope")
  val frontEnd                 = Ref[FrontEnd](null)
  def lastException: Throwable = execute0.lastExceptionOpt.orNull
  def fullHistory              = storage.fullHistory()
  def history                  = execute0.history
  val colors                   = colors0
  def newCompiler()            = ammInterp.compilerManager.init(force = true)
  def _compilerManager         = ammInterp.compilerManager
  def fullImports              = ammInterp.predefImports ++ imports
  def imports                  = ammInterp.frameImports
  def usedEarlierDefinitions   = ammInterp.frameUsedEarlierDefinitions
  def width                    = 80
  def height                   = 80

  val load: ReplLoad =
    new ReplLoad {
      def apply(line: String) =
        // Not counted as cells, so that the cell calling repl.load gets the execution count
        // announced in its execute_input message
        ammInterp.processExec(
          line,
          execute0.currentNoHistoryLine + 1,
          () => execute0.incrementNoHistoryLineCount()
        ) match {
          case Res.Failure(s)      => throw new CompilationError(s)
          case Res.Exception(t, _) => throw t
          case _                   =>
        }

      def exec(path: java.nio.file.Path): Unit = {
        val file = os.Path(path, os.pwd)
        ammInterp.watch(file)
        apply(normalizeNewlines(os.read(file)))
      }
    }

  override protected[this] def internal0: FullReplAPI.Internal =
    new FullReplAPI.Internal {
      def pprinter = self.pprinter
      def colors   = self.colors

      val defaultDisplayer = Displayers.registration().find(classOf[ReplApiImpl.Foo])

      private val shouldUpdateLineSep = System.lineSeparator() != "\n"
      private val nl                  = System.lineSeparator()
      override def combinePrints(iters: Iterator[String]*): Iterator[String] = {
        val selected =
          if (outputStyle() == OutputStyle.Last) iters.collect { case p: ValuePrinter =>
            p
          }.takeRight(1)
          else iters
        super.combinePrints((
          if (shouldUpdateLineSep)
            // these iterators mostly contain strings generated by PPrint,
            // which uses solely "\n" as line ending
            selected.map(_.flatMap { elem =>
              elem.linesWithSeparators.flatMap { line =>
                if (line.endsWith("\n") && !line.endsWith(nl))
                  Iterator(line.stripSuffix("\n"), nl)
                else
                  Iterator(line)
              }
            })
          else
            selected
        ): _*)
      }

      override def print[T](
        value: => T,
        ident: String,
        custom: Option[String]
      )(implicit
        tprint: TPrint[T],
        tcolors: TPrintColors,
        classTagT: ClassTag[T]
      ): Iterator[String] = {
        val printer = printValue {
          // Passing the implicits explicitly - without `using`, that the oldest Scala 2 compilers
          // we're built with don't accept
          printSpecial(value, ident, custom, None, None, pprinter, None)(
            tprint,
            tcolors,
            classTagT
          ).getOrElse {
            super.print(value, ident, custom)(tprint, tcolors, classTagT)
          }
        }
        printer match {
          // With the "last" output style, bare expressions with a rich display, like
          // Markdown("…") or Html("…"), are still displayed (they're typically
          // written for their display), while still hiding earlier values
          case p: ValuePrinter
              if isExpressionResultName(ident) && isRichDisplay(classTagT) &&
              resultDisplayMode(classTagT, expression = true) == ResultDisplay.Mode.Default =>
            p.force()
          case _ =>
            printer
        }
      }
    }
}

object ReplApiImpl {
  private class Foo

  /** Allocation-free equivalent of `ident.matches("res\\d+(_\\d+)?")` */
  private[almond] def isExpressionResultName(ident: String): Boolean = {
    val len = ident.length
    if (len < 4 || ident.charAt(0) != 'r' || ident.charAt(1) != 'e' || ident.charAt(2) != 's')
      false
    else {
      var i = 3
      if (!isAsciiDigit(ident.charAt(i))) false
      else {
        while (i < len && isAsciiDigit(ident.charAt(i))) i += 1
        if (i == len) true
        else if (ident.charAt(i) != '_') false
        else {
          i += 1
          if (i >= len || !isAsciiDigit(ident.charAt(i))) false
          else {
            while (i < len && isAsciiDigit(ident.charAt(i))) i += 1
            i == len
          }
        }
      }
    }
  }

  private def isAsciiDigit(c: Char): Boolean = c >= '0' && c <= '9'
}
