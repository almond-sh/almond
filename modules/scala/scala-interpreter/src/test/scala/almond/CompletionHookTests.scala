package almond

import almond.interpreter.{Completion, Interpreter}
import almond.protocol.Codecs.stringCodec
import almond.testkit.TestLogging.logCtx
import almond.TestUtil._
import com.github.plokhotnyuk.jsoniter_scala.core.readFromArray
import utest._

object CompletionHookTests extends TestSuite {

  // Hooks handling the cells starting with %%foo (and %%none for inspections), and throwing for
  // the ones starting with a "// throw" line
  private val predef =
    """import almond.api.JupyterApi
      |import almond.interpreter.api.DisplayData
      |
      |val fooCompletionHook: JupyterApi.CompletionHook = { (code: String, pos: Int) =>
      |  if (code.startsWith("%%foo\n")) {
      |    val start   = code.lastIndexWhere(c => !c.isLetter, pos - 1) + 1
      |    val prefix  = code.substring(start, pos)
      |    val matches = Seq("alpha", "alpine", "beta").filter(_.startsWith(prefix))
      |    Some(JupyterApi.CompletionHookResult(start, pos, matches, matches.map(_ => "keyword")))
      |  }
      |  else if (code.startsWith("// throw\n"))
      |    throw new Exception("thrown on purpose")
      |  else
      |    None
      |}
      |kernel.addCompletionHook(fooCompletionHook)
      |
      |val fooInspectionHook: JupyterApi.InspectionHook = {
      |  (code: String, pos: Int, detailLevel: Int) =>
      |    if (code.startsWith("%%foo\n"))
      |      Some(JupyterApi.InspectionHookResult(Some(
      |        DisplayData.text(s"foo at $pos, level $detailLevel")
      |      )))
      |    else if (code.startsWith("%%none\n"))
      |      Some(JupyterApi.InspectionHookResult(None))
      |    else if (code.startsWith("// throw\n"))
      |      throw new Exception("thrown on purpose")
      |    else
      |      None
      |}
      |kernel.addInspectionHook(fooInspectionHook)
      |""".stripMargin

  private def newInterpreter(): Interpreter =
    new ScalaInterpreter(
      params = interpreterParams.copy(predefCode = predef),
      logCtx = logCtx
    )

  private def types(res: Completion): Seq[(String, String)] =
    ujson.read(res.metadata.value).obj.get("_jupyter_types_experimental").toSeq.flatMap {
      types =>
        types.arr.map(entry => (entry("text").str, entry("type").str))
    }

  private def inspectionText(interpreter: Interpreter, code: String, pos: Int): Option[String] =
    interpreter.inspect(code, pos, detailLevel = 1)
      .flatMap(_.data.get("text/plain"))
      .map(raw => readFromArray(raw.value)(stringCodec))

  val tests = Tests {

    test("completion") {
      val interpreter = newInterpreter()

      test("from hook") {
        val code = "%%foo\nfoo al"
        val res  = interpreter.complete(code, code.length)
        assert(res.from == code.length - 2)
        assert(res.until == code.length)
        assert(res.completions == Seq("alpha", "alpine"))
        assert(types(res) == Seq("alpha" -> "Keyword", "alpine" -> "Keyword"))
      }

      test("no completions from hook") {
        // the hook claims the cell: no Scala completions either
        val code = "%%foo\nLis"
        val res  = interpreter.complete(code, code.length)
        assert(res.completions.isEmpty)
        assert(res.from == code.length)
        assert(res.until == code.length)
      }

      test("Scala completions in other cells") {
        assert(interpreter.complete("Lis", 3).completions.contains("List"))
      }

      test("throwing hook") {
        val code = "// throw\nLis"
        assert(interpreter.complete(code, code.length).completions.contains("List"))
      }

      test("removed hook") {
        val interpreter = newInterpreter()
        val code        = "%%foo\nal"
        assert(interpreter.complete(code, code.length).completions.contains("alpha"))
        val res = interpreter.execute("kernel.removeCompletionHook(fooCompletionHook)")
        assert(res.success)
        assert(!interpreter.complete(code, code.length).completions.contains("alpha"))
      }
    }

    test("inspection") {
      val interpreter = newInterpreter()

      test("from hook") {
        val res = inspectionText(interpreter, "%%foo\nalpha", 8)
        assert(res == Some("foo at 8, level 1"))
      }

      test("nothing from hook") {
        val code = "%%none\nList"
        assert(inspectionText(interpreter, code, code.length - 1).isEmpty)
      }

      test("Scala inspections in other cells") {
        assert(interpreter.inspect("List(1)", 2, detailLevel = 0).isDefined)
      }

      test("throwing hook") {
        val code = "// throw\nList(1)"
        assert(interpreter.inspect(code, code.length - 5, detailLevel = 0).isDefined)
      }
    }
  }

}
