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
    test("no onjcmd from Java 24") {
      // JDK 24 removed it, and refuses to start when passed it
      def agentOptions(version: Int, isWindows: Boolean = false) =
        JdwpOptions.javaOptions(version, isWindows).head.split(',').toSeq
      assert(agentOptions(17).contains("onjcmd=y"))
      assert(agentOptions(23).contains("onjcmd=y"))
      for (version <- Seq(24, 25, 26)) {
        val options = agentOptions(version)
        assert(!options.contains("onjcmd=y"))
        assert(options.contains("onthrow=ammonite.debugger.StartListening"))
        assert(options.contains("launch=true"))
      }
      assert(agentOptions(25, isWindows = true).contains("launch=cmd.exe /c rem"))
      assert(!agentOptions(8).exists(_.startsWith("on")))
    }
    test("enabled by default on Java 17 to 23") {
      assert(!JdwpOptions.enabledByDefault(11))
      assert(JdwpOptions.enabledByDefault(17))
      assert(JdwpOptions.enabledByDefault(23))
      assert(!JdwpOptions.enabledByDefault(24))
      assert(!JdwpOptions.enabledByDefault(25))
    }
  }
}
