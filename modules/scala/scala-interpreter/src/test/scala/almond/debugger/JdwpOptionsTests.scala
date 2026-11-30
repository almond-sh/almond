package almond.debugger

import ammonite.debugger.Jdwp
import utest._

object JdwpOptionsTests extends TestSuite {
  val tests = Tests {
    test("same as Ammonite for the current JVM") {
      val version = JdwpOptions.currentJavaMajorVersion
      assert(JdwpOptions.javaOptions(version) == Jdwp.javaOptions)
      assert(JdwpOptions.enabledByDefault(version) == Jdwp.enabledByDefault)
    }
  }
}
