package almond

import java.nio.file.{Path, Paths}

import almond.interpreter.api.{DisplayData, ExecuteResult}
import almond.interpreter.{Completion, Interpreter, IsCompleteResult}
import almond.protocol.Codecs.stringCodec
import almond.protocol.RawJson
import almond.testkit.TestLogging.logCtx
import almond.TestUtil._
import almond.amm.AmmInterpreter
import ammonite.util.Colors
import com.github.plokhotnyuk.jsoniter_scala.core.readFromArray
import coursierapi.{Dependency, Module}
import utest._

object ScalaInterpreterTests extends TestSuite {

  private val sbv = {
    val sv =
      if (scala.util.Properties.versionNumberString.startsWith("2."))
        scala.util.Properties.versionNumberString
      else
        "2.13.16"
    sv.split('.').take(2).mkString(".")
  }

  private def newInterpreter(): Interpreter =
    new ScalaInterpreter(
      params = interpreterParams.copy(
        automaticDependencies = Map(
          Module.of("org.scalacheck", "*") -> Seq(
            Dependency.of("com.github.alexarchambault", s"scalacheck-shapeless_1.14_$sbv", "1.2.3")
          )
        ),
        automaticVersions = Map(
          Module.of("org.scalacheck", s"scalacheck_$sbv") -> "1.14.0",
          Module.of("com.lihaoyi", "source*")             -> "0.3.0"
        )
      ),
      logCtx = logCtx
    )

  private val interpreter: Interpreter = newInterpreter()

  private object Predef {
    private def predefPath(name: String): Path =
      Paths.get(getClass.getResource(s"/test-predefs/$name.sc").toURI)

    def simple(fileBased: Boolean = false): Unit = {

      val (predefCode, predefFiles) =
        if (fileBased)
          ("", Seq(predefPath("simple")))
        else
          ("val n = 2", Nil)

      val interp = new ScalaInterpreter(
        params = interpreterParams.copy(
          predefCode = predefCode,
          predefFiles = predefFiles
        ),
        logCtx = logCtx
      )

      val res         = interp.execute("val m = 2 * n")
      val expectedRes = ExecuteResult.Success(DisplayData.text("m: Int = 4"))
      assert(res == expectedRes)
    }

    def noVariableName(fileBased: Boolean = false): Unit = {

      val (predefCode, predefFiles) =
        if (fileBased)
          ("", Seq(predefPath("no-variable-name")))
        else {
          val code =
            """println("foo") // automatically generated: val res… = println("foo")
              |val n = 2
            """.stripMargin
          (code, Nil)
        }
      val interp = new ScalaInterpreter(
        params = interpreterParams.copy(
          predefCode = predefCode,
          predefFiles = predefFiles
        ),
        logCtx = logCtx
      )

      val res         = interp.execute("val m = 2 * n")
      val expectedRes = ExecuteResult.Success(DisplayData.text("m: Int = 4"))
      assert(res == expectedRes)
    }

    def compilationError(fileBased: Boolean = false): Unit = {

      val (predefCode, predefFiles) =
        if (fileBased)
          ("", Seq(predefPath("compilation-error")))
        else
          ("val n = 2z", Nil)

      val interp = new ScalaInterpreter(
        params = interpreterParams.copy(
          predefCode = predefCode,
          predefFiles = predefFiles,
          lazyInit = true // predef throws here else
        ),
        logCtx = logCtx
      )

      val res =
        try {
          interp.execute("val m = 2 * n")
          false
        }
        catch {
          case e: AmmInterpreter.PredefException =>
            assert(e.getCause == null)
            true
        }

      assert(res)
    }

    def exception(fileBased: Boolean = false): Unit = {

      val (predefCode, predefFiles) =
        if (fileBased)
          ("", Seq(predefPath("exception")))
        else
          ("""val n: Int = sys.error("foo")""", Nil)
      val interp = new ScalaInterpreter(
        params = interpreterParams.copy(
          predefCode = predefCode,
          predefFiles = predefFiles,
          lazyInit = true // predef throws here else
        ),
        logCtx = logCtx
      )

      val res =
        try {
          interp.execute("val m = 2 * n")
          false
        }
        catch {
          case e: AmmInterpreter.PredefException =>
            val msgOpt = Option(e.getCause).flatMap(e0 => Option(e0.getMessage))
            assert(msgOpt.contains("foo"))
            true
        }

      assert(res)
    }
  }

  private implicit class TestCompletionOps(private val compl: Completion) extends AnyVal {
    def clearMetadata: Completion =
      compl.copy(
        metadata = RawJson.emptyObj
      )
  }

  val tests = Tests {

    test("kernel info") {
      // the version of the compiler, not the one of the Scala library (2.13.x on Scala 3 < 3.8)
      val sv   = ammonite.compiler.CompilerBuilder.scalaVersion
      val info = interpreter.kernelInfo()
      assert(info.language_info.version == sv)
      val bannerLines = info.banner.linesIterator.toVector
      assert(bannerLines.contains(s"Scala $sv"))
    }

    test("execute") {

      // Code running is tested in (much) more detail in Ammonite itself.
      // We just test that things are wired up correctly here.

      test("value") {
        val code        = "val n = 2"
        val res         = interpreter.execute(code)
        val expectedRes = ExecuteResult.Success(DisplayData.text("n: Int = 2"))
        assert(res == expectedRes)
      }

      test("respect store history") {
        val interpreter = newInterpreter()
        val noHistoryTextOpt = interpreter.execute("2", storeHistory = false)
          .asSuccess
          .flatMap(_.data.detailedData.get("text/plain"))
          .flatMap(_.asString)
          .map(_.dropWhile(_ != ':'))
        val expectedNoHistoryTextOpt = Option(": Int = 2")
        assert(noHistoryTextOpt == expectedNoHistoryTextOpt)

        val textOpt = interpreter.execute("3")
          .asSuccess
          .flatMap(_.data.detailedData.get("text/plain"))
          .flatMap(_.asString)
        val expectedTextOpt = Option("res1: Int = 3")
        assert(textOpt == expectedTextOpt)
      }

      test("history") {
        val interpreter = newInterpreter()
        assert(interpreter.execute("val a = 1").success)
        assert(interpreter.execute("   ").success)
        assert(interpreter.execute("val hidden = 99", storeHistory = false).success)
        assert(!interpreter.execute("val broken: Int = \"nope\"").success)
        assert(interpreter.execute("val b = a + 1").success)

        val tailReply = interpreter.history(
          almond.protocol.History.Request(
            output = false,
            raw = true,
            hist_access_type = almond.protocol.History.AccessType.Tail,
            n = Some(500)
          )
        )
        assert(
          tailReply == almond.protocol.History.Reply.Simple(
            List(
              (1, 1, "val a = 1"),
              (1, 2, "val broken: Int = \"nope\""),
              (1, 3, "val b = a + 1")
            )
          )
        )

        val withOutputReply = interpreter.history(
          almond.protocol.History.Request(
            output = true,
            raw = true,
            hist_access_type = almond.protocol.History.AccessType.Tail,
            n = Some(500)
          )
        )
        assert(
          withOutputReply == almond.protocol.History.Reply.WithOutput(
            List(
              (1, 1, ("val a = 1", "a: Int = 1")),
              (1, 2, ("val broken: Int = \"nope\"", "")),
              (1, 3, ("val b = a + 1", "b: Int = 2"))
            )
          )
        )

        val rangeReply = interpreter.history(
          almond.protocol.History.Request(
            output = false,
            raw = true,
            hist_access_type = almond.protocol.History.AccessType.Range,
            session = Some(0),
            start = Some(2),
            stop = Some(4)
          )
        )
        assert(
          rangeReply == almond.protocol.History.Reply.Simple(
            List(
              (1, 2, "val broken: Int = \"nope\""),
              (1, 3, "val b = a + 1")
            )
          )
        )

        val searchReply = interpreter.history(
          almond.protocol.History.Request(
            output = false,
            raw = true,
            hist_access_type = almond.protocol.History.AccessType.Search,
            pattern = Some("val ? = *")
          )
        )
        assert(
          searchReply == almond.protocol.History.Reply.Simple(
            List(
              (1, 1, "val a = 1"),
              (1, 3, "val b = a + 1")
            )
          )
        )
      }

      test("history respects initialCellCount and execute hooks") {
        val interpreter = new ScalaInterpreter(
          params = interpreterParams.copy(initialCellCount = 2),
          logCtx = logCtx
        )
        interpreter.jupyterApi.addExecuteHook { code =>
          if (code.startsWith("//magic ")) Right(code.stripPrefix("//magic "))
          else Right(code)
        }
        assert(interpreter.execute("//magic val x = 42").success)

        val rawReply = interpreter.history(
          almond.protocol.History.Request(
            output = false,
            raw = true,
            hist_access_type = almond.protocol.History.AccessType.Tail,
            n = Some(10)
          )
        )
        assert(
          rawReply == almond.protocol.History.Reply.Simple(
            List((1, 3, "//magic val x = 42"))
          )
        )

        val transformedReply = interpreter.history(
          almond.protocol.History.Request(
            output = false,
            raw = false,
            hist_access_type = almond.protocol.History.AccessType.Tail,
            n = Some(10)
          )
        )
        assert(
          transformedReply == almond.protocol.History.Reply.Simple(
            List((1, 3, "val x = 42"))
          )
        )
      }

      test("exception") {
        val code = """sys.error("foo\nbar")"""
        val res  = interpreter.execute(code)
        assert(res.asError.exists(_.name.contains("java.lang.RuntimeException")))
        assert(res.asError.exists(_.message.contains("foo\nbar")))
        assert(res.asError.exists(_.stackTrace.exists(_.contains("ammonite."))))
      }
    }

    test("completion") {
      test("names from previous cells and root imports") {
        val interpreter = newInterpreter()
        assert(interpreter.execute("val googleHtml = 1").success)
        assert(interpreter.execute("def helperFn(x: Int) = x").success)
        assert(interpreter.complete("goog", 4).completions.contains("googleHtml"))
        assert(interpreter.complete("helper", 6).completions.contains("helperFn"))
        assert(interpreter.complete("Lis", 3).completions.contains("List"))
        val sameCell = "val localVal = 2\nlocalV"
        assert(interpreter.complete(sameCell, sameCell.length).completions.contains("localVal"))
        val member = "googleHtml.toStr"
        assert(interpreter.complete(member, member.length).completions.contains("toString"))
      }

      // Completions are tested in more detail in Ammonite too.
      // Compared to it, we filter out stuff that contains '$', and pay
      // particular attention to the position parameter that it returns
      // (the Jupyter UI will replace some of the user code with a completion
      // using that parameter).

      test {
        val code        = "repl.la"
        val expectedRes = Completion(5, 7, Seq("lastException"))
        val res         = interpreter.complete(code, code.length).clearMetadata
        assert(res == expectedRes)
      }

      def listTest(): Unit = {
        val code                   = "Lis"
        val expectedRes            = Completion(0, 3, Seq("List"))
        val alternativeExpectedRes = Completion(0, 3, Seq("scala.List"))
        val res0                   = interpreter.complete(code, code.length).clearMetadata
        val res = res0.copy(
          completions = res0.completions.filter(expectedRes.completions.toSet)
        )
        val alternativeRes = res0.copy(
          completions = res0.completions.filter(alternativeExpectedRes.completions.toSet)
        )
        assert(res == expectedRes || alternativeRes == alternativeExpectedRes)
      }

      test {
        if (TestUtil.isScala2) listTest()
        else "disabled"
      }

      def hashMapTest(): Unit = {
        val code = "HashM"

        val extraCompletions =
          if (isScala212)
            Seq("scala.collection.parallel.immutable.HashMapCombiner")
          else
            Nil

        val expectedRes = Completion(
          0,
          5,
          Seq(
            "java.util.HashMap",
            "scala.collection.immutable.HashMap",
            "scala.collection.mutable.HashMap"
          ) ++ extraCompletions
        )
        val res0 = interpreter.complete(code, code.length).clearMetadata
        val res = res0.copy(
          completions = res0.completions.filter(expectedRes.completions.toSet)
        )
        assert(res == expectedRes)
      }

      test {
        if (TestUtil.isScala2) hashMapTest()
        else "disabled"
      }

      def backticksTest(): Unit = {
        // see https://github.com/almond-sh/almond/issues/628
        val interpreter = newInterpreter()
        val res = interpreter.execute(
          """val `a-b-c` = 2
            |val abcdef = 3""".stripMargin
        )
        assert(res.asSuccess.nonEmpty)

        def check(code: String, pos: Int, expectedRes: Completion): Unit = {
          val res = interpreter.complete(code, pos).clearMetadata
          assert(res == expectedRes)
        }

        // cursor before the closing backtick
        check("`a-b`", 4, Completion(1, 4, Seq("a-b-c")))
        check("List(`a-b`)", 9, Completion(6, 9, Seq("a-b-c")))
        check("`ab`", 3, Completion(1, 3, Seq("abcdef")))
        // cursor after the closing backtick
        check("`a-b`", 5, Completion(0, 5, Seq("`a-b-c`")))
        // no closing backtick
        check("`a-b", 4, Completion(0, 4, Seq("`a-b-c`")))
        check("`ab", 3, Completion(0, 3, Seq("`abcdef`")))
        // no backtick around the completed identifier
        check("abcd", 4, Completion(0, 4, Seq("abcdef")))
        check("`a-b-c`.toSt", 12, Completion(8, 12, Seq("toString")))
      }

      test("backticks") {
        // Scope completions crash in Ammonite 3.1.0's completion internals for Scala >= 3.9
        if (scala.util.Properties.versionNumberString.startsWith("3.9.")) "disabled"
        else backticksTest()
      }

      test("backticks in the same cell") {
        val interpreter = newInterpreter()
        // '|' marks the cursor position (and is removed from code)
        def check(code: String, expected: Completion): Unit = {
          val pos = code.indexOf('|')
          val res = interpreter.complete(code.take(pos) + code.drop(pos + 1), pos).clearMetadata
          assert(res == expected)
        }
        // a line starting with a backquoted identifier, after another line
        check("val `my-value` = 1\n`my-v|", Completion(19, 24, Seq("`my-value`")))
        check("val `my-value` = 1\n`my-v|`", Completion(20, 24, Seq("my-value")))
        check("val myValue = 1\n`myV|", Completion(16, 20, Seq("`myValue`")))
      }

      test("types aligned with matches") {
        // JupyterLab matches the items of the '_jupyter_types_experimental' metadata with
        // completions by index, and inserts their text, so these need to be aligned
        val interpreter = newInterpreter()
        assert(interpreter.execute("val `my-value` = 1").success)

        def types(res: Completion): Seq[(String, String)] =
          ujson.read(res.metadata.value).obj.get("_jupyter_types_experimental").toSeq.flatMap {
            types =>
              types.arr.map(entry => (entry("text").str, entry("type").str))
          }

        def check(code: String, expected: String*): Seq[(String, String)] = {
          val res    = interpreter.complete(code, code.length)
          val types0 = types(res)
          assert(types0.nonEmpty)
          assert(types0.map(_._1) == res.completions)
          for (compl <- expected)
            assert(res.completions.contains(compl))
          types0
        }

        // overloads, and members brought by implicit conversions
        val listTypes = check("List(1, 2).ma", "max", "maxBy")
        assert(listTypes.contains(("maxBy", "Method")))
        check("kernel.publish.", "html", "js")
        check("import scala.collection.mu", "mutable")
        check("repl.la", "lastException")
        check("`my-v", "`my-value`")
        if (TestUtil.isScala2)
          // classes and their companions, inner classes, from unimported packages
          for (code <- Seq("HashM", "val m = new HashM")) {
            val hashMapTypes = check(code, "java.util.HashMap", "scala.collection.mutable.HashMap")
            assert(hashMapTypes.contains(("java.util.HashMap", "Class")))
          }
      }

      test("no completions in comments") {
        val interpreter = newInterpreter()
        def check(code: String): Unit = {
          val res = interpreter.complete(code, code.length)
          assert(res.completions.isEmpty)
        }
        check("// List(1).ma")
        check("// foo")
        check("val n = 2 // n")
        check("/* Lis")
        // not in comments anymore
        assert(interpreter.complete("// foo\nLis", 10).completions.contains("List"))
        assert(interpreter.complete("/* foo */ Lis", 13).completions.contains("List"))
      }

      test("using directive keys") {
        val interpreter = newInterpreter()
        val res         = interpreter.complete("//> using de", 12)
        assert(res.from == 10)
        assert(res.completions.contains("dep"))
        assert(res.completions.contains("dependencies"))
        // our own directives, along with those that Ammonite handles
        val res0 = interpreter.complete("//> using outp", 14)
        assert(res0.completions.exists(_.startsWith("output")))
        val res1 = interpreter.complete("//> using scr", 13)
        assert(res1.completions == Seq("script", "scripts"))
      }

      test("using script directives") {
        val interpreter = newInterpreter()
        val dir         = os.temp.dir(dir = os.pwd, prefix = "almond-completion-tests")
        try {
          os.write(dir / "Foo.sc", "val n = 2")
          os.write(dir / "Other.txt", "")
          os.makeDir(dir / "sub")
          val code = s"//> using script ${dir.last}/"
          val res  = interpreter.complete(code, code.length)
          assert(res.from == code.length)
          assert(res.completions == Seq("Foo.sc", "sub/"))
        }
        finally os.remove.all(dir)
      }

      test("using dep directives") {
        // module names and versions are looked up on Maven Central
        def check(code: String, start: Int, expected: String): Unit = {
          val res = interpreter.complete(code, code.length)
          assert(res.from == start)
          assert(res.until == code.length)
          assert(res.completions.contains(expected))
        }
        check("//> using dep \"org.typelevel::cats-co", 30, "cats-core")
        check("//> using dep org.typelevel::cats-core:2.12", 39, "2.12.0")
        check(
          "//> using option -deprecation\n//> using deps com.lihaoyi::os-lib:0.11.4, org.typelevel::cats-co",
          30 + 43 + 15,
          "cats-core"
        )

        // right after a ':', for the module name or the version
        check("//> using dep \"org.typelevel::", 30, "cats-core")
        check("//> using dep org.typelevel::cats-core:", 39, "2.12.0")

        // versions are sorted semantically, highest first
        // (explicit Scala 2.13 module, as cats-core_3 has no 2.0.0 milestones or RCs)
        val versions =
          interpreter.complete("//> using dep org.typelevel:cats-core_2.13:2.", 45).completions
        assert(versions.contains("2.12.0"))
        assert(versions.contains("2.0.0-M4"))
        assert(versions.indexOf("2.12.0") < versions.indexOf("2.9.0"))
        assert(versions.indexOf("2.0.0") < versions.indexOf("2.0.0-RC1"))
        assert(versions.indexOf("2.0.0-RC1") < versions.indexOf("2.0.0-M4"))

        // no completions out of the values of dependency directives
        val res = interpreter.complete("//> using dep ", 14)
        assert(res.completions.isEmpty)
      }

    }

    test("inspection results") {
      def html(interpreter: Interpreter, code: String, pos: Int): String =
        interpreter.inspect(code, pos, detailLevel = 1)
          .flatMap(_.data.get("text/html"))
          .map(raw => readFromArray(raw.value)(stringCodec))
          .getOrElse(sys.error(s"No HTML inspection result for '$code' at $pos"))

      // Scala 3 inspections are only made of text/plain, with ANSI colors, that we remove here
      def lines(interpreter: Interpreter, code: String, pos: Int): Vector[String] =
        interpreter.inspect(code, pos, detailLevel = 1)
          .flatMap(_.data.get("text/plain"))
          .map(raw => readFromArray(raw.value)(stringCodec))
          .map(_.replaceAll("\u001b\\[[0-9;]*m", "").linesIterator.toVector)
          .getOrElse(sys.error(s"No text inspection result for '$code' at $pos"))

      // No source JAR gets indexed in these tests, so no scaladoc is ever found for Scala 2,
      // and the inspection results are only made of the type of the tree.
      def expected(typeStr: String): String =
        s"<div><pre>$typeStr</pre></div>"

      test("tree shapes") {
        val interpreter = newInterpreter()

        val defCode         = "def increment(n: Int): Int = n + 1"
        val inferredValCode = "val message = List(1, 2, 3).mkString"
        val typedValCode    = "val count: Long = 2L"

        if (TestUtil.isScala2) {
          val defRes = html(interpreter, defCode, defCode.indexOf("increment") + 1)
          val expectedDefRes =
            if (isScala212) expected("(n: Int)Int")
            else expected("(n: Int): Int")
          assert(defRes == expectedDefRes)

          val inferredValRes =
            html(interpreter, inferredValCode, inferredValCode.indexOf("message") + 1)
          assert(inferredValRes == expected("String"))

          val typedValRes = html(interpreter, typedValCode, typedValCode.indexOf("count") + 1)
          assert(typedValRes == expected("Long"))
        }
        else {
          val defRes = lines(interpreter, defCode, defCode.indexOf("increment") + 1)
          assert(defRes == Vector("Signature: increment(n: Int): Int"))

          val inferredValRes =
            lines(interpreter, inferredValCode, inferredValCode.indexOf("message") + 1)
          assert(inferredValRes == Vector("Type: String"))

          val typedValRes = lines(interpreter, typedValCode, typedValCode.indexOf("count") + 1)
          assert(typedValRes == Vector("Type: Long"))
        }
      }

      test("import tree fallback") {
        val interpreter = newInterpreter()
        val code        = "import scala.collection.mutable.ArrayBuffer"
        val pos         = code.indexOf("mutable") + 1
        if (TestUtil.isScala2) {
          // in particular, none of those should be "<unknown>"
          val expectedRes = expected("import scala.collection.mutable.ArrayBuffer")
          val results     = (1 to 25).map(_ => html(interpreter, code, pos))
          assert(results.forall(_ == expectedRes))
        }
        else
          assert(lines(interpreter, code, pos) == Vector("Type: scala.collection.mutable"))
      }

      test("predef imports") {
        val interpreter = new ScalaInterpreter(
          params = interpreterParams.copy(
            predefCode =
              "val x = 1\ncase class Point(x: Int, y: Int)\n" +
                "import scala.collection.mutable.ArrayBuffer"
          ),
          logCtx = logCtx
        )

        // Type of the tree, from the HTML (Scala 2) or text (Scala 3) inspection results
        def typeOf(code: String, pos: Int): String =
          if (TestUtil.isScala2) {
            val res = html(interpreter, code, pos)
            assert(res.startsWith("<div><pre>"))
            assert(res.endsWith("</pre></div>"))
            res.stripPrefix("<div><pre>").stripSuffix("</pre></div>")
          }
          else {
            val res = lines(interpreter, code, pos)
            assert(res.head.startsWith("Type:"))
            res.head.stripPrefix("Type:").trim
          }

        try {
          assert(typeOf("x", 1) == "Int")

          val pointCode = "val point: Point = Point(1, 2)"
          val pointType = typeOf(pointCode, pointCode.indexOf("point") + 1)
          assert(pointType.endsWith("Point"))

          val bufferCode = "val points = ArrayBuffer(1, 2)"
          val bufferType = typeOf(bufferCode, bufferCode.indexOf("points") + 1)
          assert(bufferType.endsWith("ArrayBuffer[Int]"))

          // definitions of cells take precedence over those of the predef
          assert(interpreter.execute("val x = \"abc\"").success)
          assert(typeOf("x", 1) == "String")
        }
        finally interpreter.shutdown()
      }

      test("incomplete member selection") {
        if (TestUtil.isScala2) {
          val interpreter = newInterpreter()

          // the qualifier is inspected, rather than the erroneous selection
          // (see https://github.com/almond-sh/almond/issues/1447)
          assert(html(interpreter, "1.", 2) == expected("Int"))
          assert(html(interpreter, "\"foo\".", 6) == expected("String"))
          assert(html(interpreter, "List(1, 2).", 11) == expected("List[Int]"))
        }
        else
          "disabled"
      }

      test("erroneous tree") {
        if (TestUtil.isScala2) {
          val interpreter = newInterpreter()
          val code        = "thisIsNotDefined."
          val res         = interpreter.inspect(code, code.length, detailLevel = 0)
          assert(res.isEmpty)
        }
        else
          "disabled"
      }

      test("constructor and inherited documentation") {
        val interpreter = newInterpreter()

        val constructorCode = "new java.lang.String(Array[Byte](65))"
        val constructorPos  = constructorCode.indexOf("String") + 1
        val inheritedCode   = "List(1, 2, 3).isEmpty"
        val inheritedPos    = inheritedCode.indexOf("isEmpty") + 1

        if (TestUtil.isScala2) {
          assert(html(interpreter, constructorCode, constructorPos) == expected("String"))
          assert(html(interpreter, inheritedCode, inheritedPos) == expected("Boolean"))
        }
        else {
          // the scaladoc of the standard library can be read from its TASTy files since
          // Scala 3.8, so only check the first line here
          val constructorRes = lines(interpreter, constructorCode, constructorPos)
          assert(constructorRes.head.matches("Type: +String"))
          val inheritedRes = lines(interpreter, inheritedCode, inheritedPos)
          assert(inheritedRes.head.matches("Signature: +isEmpty: Boolean"))
        }
      }
    }

    test("predef code") {
      test("simple") {
        Predef.simple()
      }
      test("no variable name") {
        Predef.noVariableName()
      }
      test("compilation error") {
        if (TestUtil.isScala2) Predef.compilationError()
        else "Temporarily disabled in Scala 3"
      }
      test("exception") {
        Predef.exception()
      }
    }

    test("predef files") {
      test("simple") {
        Predef.simple(fileBased = true)
      }
      test("no variable name") {
        Predef.noVariableName(fileBased = true)
      }
      test("compilation error") {
        if (TestUtil.isScala2) Predef.compilationError(fileBased = true)
        else "Temporarily disabled in Scala 3"
      }
      test("exception") {
        Predef.exception(fileBased = true)
      }
    }

    test("silent") {
      test("defaults false") {
        val code        = "val silent = kernel.silent"
        val res         = newInterpreter().execute(code)
        val expectedRes = ExecuteResult.Success(DisplayData.text("silent: Boolean = false"))
        assert(res == expectedRes)
      }
      test("can be set to true") {
        val code =
          """
            | val silentBefore = kernel.silent
            | kernel.silent(true)
            | val silentAfter = kernel.silent
            |""".stripMargin
        val res = newInterpreter().execute(code)
        val expectedRes = ExecuteResult.Success(DisplayData.text(
          """silentBefore: Boolean = false
            |silentAfter: Boolean = true""".stripMargin
        ))
        assert(TestUtil.noCrLf(res) == TestUtil.noCrLf(expectedRes))
      }
      test("can be set to false") {
        val code =
          """
            | kernel.silent(true)
            | val silentBefore = kernel.silent
            | kernel.silent(false)
            | val silentAfter = kernel.silent
            |""".stripMargin
        val res = newInterpreter().execute(code)
        val expectedRes = ExecuteResult.Success(DisplayData.text(
          """silentBefore: Boolean = true
            |silentAfter: Boolean = false""".stripMargin
        ))
        assert(TestUtil.noCrLf(res) == TestUtil.noCrLf(expectedRes))
      }
      test("affects subsequent calls to execute when enabled") {
        val code0 =
          """
            | kernel.silent(true)
            | val noEffectInSameExecute = kernel.silent
            |""".stripMargin
        val code1 =
          """
            | val effectInNextExecute = 0
            |""".stripMargin
        val code2 =
          """
            | val effectInNextExecuteAgain = 0
            |""".stripMargin
        val i    = newInterpreter()
        val res0 = i.execute(code0)
        val res1 = i.execute(code1)
        val res2 = i.execute(code2)
        val expectedRes0 = ExecuteResult.Success(DisplayData.text(
          "noEffectInSameExecute: Boolean = true"
        ))
        val expectedRes1 = ExecuteResult.Success(DisplayData.empty)
        val expectedRes2 = ExecuteResult.Success(DisplayData.empty)
        assert(res0 == expectedRes0)
        assert(res1 == expectedRes1)
        assert(res2 == expectedRes2)
      }

      test("affects subsequent calls to execute when disabled") {
        val code0 = "kernel.silent(true)"
        val code1 =
          """
            | kernel.silent(false)
            | val noEffectInSameExecute = kernel.silent
            |""".stripMargin
        val code2 =
          """
            | val effectInNextExecute = kernel.silent
            |""".stripMargin
        val code3 =
          """
            | val effectInNextExecuteAgain = kernel.silent
            |""".stripMargin

        val i    = newInterpreter()
        val res0 = i.execute(code0)
        val res1 = i.execute(code1)
        val res2 = i.execute(code2)
        val res4 = i.execute(code3)

        val expectedRes0 = ExecuteResult.Success(DisplayData.empty)
        val expectedRes1 = ExecuteResult.Success(DisplayData.empty)
        val expectedRes2 = ExecuteResult.Success(DisplayData.text(
          "effectInNextExecute: Boolean = false"
        ))
        val expectedRes3 = ExecuteResult.Success(DisplayData.text(
          "effectInNextExecuteAgain: Boolean = false"
        ))

        assert(res0 == expectedRes0)
        assert(res1 == expectedRes1)
        assert(res2 == expectedRes2)
        assert(res4 == expectedRes3)
      }
    }

    test("inspection") {
      val code          = "List"
      val inspectionOpt = interpreter.inspect(code, code.length, detailLevel = 0)
      val data          = inspectionOpt.toSeq.flatMap(_.data)

      // Scala 3 only sends text/plain, like IPython
      if (TestUtil.isScala2) assert(data.exists(_._1 == "text/html"))
      assert(data.exists(_._1 == "text/plain"))
    }

    test("is complete") {
      def check(code: String, expected: IsCompleteResult): Unit = {
        val res = interpreter.isComplete(code)
        assert(res == Some(expected))
      }

      test("complete") {
        check("val n = 2", IsCompleteResult.Complete)
      }
      test("invalid") {
        check("val n = )", IsCompleteResult.Invalid)
      }
      test("incomplete") {
        test("new block") {
          check("def f(n: Int) = {", IsCompleteResult.Incomplete("  "))
        }
        test("nested block") {
          val code =
            """def f(n: Int) = {
              |  if (n > 0) {""".stripMargin
          check(code, IsCompleteResult.Incomplete("    "))
        }
        test("keep indentation") {
          val code =
            """def f(n: Int) = {
              |  val m = n + 1""".stripMargin
          check(code, IsCompleteResult.Incomplete("  "))
        }
        test("after closed block") {
          val code =
            """def f(n: Int) = {
              |  if (n > 0) {
              |    n
              |  }
              |""".stripMargin
          check(code, IsCompleteResult.Incomplete("  "))
        }
      }
    }

    test("dependencies") {
      test("auto dependency") {
        test("example") {
          if (TestUtil.isScala212) {
            val code =
              """import $ivy.`org.scalacheck::scalacheck:1.14.0`
                |import org.scalacheck.ScalacheckShapeless._
                |""".stripMargin
            val res = interpreter.execute(code)
            assert(res.asSuccess.nonEmpty)
          }
        }

        // almond-scalapy depends on jvm-repr, that's only published on JitPack, and that we ship
        // already: the automatic dependency has to leave it out, like the dependencies users add
        test("already loaded dependencies left out") {
          val interp = new ScalaInterpreter(
            params = interpreterParams.copy(
              automaticDependencies = Map(
                Module.of("dev.scalapy", "*") -> Seq(
                  Dependency.of("sh.almond", s"almond-scalapy_$sbv", "0.15.0")
                )
              )
            ),
            logCtx = logCtx
          )
          val code =
            """import $ivy.`dev.scalapy::scalapy-core:0.5.3`
              |// not initializing it, as that would start Python
              |Class.forName("almond.scalapy.package$", false, Thread.currentThread().getContextClassLoader)
              |""".stripMargin
          val res = interp.execute(code)
          assert(res.asSuccess.nonEmpty)
        }
      }

      test("auto version") {
        test("simple") {
          val code =
            """import $ivy.`org.scalacheck::scalacheck:_ compat`
              |import org.scalacheck.Arbitrary
              |""".stripMargin
          val res = interpreter.execute(code)
          assert(res.asSuccess.nonEmpty)
        }
        test("wildcard") {
          val code =
            """import $ivy.`com.lihaoyi::sourcecode:_`
              |""".stripMargin
          val res = interpreter.execute(code)
          assert(res.asSuccess.nonEmpty)
        }
      }
    }

    /** Name of the value printed last in a successful result, like "res12" */
    def resultName(res: ExecuteResult): String =
      res.asSuccess
        .flatMap(_.data.detailedData.get("text/plain"))
        .flatMap(_.asString)
        .flatMap(_.linesIterator.toList.lastOption)
        .getOrElse("")
        .takeWhile(_ != ':')

    def variableInspectorTest(): Unit = {

      implicit class ExecuteResultOps(private val res: ExecuteResult) {
        def assertSuccess(): ExecuteResult = {
          assert(res.asSuccess.nonEmpty)
          res
        }
      }

      implicit class TestDisplayDataOps(private val data: DisplayData) {
        def text: String =
          data.detailedData.get("text/plain").flatMap(_.asString).getOrElse("")
      }

      def initCode     = "_root_.almond.api.JupyterAPIHolder.value.VariableInspector.init()"
      def dictListCode = "_root_.almond.api.JupyterAPIHolder.value.VariableInspector.dictList()"

      val interpreter = newInterpreter()

      // defined before the variable inspector is enabled -> no variable inspector code gen,
      // so not in the variable listing
      interpreter.execute("val p = 1")
        .assertSuccess()

      interpreter.execute(initCode)
        .assertSuccess()

      val outputHandler = new MockOutputHandler

      interpreter.execute(dictListCode, outputHandler = Some(outputHandler))
        .assertSuccess()
      val Seq(before) = outputHandler.displayed()
      assert(before.text == "[]")

      interpreter.execute("val n = 2")
        .assertSuccess()

      // that inline JSON is kind of meh

      interpreter.execute(dictListCode, outputHandler = Some(outputHandler))
        .assertSuccess()
      val Seq(after) = outputHandler.displayed()
      assert(
        after.text == """[{"varName":"n","varSize":"","varShape":"","varContent":"2","varType":"Int","isMatrix":false}]"""
      )

      interpreter.execute("val m = true")
        .assertSuccess()

      interpreter.execute(dictListCode, outputHandler = Some(outputHandler))
        .assertSuccess()
      val Seq(after1) = outputHandler.displayed()
      assert(
        after1.text == """[{"varName":"n","varSize":"","varShape":"","varContent":"2","varType":"Int","isMatrix":false},{"varName":"m","varSize":"","varShape":"","varContent":"true","varType":"Boolean","isMatrix":false}]"""
      )

      interpreter.execute("val m = 4")
        .assertSuccess()

      interpreter.execute(dictListCode, outputHandler = Some(outputHandler))
        .assertSuccess()
      val Seq(after2) = outputHandler.displayed()
      assert(
        after2.text == """[{"varName":"n","varSize":"","varShape":"","varContent":"2","varType":"Int","isMatrix":false},{"varName":"m","varSize":"","varShape":"","varContent":"4","varType":"Int","isMatrix":false}]"""
      )

      interpreter.execute("import scala.collection.mutable")
        .assertSuccess()

      interpreter.execute("trait ATrait")
        .assertSuccess()

      interpreter.execute("class AClass")
        .assertSuccess()

      interpreter.execute("abstract class AbstractClass")
        .assertSuccess()

      interpreter.execute("object AnObject")
        .assertSuccess()

      interpreter.execute("case class CaseClass()")
        .assertSuccess()

      interpreter.execute("case object CaseObject")
        .assertSuccess()

      interpreter.execute("type Str = String")
        .assertSuccess()

      interpreter.execute(dictListCode, outputHandler = Some(outputHandler))
        .assertSuccess()
      val Seq(after3) = outputHandler.displayed()
      assert(after3.text == after2.text)

      interpreter.execute("lazy val lz = 5")
        .assertSuccess()
      interpreter.execute("def d = 6")
        .assertSuccess()
      interpreter.execute("def f(i: Int) = i")
        .assertSuccess()
      interpreter.execute("private val priv = 7")
        .assertSuccess()
      // name of the result, like "res12"
      val listResName = resultName(interpreter.execute("List(1, 2)").assertSuccess())
      interpreter.execute("println(\"foo\")")
        .assertSuccess()

      interpreter.execute(dictListCode, outputHandler = Some(outputHandler))
        .assertSuccess()
      val Seq(after4) = outputHandler.displayed()
      val expectedAfter4 = after2.text.stripSuffix("]") +
        """,{"varName":"lz","varSize":"","varShape":"","varContent":"[lazy]","varType":"Int","isMatrix":false}""" +
        """,{"varName":"d","varSize":"","varShape":"","varContent":"[def]","varType":"Int","isMatrix":false}""" +
        s""",{"varName":"$listResName","varSize":"","varShape":"","varContent":"List(1, 2)","varType":"List[Int]","isMatrix":false}]"""
      assert(after4.text == expectedAfter4)

      // displays are listed with a summary of their content
      interpreter.execute("val h = Html(\"<b>a</b>\")")
        .assertSuccess()
      interpreter.execute(dictListCode, outputHandler = Some(outputHandler))
        .assertSuccess()
      val Seq(after5) = outputHandler.displayed()
      val expectedAfter5 = after4.text.stripSuffix("]") +
        """,{"varName":"h","varSize":"","varShape":"","varContent":"Html(\"<b>a</b>\")","varType":"Html","isMatrix":false}]"""
      assert(after5.text == expectedAfter5)

      // re-declaring a variable lists it once, at its new position
      interpreter.execute("val n = \"n\"")
        .assertSuccess()
      interpreter.execute(dictListCode, outputHandler = Some(outputHandler))
        .assertSuccess()
      val Seq(after6) = outputHandler.displayed()
      val nEntry =
        """{"varName":"n","varSize":"","varShape":"","varContent":"2","varType":"Int","isMatrix":false},"""
      assert(after5.text.contains(nEntry))
      val expectedAfter6 = after5.text.replace(nEntry, "").stripSuffix("]") +
        """,{"varName":"n","varSize":"","varShape":"","varContent":"\"n\"","varType":"String","isMatrix":false}]"""
      assert(after6.text == expectedAfter6)
    }
    test("variable inspector") {
      variableInspectorTest()
    }
    test("variable inspector with several statements per cell") {
      val interpreter = newInterpreter()
      val initCode    = "_root_.almond.api.JupyterAPIHolder.value.VariableInspector.init()"
      assert(interpreter.execute(initCode).success)
      val res = interpreter.execute("val (a, b) = (1, \"foo\")\nval c = a + 1\nc * 2")
      assert(res.success)
      // like "res2_2"
      val resName = resultName(res)
      assert(resName.endsWith("_2"))
      val outputHandler = new MockOutputHandler
      val dictListCode  = "_root_.almond.api.JupyterAPIHolder.value.VariableInspector.dictList()"
      assert(interpreter.execute(dictListCode, outputHandler = Some(outputHandler)).success)
      val text = outputHandler.displayed()
        .flatMap(_.detailedData.get("text/plain").flatMap(_.asString))
        .mkString
      for (name <- Seq("a", "b", "c", resName))
        assert(text.contains(s""""varName":"$name""""))
    }
    test("variable inspector ignores private and synthetic definitions") {
      val interpreter = newInterpreter()
      val initCode    = "_root_.almond.api.JupyterAPIHolder.value.VariableInspector.init()"
      assert(interpreter.execute(initCode).success)
      assert(interpreter.execute("val a = 1").success)
      assert(interpreter.execute("private val priv = 3").success)
      assert(interpreter.execute("private lazy val privLazy = 4").success)
      assert(interpreter.execute("private def privDef = 5").success)
      assert(interpreter.execute("val `with$dollar` = 6").success)
      // the pattern val gets assigned to a synthetic val, like x$1, in Scala 2
      assert(interpreter.execute("val (b, _) = (2, 3)").success)
      // defines a val named _ in Scala 2.12
      assert(interpreter.execute("val _ = 7").success)
      val outputHandler = new MockOutputHandler
      val dictListCode  = "_root_.almond.api.JupyterAPIHolder.value.VariableInspector.dictList()"
      assert(interpreter.execute(dictListCode, outputHandler = Some(outputHandler)).success)
      val text = outputHandler.displayed()
        .flatMap(_.detailedData.get("text/plain").flatMap(_.asString))
        .mkString
      assert(
        text == """[{"varName":"a","varSize":"","varShape":"","varContent":"1","varType":"Int","isMatrix":false},{"varName":"b","varSize":"","varShape":"","varContent":"2","varType":"Int","isMatrix":false}]"""
      )
    }
    test("variable inspector named tuples") {
      if (TestUtil.hasNamedTuples) {
        val interpreter = newInterpreter()
        val initCode    = "_root_.almond.api.JupyterAPIHolder.value.VariableInspector.init()"
        assert(interpreter.execute(initCode).success)
        assert(interpreter.execute("""val nt = (x = 1, y = "a")""").success)
        val outputHandler = new MockOutputHandler
        val dictListCode  = "_root_.almond.api.JupyterAPIHolder.value.VariableInspector.dictList()"
        assert(interpreter.execute(dictListCode, outputHandler = Some(outputHandler)).success)
        val text = outputHandler.displayed()
          .flatMap(_.detailedData.get("text/plain").flatMap(_.asString))
          .mkString
        assert(text.contains(""""varName":"nt""""))
        assert(text.contains(""""varType":"(x : Int, y : String)""""))
      }
    }
    test("capture checking") {
      // Cells keeping capabilities in vals need the capture checking support of our Ammonite
      // fork, and almond's own code around cells (variable inspector, result printing) should
      // not get in the way
      if (TestUtil.hasCaptureChecking) {
        val interpreter = newInterpreter()
        val initCode    = "_root_.almond.api.JupyterAPIHolder.value.VariableInspector.init()"
        assert(interpreter.execute(initCode).success)
        assert(interpreter.execute("import language.experimental.captureChecking").success)
        assert(interpreter.execute(
          "class Logger extends caps.SharedCapability { def log(s: String): Int = s.length }"
        ).success)
        val res = interpreter.execute("val l = new Logger")
        assert(res.success)
        // capture checking syntax, only parsed fine with the import of an earlier cell in effect
        assert(
          interpreter.execute("def f(x: Logger^): () ->{x} Int = () => x.log(\"abc\")").success
        )
        assert(interpreter.execute("val g = f(l)").success)
        val res0        = interpreter.execute("g()")
        val expectedRes = ExecuteResult.Success(DisplayData.text("res7: Int = 3"))
        assert(res0 == expectedRes)

        val outputHandler = new MockOutputHandler
        val dictListCode  = "_root_.almond.api.JupyterAPIHolder.value.VariableInspector.dictList()"
        assert(interpreter.execute(dictListCode, outputHandler = Some(outputHandler)).success)
        val text = outputHandler.displayed()
          .flatMap(_.detailedData.get("text/plain").flatMap(_.asString))
          .mkString
        assert(text.contains(""""varName":"l""""))

        // leaks are still reported
        assert(interpreter.execute(
          "def withLogger[T](op: Logger^ => T): T = op(new Logger)"
        ).success)
        val errors = new StringBuilder
        val errOutputHandler = new MockOutputHandler {
          override def stderr(s: String): Unit = errors.append(s)
          override def canOutput(): Boolean    = true
        }
        val leak = interpreter.execute(
          "val leaked = withLogger(l2 => () => l2.log(\"leak\"))",
          outputHandler = Some(errOutputHandler)
        )
        assert(!leak.success)
        assert(errors.toString.contains("outlives its scope"))
      }
    }
    test("futures outside of cell results") {
      // With background variable updates, futures in cell results are rendered as placeholders,
      // that get updated upon completion. Elsewhere, they should be printed as-is.
      val interpreter = new ScalaInterpreter(
        params = interpreterParams.copy(
          updateBackgroundVariablesEcOpt = Some(new almond.util.SequentialExecutionContext)
        ),
        logCtx = logCtx
      )
      def texts(outputHandler: MockOutputHandler): Seq[String] =
        outputHandler.displayed()
          .map(_.detailedData.get("text/plain").flatMap(_.asString).getOrElse(""))

      val initCode = "_root_.almond.api.JupyterAPIHolder.value.VariableInspector.init()"
      assert(interpreter.execute(initCode).success)
      assert(interpreter.execute("val f = scala.concurrent.Future.successful(2)").success)

      val dictListCode  = "_root_.almond.api.JupyterAPIHolder.value.VariableInspector.dictList()"
      val outputHandler = new MockOutputHandler
      assert(interpreter.execute(dictListCode, outputHandler = Some(outputHandler)).success)
      val Seq(list) = texts(outputHandler)
      assert(list.contains(
        """"varName":"f","varSize":"","varShape":"","varContent":"Future(Success(2))""""
      ))

      assert(interpreter.execute(
        "PrettyPrint(f).display()",
        outputHandler = Some(outputHandler)
      ).success)
      val Seq(prettyPrinted) = texts(outputHandler)
      assert(prettyPrinted == "Future(Success(2))")
    }

    test("shutdown") {
      test("without any execution") {
        val interp = new ScalaInterpreter(params = interpreterParams, logCtx = logCtx)
        interp.shutdown()
      }
      test("doesn't initialize lazy interpreter") {
        val interp = new ScalaInterpreter(
          params = interpreterParams.copy(
            predefCode = """val n: Int = sys.error("foo")""",
            lazyInit = true // predef throws here else
          ),
          logCtx = logCtx
        )
        // throws if shutdown initializes the interpreter, and runs the predef
        interp.shutdown()
      }
    }
  }

}
