package almond.kernel

import almond.kernel.install.{Install, Options}
import utest._

object InstallArgsTests extends TestSuite {

  val tests = Tests {

    test("remove install flags") {
      val args = List("--install", "--log", "info", "-f", "--global=true", "--copy-launcher=false")
      val res  = Install.withoutInstallArgs(args)
      val expectedRes = List("--log", "info")
      assert(res == expectedRes)
    }

    test("remove install options and their values") {
      val args = List(
        "--env",
        "SECRET=foo",
        "--metabrowse",
        "--env=OTHER_SECRET=bar",
        "--id",
        "scala213",
        "--display-name",
        "Scala 2.13",
        "-N",
        "Scala",
        "--logo=logo.png",
        "--predef-code",
        "val n = 2"
      )
      val res         = Install.withoutInstallArgs(args)
      val expectedRes = List("--metabrowse", "--predef-code", "val n = 2")
      assert(res == expectedRes)
    }

    test("remove extra install options") {
      val args = List("--java-opt", "-Xss16m", "--log", "info", "--java-opt=-Dfoo=bar", "--install")
      assert(Install.withoutInstallArgs(args, Set("--java-opt")) == List("--log", "info"))
      // kept by default, the launcher passes them to the kernels it spawns
      assert(
        Install.withoutInstallArgs(args) ==
          List("--java-opt", "-Xss16m", "--log", "info", "--java-opt=-Dfoo=bar")
      )
    }

    test("keep arguments after --") {
      val args        = List("--install", "--", "--env", "FOO=bar")
      val res         = Install.withoutInstallArgs(args)
      val expectedRes = List("--", "--env", "FOO=bar")
      assert(res == expectedRes)
    }

    test("connection file arguments before --") {
      val connArgs = Seq("--connection-file", "{connection_file}")
      val res = Install.withConnectionFileArgs(
        Seq("java", "-cp", "launcher.jar", "Launcher", "--log", "info", "--", "--quiet"),
        connArgs
      )
      val expectedRes = Seq("java", "-cp", "launcher.jar", "Launcher", "--log", "info") ++
        connArgs ++ Seq("--", "--quiet")
      assert(res == expectedRes)
    }

    test("connection file arguments at the end without --") {
      val connArgs = Seq("--connection-file", "{connection_file}")
      val res = Install.withConnectionFileArgs(Seq("java", "Kernel", "--log", "info"), connArgs)
      assert(res == Seq("java", "Kernel", "--log", "info") ++ connArgs)
    }

    test("keep other options starting like install ones") {
      val args = List("--environment", "foo", "--ids=a", "--install-dir", "d")
      val res  = Install.withoutInstallArgs(args)
      assert(res == args)
    }

    test("env values") {
      val options     = Options(env = List("A=a=1", "B=", "C", "D"))
      val res         = options.envMap(Map("C" -> "from env", "D" -> "", "E" -> "unused"))
      val expectedRes = Map("A" -> "a=1", "B" -> "", "C" -> "from env", "D" -> "")
      assert(res == expectedRes)
    }

    test("env name not in the environment") {
      val options = Options(env = List("A"))
      val ex      = assertThrows[RuntimeException](options.envMap(Map.empty))
      assert(ex.getMessage.contains("A"))
    }

    test("malformed env values") {
      for (input <- Seq("", "=a")) {
        val options = Options(env = List(input))
        assertThrows[RuntimeException](options.envMap(Map.empty))
      }
    }

  }

}
