package almond

import almond.directives.KernelOptions
import almond.interpreter.api.{DisplayData, ExecuteResult}
import almond.testkit.TestLogging.logCtx
import almond.TestUtil._
import com.github.plokhotnyuk.jsoniter_scala.core._
import utest._

/** Tests of `//> using python` / `//> using scalapy` (see `Execute.PythonHook`) */
object PythonDirectiveTests extends TestSuite {

  // Stands in for almond-scalapy, that kernels add automatically along with ScalaPy (the tests
  // have no automatic dependencies), and whose initPython actually loads Python
  private val fakeAlmondScalapy =
    """package almond
      |
      |package object scalapy {
      |  var initCalls = 0
      |  def initPython(autoBind: Boolean = false)(implicit kernel: almond.api.JupyterApi): Unit =
      |    initCalls += 1
      |}
      |""".stripMargin

  private def interpreter(): ScalaInterpreter = {
    val i = new ScalaInterpreter(
      params = interpreterParams,
      logCtx = logCtx
    )
    val res = i.execute(fakeAlmondScalapy)
    assert(res.success)
    i
  }

  private def text(value: String) = ExecuteResult.Success(DisplayData.text(value))

  val tests = Tests {
    test("loads ScalaPy, imports py, and calls initPython") {
      val i   = interpreter()
      val res = noCrLf(i.execute("//> using python\nclassOf[py.Any].getName"))
      assert(res == text("res2: String = \"me.shadaj.scalapy.py.Any\""))
      assert(noCrLf(i.execute("almond.scalapy.initCalls")) == text("res3: Int = 1"))
    }
    test("scalapy key, with a version") {
      val i = interpreter()
      assert(i.execute("//> using scalapy 0.5.3\nval name = classOf[py.Any].getName").success)
      assert(i.execute("//> using python").success)
      assert(noCrLf(i.execute("almond.scalapy.initCalls")) == text("res4: Int = 2"))
    }
    test("too many values") {
      val i   = interpreter()
      val res = i.execute("//> using python 0.5.3 0.5.2")
      assert(!res.success)
      assert(res.asError.exists(_.message.contains("Expected at most one value")))
    }
    // Upfront kernel options (like those of the launcher) are loaded with the same hook, via
    // KernelOptions.directives
    test("kernel options") {
      val options = KernelOptions.fromDirective("scalapy", Seq("0.5.3"))
      assert(options == KernelOptions(python = true, scalapyVersion = Some("0.5.3")))
      val json = writeToString(options)(KernelOptions.codec)
      assert(readFromString(json)(KernelOptions.codec) == options)
      assert(options.directives == Seq("python" -> Seq("0.5.3")))
      assert(KernelOptions(python = true).directives == Seq("python" -> Nil))
    }
  }
}
