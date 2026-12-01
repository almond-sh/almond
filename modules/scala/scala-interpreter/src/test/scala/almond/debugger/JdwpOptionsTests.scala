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
    test("no onjcmd from Java 25") {
      // JDK 25 removed it, and refuses to start when passed it
      def hasOnJcmd(version: Int) =
        JdwpOptions.javaOptions(version).exists(_.split(',').contains("onjcmd=y"))
      assert(hasOnJcmd(17))
      assert(hasOnJcmd(21))
      assert(!hasOnJcmd(25))
      assert(!hasOnJcmd(26))
      assert(!hasOnJcmd(8))
    }
  }
}
