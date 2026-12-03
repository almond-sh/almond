package almond.internals

import utest._

object CaptureImplTests extends TestSuite {

  val tests = Tests {
    test("output not ending with a new line") {
      val capture = new CaptureImpl(mirrorToConsole = false)
      val out     = new StringBuilder
      val err     = new StringBuilder

      capture(out.append(_), err.append(_)) {
        print("a")
        System.out.print("b")
        System.out.write('c')
        System.err.write('d')
      }

      assert(out.toString == "abc")
      assert(err.toString == "d")
    }
  }

}
