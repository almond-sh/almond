package almond.integration

import almond.channels.{Channel, Message => RawMessage}
import almond.interpreter.Message
import almond.interpreter.messagehandlers.MessageHandler
import almond.protocol.{Execute => ProtocolExecute, _}
import almond.testkit.Conversation
import almond.testkit.Dsl._
import com.eed3si9n.expecty.Expecty.expect
import coursier.version.Version

import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID

import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters._
import scala.util.Properties

object Tests {

  private val sp = " "
  val ls         = System.lineSeparator()

  def jvmRepr()(implicit sessionId: SessionId, runner: Runner): Unit =
    runner.withSession() { implicit session =>
      execute("""class Bar(val value: String)""", "defined class Bar")
      execute(
        """kernel.register[Bar](bar => Map("text/plain" -> s"Bar(${bar.value})"))""",
        ""
      )
      execute(
        """val b = new Bar("other")""",
        "",
        displaysText = Seq("Bar(other)")
      )
    }

  def resultDisplay()(implicit sessionId: SessionId, runner: Runner): Unit =
    runner.withSession() { implicit session =>
      execute(
        """class Handle { override def toString = "Handle" }""",
        "defined class Handle"
      )
      execute(
        """class Thing extends almond.display.Display {
          |  def data() = Map("text/html" -> "<b>thing</b>")
          |  override def toString = "Thing"
          |}""".stripMargin,
        "defined class Thing"
      )
      execute(
        """almond.display.ResultDisplay.register(
          |  classOf[Handle],
          |  expressions = almond.display.ResultDisplay.Mode.Hidden
          |)
          |almond.display.ResultDisplay.register(
          |  classOf[Thing],
          |  definitions = almond.display.ResultDisplay.Mode.Text
          |)""".stripMargin,
        ""
      )
      execute("new Handle", "")
      execute("val h = new Handle", "h: Handle = Handle")
      execute("new Thing", "", displaysHtml = Seq("<b>thing</b>"))
      execute("val t = new Thing", "t: Thing = Thing")
    }

  def updatableDisplay()(implicit sessionId: SessionId, runner: Runner): Unit =
    runner.withSession() { implicit session =>
      execute(
        """val handle = Html("<b>foo</b>")""",
        "",
        displaysHtml = Seq("<b>foo</b>")
      )

      execute(
        """handle.withContent("<i>bzz</i>").update()""",
        "",
        displaysHtmlUpdates = Seq("<i>bzz</i>")
      )
    }

  def progressBar()(implicit sessionId: SessionId, runner: Runner): Unit =
    runner.withSession() { implicit session =>
      def bar(progress: Int) =
        s"<progress  style='width:60ex' max='3' value='$progress'></progress>"
      // the definition of bar isn't displayed again at the end of the cell, as it was
      // already displayed by bar.display()
      execute(
        """val bar = ProgressBar(0, 3)
          |bar.display()
          |for (i <- 1 to 3)
          |  bar.withProgress(i).update()""".stripMargin,
        "",
        displaysHtml = Seq(bar(0)),
        displaysHtmlUpdates = Seq(bar(1), bar(2), bar(3))
      )
      // a definition of an updatable display that wasn't displayed yet in the current cell
      // is displayed
      execute(
        "val bar2 = bar.withProgress(2)",
        "",
        displaysHtml = Seq(bar(2))
      )
      // displaying it again explicitly still works
      execute(
        "bar2",
        "",
        displaysHtml = Seq(bar(2))
      )
    }

  def clearOutput()(implicit sessionId: SessionId, runner: Runner): Unit =
    runner.withSession() { implicit session =>
      execute(
        """kernel.publish.html("<b>foo</b>")
          |kernel.publish.clearOutput()
          |kernel.publish.clearOutput(waitForNewOutput = true)""".stripMargin,
        "",
        displaysHtml = Seq("<b>foo</b>"),
        clearOutputs = Seq(false, true)
      )
    }

  def autoUpdateFutureUponCompletion(scalaVersion: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit = {

    val isScala2   = scalaVersion.startsWith("2.")
    val isScala212 = scalaVersion.startsWith("2.12.")

    runner.withSession() { implicit session =>

      execute(
        "import scala.concurrent.Future; import scala.concurrent.ExecutionContext.Implicits.global",
        // Multi-line with stripMargin seems to be a problem on our Windows CI for this test,
        // but not for the other ones using stripMargin…
        // Scala 3 trims the code of imports, Scala 2 keeps the space after the semicolon
        s"import scala.concurrent.Future;${if (isScala2) sp else ""}$ls" +
          s"import scala.concurrent.ExecutionContext.Implicits.global"
      )

      execute(
        "val f = Future { Thread.sleep(3000L); 2 }",
        "",
        displaysText = Seq("f: Future[Int] = [running]")
      )

      execute(
        "Thread.sleep(6000L)",
        "",
        // the update originates from the previous cell, but arrives while the third one is running
        displaysTextUpdates = Seq(
          // pprint doesn't print the field names of single-field case classes in Scala 3
          if (isScala2 && !isScala212) "f: Future[Int] = Success(value = 2)"
          else "f: Future[Int] = Success(2)"
        )
      )
    }
  }

  def autoUpdateFutureInBackgroundUponCompletion(scalaVersion: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit = {

    // same as above, except no cell is running when the future completes

    val isScala2   = scalaVersion.startsWith("2.")
    val isScala212 = scalaVersion.startsWith("2.12.")

    runner.withSession() { implicit session =>
      execute(
        "import scala.concurrent.Future; import scala.concurrent.ExecutionContext.Implicits.global",
        // Multi-line with stripMargin seems to be a problem on our Windows CI for this test,
        // but not for the other ones using stripMargin…
        // Scala 3 trims the code of imports, Scala 2 keeps the space after the semicolon
        s"import scala.concurrent.Future;${if (isScala2) sp else ""}$ls" +
          s"import scala.concurrent.ExecutionContext.Implicits.global"
      )

      execute(
        "val f = Future { Thread.sleep(3000L); 2 }",
        "",
        displaysText = Seq("f: Future[Int] = [running]"),
        displaysTextUpdates = Seq(
          // pprint doesn't print the field names of single-field case classes in Scala 3
          if (isScala2 && !isScala212) "f: Future[Int] = Success(value = 2)"
          else "f: Future[Int] = Success(2)"
        ),
        waitForUpdateDisplay = true
      )
    }
  }

  def autoUpdateRxStuffUponChange()(implicit sessionId: SessionId, runner: Runner): Unit =
    runner.withSession() { implicit session =>
      execute(
        "almondrx.setup()",
        "",
        ignoreStreams = true
      )

      execute(
        "val a = rx.Var(1)",
        "",
        displaysText = Seq(
          "a: rx.Var[Int] = 1"
        )
      )

      execute(
        "a() = 2",
        "",
        displaysTextUpdates = Seq(
          "a: rx.Var[Int] = 2"
        )
      )

      execute(
        "a() = 3",
        "",
        displaysTextUpdates = Seq(
          "a: rx.Var[Int] = 3"
        )
      )
    }

  def handleInterruptMessages()(implicit sessionId: SessionId, runner: Runner): Unit = {

    val interruptOnInput = MessageHandler(Channel.Input, Input.requestType) { msg =>
      Message(
        Header(
          msg_id = UUID.randomUUID().toString,
          username = "test",
          session = sessionId.sessionId,
          msg_type = Interrupt.requestType.messageType,
          version = Some(Protocol.versionStr)
        ),
        Interrupt.Request
      ).streamOn(Channel.Control)
    }

    val ignoreExpectedReplies = MessageHandler.discard {
      case (Channel.Publish, _)                                                                =>
      case (Channel.Requests, m) if m.header.msg_type == ProtocolExecute.replyType.messageType =>
      case (Channel.Control, m) if m.header.msg_type == Interrupt.replyType.messageType        =>
    }

    runner.withSession() { implicit session =>
      execute(
        "object Hook { @volatile var ran = false; @volatile var ammRan = false }",
        "defined object Hook"
      )
      // post-interrupt hooks can be added via the Almond API and via the Ammonite one
      execute(
        """val added = kernel.addPostInterruptHook("test", () => Hook.ran = true)""",
        "added: Boolean = true"
      )
      execute(
        """val ammAdded = interp.addPostInterruptHook("amm-test", () => Hook.ammRan = true)""",
        "ammAdded: Boolean = true"
      )
      // both APIs share the same hooks
      execute(
        "val sameHooks = kernel.postInterruptHooks() == interp.postInterruptHooks()",
        "sameHooks: Boolean = true"
      )
      execute(
        "val hookNames = interp.postInterruptHooks().map(_._1)",
        """hookNames: Seq[String] = List("test", "amm-test")"""
      )

      execute(
        "val n = scala.io.StdIn.readInt()",
        ignoreStreams = true,
        expectError = true,
        expectInterrupt = true,
        handler = interruptOnInput.orElse(ignoreExpectedReplies)
      )

      execute(
        """val s = "ok done"""",
        """s: String = "ok done""""
      )

      execute(
        "val hooksRan = (Hook.ran, Hook.ammRan)",
        "hooksRan: (Boolean, Boolean) = (true, true)"
      )
    }
  }

  private def ignoreInterruptReplies = MessageHandler.discard {
    case (Channel.Publish, _)                                                                =>
    case (Channel.Requests, m) if m.header.msg_type == ProtocolExecute.replyType.messageType =>
    case (Channel.Control, m) if m.header.msg_type == Interrupt.replyType.messageType        =>
  }

  /** Runs `f` once the running cell prints `text` (so that we know user code is running) */
  private def onStdout(text: String)(f: => fs2.Stream[cats.effect.IO, (Channel, RawMessage)])
    : MessageHandler =
    MessageHandler(Channel.Publish, ProtocolExecute.streamType) { msg =>
      if (msg.content.name == "stdout" && msg.content.text.contains(text)) f
      else fs2.Stream.empty
    }

  private def interruptRequest()(implicit sessionId: SessionId) =
    Message(
      Header(
        msg_id = UUID.randomUUID().toString,
        username = "test",
        session = sessionId.sessionId,
        msg_type = Interrupt.requestType.messageType,
        version = Some(Protocol.versionStr)
      ),
      Interrupt.Request
    ).streamOn(Channel.Control)

  /** Interrupts a cell with SIGINT, like Jupyter does by default */
  def interruptViaSignal()(implicit sessionId: SessionId, runner: Runner): Unit =
    runner.withSession() { implicit session =>
      execute(
        "object Hook { @volatile var ran = false; @volatile var ammRan = false }",
        "defined object Hook"
      )
      execute(
        """val added = kernel.addPostInterruptHook("test", () => Hook.ran = true)""",
        "added: Boolean = true"
      )
      execute(
        """val ammAdded = interp.addPostInterruptHook("amm-test", () => Hook.ammRan = true)""",
        "ammAdded: Boolean = true"
      )

      // SIGINT while no cell is running shouldn't kill the kernel (JVMs exit upon SIGINT by
      // default)
      session.sendInterruptSignal()
      Thread.sleep(1000L)
      execute("val stillAlive = true", "stillAlive: Boolean = true")

      val sendSignal = onStdout("sleeping") {
        fs2.Stream.exec(cats.effect.IO(session.sendInterruptSignal()))
      }

      // On JDK 20 and later, Thread.stop isn't supported, and the kernel calls Thread.interrupt:
      // Thread.sleep throws an InterruptedException. Before that, it calls Thread.stop. Either
      // way, the cell fails.
      execute(
        """println("sleeping")
          |Thread.sleep(30000L)
          |val n = "not interrupted"""".stripMargin,
        ignoreStreams = true,
        expectError = true,
        handler = sendSignal.orElse(ignoreInterruptReplies)
      )

      execute(
        "val hooksRan = (Hook.ran, Hook.ammRan)",
        "hooksRan: (Boolean, Boolean) = (true, true)"
      )
    }

  /** Interrupts a cell running code that doesn't check for interruptions
    *
    * With `Thread.interrupt`, the code runs to completion, and the interrupt flag of the thread is
    * still set when it's done. This checks that this flag doesn't break the publishing of the
    * result, nor the cells that follow.
    */
  def interruptIgnoredByUserCode()(implicit sessionId: SessionId, runner: Runner): Unit = {
    // --use-thread-interrupt is an option of the actual kernel, that the launcher (two-step
    // start-up) only passes along after a "--"
    val options =
      if (runner.differedStartUp) Seq("--", "--use-thread-interrupt")
      else Seq("--use-thread-interrupt")
    runner.withSession(options: _*) { implicit session =>
      val sendInterruptRequest = onStdout("waiting for interrupt") {
        interruptRequest()
      }

      execute(
        "object State { @volatile var interrupted = false }",
        "defined object State"
      )

      // The println at the end checks that the interrupt flag, still set at that point, doesn't
      // prevent publishing outputs
      execute(
        """println("waiting for interrupt")
          |locally {
          |  val deadline = System.nanoTime() + 30000000000L
          |  while (!State.interrupted && System.nanoTime() < deadline)
          |    State.interrupted = Thread.currentThread().isInterrupted()
          |}
          |println("done waiting")""".stripMargin,
        "",
        stdout = "waiting for interrupt" + ls + "done waiting" + ls,
        expectInterrupt = true,
        handler = sendInterruptRequest.orElse(ignoreInterruptReplies)
      )

      execute("val interrupted = State.interrupted", "interrupted: Boolean = true")

      execute(
        """Thread.sleep(10L)
          |val notInterrupted = !Thread.currentThread().isInterrupted()""".stripMargin,
        "notInterrupted: Boolean = true"
      )
    }
  }

  def exit()(implicit sessionId: SessionId, runner: Runner): Unit =
    runner.withSession() { implicit session =>
      execute(
        "val n = 2",
        "n: Int = 2"
      )

      execute(
        "exit",
        "",
        replyPayloads = Seq(
          """{"source":"ask_exit","keepkernel":false}"""
        )
      )
    }

  def trapOutput()(implicit sessionId: SessionId, runner: Runner): Unit =
    runner.withSession() { implicit session =>
      execute(
        "val n = 2",
        "n: Int = 2"
      )

      execute(
        """println("Hello")""",
        "",
        stdout = "",
        stderr = ""
      )

      execute(
        """System.err.println("Bbbb")""",
        "",
        stdout = "",
        stderr = ""
      )

      execute(
        "exit",
        "",
        stdout = "",
        stderr = ""
      )
    }

  def quietOutput(consoleOut: => String, consoleErr: => String, quiet: Boolean)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit = {
    runner.withSession() { implicit session =>
      execute(
        """System.err.print("test" + " err"); System.out.print("test" + " out")""",
        "",
        stdout = "test out",
        stderr = "test err"
      )

      if (quiet) {
        assert(!consoleOut.contains("test out"))
        assert(!consoleErr.contains("test err"))
      }
      else {
        assert(consoleOut.contains("test out"))
        assert(consoleErr.contains("test err"))
      }
    }
  }

  def quietOutputCompilationError(
    consoleOut: => String,
    consoleErr: => String,
    quiet: Boolean,
    scalaVersion: String
  )(implicit sessionId: SessionId, runner: Runner): Unit = {
    runner.withSession() { implicit session =>
      execute(
        """def thing(s: String) = ""; thing(Array(2))""",
        expectError = true,
        stdout = "",
        stderr =
          if (scalaVersion.startsWith("2."))
            """cmd1.sc:1: type mismatch;
              | found   : Array[Int]
              | required: String
              |def thing(s: String) = ""; val res1_1 = thing(Array(2))
              |                                                   ^
              |""".stripMargin
          else if (scalaVersion.startsWith("3.3."))
            """-- [E007] Type Mismatch Error: cmd1.sc:1:38 ------------------------------------
              |1 |def thing(s: String) = ""; thing(Array(2))
              |  |                                 ^^^^^^^^
              |  |Found:    Array[Int]
              |  |Required: String
              |  |
              |  |One of the following imports might make progress towards fixing the problem:
              |  |
              |  |  import sourcecode.Text.generate
              |  |  import utest.framework.GoldenFix.Span.generate
              |  |
              |  |
              |  | longer explanation available when compiling with `-explain`
              |""".stripMargin
          else
            """-- [E007] Type Mismatch Error: cmd1.sc:1:38 ------------------------------------
              |1 |def thing(s: String) = ""; thing(Array(2))
              |  |                                 ^^^^^^^^
              |  |                                 Found:    Array[Int]
              |  |                                 Required: String
              |  |
              |  | longer explanation available when compiling with `-explain`
              |""".stripMargin
      )

      val expectedMessage =
        if (scalaVersion.startsWith("2.")) "type mismatch;" else "Type Mismatch Error"
      assert(!quiet == consoleErr.contains(expectedMessage))
    }
  }

  def lastException()(implicit sessionId: SessionId, runner: Runner): Unit =
    runner.withSession() { implicit session =>
      execute(
        """val nullBefore = repl.lastException == null""",
        "nullBefore: Boolean = true"
      )
      execute("""sys.error("foo")""", expectError = true)
      execute("""val nullAfter = repl.lastException == null""", "nullAfter: Boolean = false")
    }

  def history()(implicit sessionId: SessionId, runner: Runner): Unit =
    runner.withSession() { implicit session =>
      execute(
        """val before = repl.history.toVector""",
        """before: Vector[String] = Vector("val before = repl.history.toVector")"""
      )
      execute("val a = 2", "a: Int = 2")
      execute("val b = a + 1", "b: Int = 3")
      execute(
        """val after = repl.history.toVector.mkString(",").toString""",
        """after: String = "val before = repl.history.toVector,val a = 2,val b = a + 1,val after = repl.history.toVector.mkString(\",\").toString""""
      )
    }

  def toreeAddJarFile(scalaVersion: String, sameCell: Boolean)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit =
    runner.withSession("--toree-magics") { implicit session =>

      val jar = coursierapi.Fetch.create()
        .addDependencies(coursierapi.Dependency.of("info.picocli", "picocli", "4.7.3"))
        .fetch()
        .asScala
        .head
      val jarUri = jar.toURI

      execute(
        "import picocli.CommandLine",
        errors = Seq(
          ("", "Compilation Failed", List("Compilation Failed"))
        ),
        ignoreStreams = true
      )

      if (sameCell)
        execute(
          s"%AddJar $jarUri" + ls +
            "import picocli.CommandLine" + ls,
          "import picocli.CommandLine",
          ignoreStreams = true,
          trimReplyLines = true
        )
      else {
        execute(
          s"%AddJar $jarUri",
          "",
          ignoreStreams = true,
          trimReplyLines = true
        )

        execute(
          "import picocli.CommandLine",
          "import picocli.CommandLine"
        )
      }
    }

  def toreeAddJarURL(scalaVersion: String, sameCell: Boolean)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit =
    runner.withSession("--toree-magics") { implicit session =>

      val jar = coursierapi.Fetch.create()
        .addDependencies(coursierapi.Dependency.of("info.picocli", "picocli", "4.7.3"))
        .fetchResult()
        .getArtifacts
        .asScala
        .head
        .getKey
        .getUrl

      execute(
        "import picocli.CommandLine",
        errors = Seq(
          ("", "Compilation Failed", List("Compilation Failed"))
        ),
        ignoreStreams = true
      )

      if (sameCell)
        execute(
          s"%AddJar $jar" + ls +
            "import picocli.CommandLine" + ls,
          "import picocli.CommandLine",
          ignoreStreams = true,
          trimReplyLines = true
        )
      else {
        execute(
          s"%AddJar $jar",
          "",
          ignoreStreams = true,
          trimReplyLines = true
        )

        execute(
          "import picocli.CommandLine",
          "import picocli.CommandLine"
        )
      }
    }

  def toreeHtml()(implicit sessionId: SessionId, runner: Runner): Unit = {
    runner.withLauncherOptionsSession()("--toree-magics", "--toree-api") {
      implicit session =>

        execute(
          """%%html
            |<p>
            |<b>Hello</b>
            |</p>
            |""".stripMargin,
          "",
          displaysHtml = Seq(
            """<p>
              |<b>Hello</b>
              |</p>
              |""".stripMargin
          )
        )

        execute(
          """kernel.display.html("<p><b>Hello</b></p>")""",
          "",
          displaysHtml = Seq("<p><b>Hello</b></p>")
        )
    }
  }

  lazy val java17Cmd: String = {
    val isAtLeastJava17 =
      scala.util.Try(sys.props("java.version").takeWhile(_.isDigit).toInt).toOption.exists(_ >= 17)
    val javaHome =
      if (isAtLeastJava17) new File(sys.props("java.home"))
      else coursierapi.JvmManager.create().get("17")
    val ext = if (Properties.isWin) ".exe" else ""
    new File(javaHome, "bin/java" + ext).toString
  }

  lazy val scalaCliVersion: String = sys.props.getOrElse(
    "almond.test.scala-cli-version",
    sys.error("almond.test.scala-cli-version Java property not set")
  )

  lazy val scalaCliLauncher: File =
    coursierapi.Cache.create()
      .get(coursierapi.Artifact.of(
        s"https://github.com/VirtusLab/scala-cli/releases/download/v$scalaCliVersion/scala-cli"
      ))

  def toreeAddJarCustomProtocol(scalaVersion: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit = {

    val picocliJar = coursierapi.Fetch.create()
      .addDependencies(coursierapi.Dependency.of("info.picocli", "picocli", "4.7.3"))
      .withCache(
        coursierapi.Cache.create()
          .withLogger(
            coursierapi.Logger.progressBars(
              runner.output.flatMap(_.outputStreamOpt).getOrElse(System.err)
            )
          )
      )
      .fetch()
      .asScala
      .head

    val pkg               = "almond.test.custom"
    val tmpDir            = os.temp.dir(prefix = "almond.add-jar-test")
    val escapedPicocliJar = picocliJar.toString.replace("\\", "\\\\")
    val code =
      s"""//> using scala "$scalaVersion"
         |package $pkg.foo
         |
         |class Handler extends java.net.URLStreamHandler {
         |  override def openConnection(url: java.net.URL): java.net.URLConnection =
         |    new java.net.URLConnection(url) {
         |      override def connect(): Unit = ()
         |      override def getInputStream(): java.io.InputStream =
         |        new java.io.FileInputStream(new java.io.File("$escapedPicocliJar"))
         |    }
         |}
         |""".stripMargin
    os.write(tmpDir / "FooURLConnection.scala", code)

    val extraCp = os.proc(
      java17Cmd,
      "-jar",
      scalaCliLauncher.toString,
      "--power",
      "compile",
      "--server=false",
      "--print-class-path",
      "."
    )
      .call(
        cwd = tmpDir,
        stdin = os.Inherit,
        stderr = runner.output.map(_.processOutput).getOrElse(os.Inherit)
      )
      .out.trim()

    val predef =
      s"""
         |private def registerPackage(): Unit = {
         |  val currentOpt = sys.props.get("java.protocol.handler.pkgs")
         |  val updatedValue = currentOpt.fold("")(_ + "|") + "$pkg"
         |  sys.props("java.protocol.handler.pkgs") = updatedValue
         |}
         |
         |private def resetHandlers(): Unit =
         |  try java.net.URL.setURLStreamHandlerFactory(null)
         |  catch {
         |    case e: Error => throw e// Ignore
         |  }
         |
         |registerPackage()
         |resetHandlers()
         |""".stripMargin

    val predefPath = tmpDir / "predef.sc"
    os.write(predefPath, predef)

    runner.withExtraClassPathSession(extraCp)("--toree-magics", "--predef", predefPath.toString) {
      implicit session =>

        execute(
          "import picocli.CommandLine",
          errors = Seq(
            ("", "Compilation Failed", List("Compilation Failed"))
          ),
          ignoreStreams = true
        )

        execute(
          "%AddJar foo://thing/a/b" + ls,
          "",
          trimReplyLines = true
        )

        execute(
          "import picocli.CommandLine",
          "import picocli.CommandLine"
        )
    }
  }

  def toreeCustomCellMagic()(implicit sessionId: SessionId, runner: Runner): Unit = {

    val predef =
      """almond.toree.CellMagicHook.addHandler("Test") { (_, content) =>
        |  import almond.api.JupyterApi
        |  import almond.interpreter.api.DisplayData
        |
        |  Left(JupyterApi.ExecuteHookResult.Success(DisplayData.text(content)))
        |}
        |
        |almond.toree.CellMagicHook.addHandler("thing") { (_, content) =>
        |  import almond.api.JupyterApi
        |  import almond.interpreter.api.DisplayData
        |
        |  val nl = System.lineSeparator()
        |  Right(s"val thing = {" + nl + content + nl + "}" + nl)
        |}
        |
        |almond.toree.LineMagicHook.addHandler("Greet") { (_, args) =>
        |  Right("val greeting = \"Hello " + args.mkString(" ") + "\"")
        |}
        |""".stripMargin

    val tmpDir     = os.temp.dir(prefix = "almond.custom-cell-magic-test")
    val predefPath = tmpDir / "predef.sc"
    os.write(predefPath, predef)

    runner.withLauncherOptionsSession()(
      "--toree-magics",
      "--predef",
      predefPath.toString
    ) { implicit session =>
      execute(
        """%%test
          |foo
          |a
          |""".stripMargin,
        """foo
          |a
          |""".stripMargin
      )

      execute(
        "%LsMagic",
        "",
        stdout =
          "Available line magics:" + ls +
            "%adddeps %addjar %greet %lsmagic %truncation" + ls +
            ls +
            "Available cell magics:" + ls +
            "%%html %%javascript %%test %%thing" + ls +
            ls
      )

      execute(
        """%%thing
          |println("Hello")
          |2
          |""".stripMargin,
        "thing: Int = 2",
        stdout =
          "Hello" + ls +
            "thing: Int = 2"
      )

      execute(
        "%GREET Alice",
        "greeting: String = \"Hello Alice\""
      )
    }
  }

  def compileOnly()(implicit sessionId: SessionId, runner: Runner): Unit =
    runner.withSession("--compile-only", "--toree-magics") { implicit session =>
      execute(
        """println("Hello from compile-only kernel")""",
        "",
        stdout = "",
        stderr = ""
      )

      execute(
        """System.err.println("Hello from compile-only kernel")""",
        "",
        stdout = "",
        stderr = ""
      )

      execute(
        "import picocli.CommandLine",
        errors = Seq(
          ("", "Compilation Failed", List("Compilation Failed"))
        ),
        ignoreStreams = true
      )

      execute(
        """%AddDeps info.picocli picocli 4.7.3 --transitive
          |""".stripMargin,
        "",
        ignoreStreams = true
      )

      execute(
        "new ListBuffer[String]",
        errors = Seq(
          ("", "Compilation Failed", List("Compilation Failed"))
        ),
        ignoreStreams = true
      )

      execute(
        "import picocli.CommandLine; import scala.collection.mutable.ListBuffer",
        "",
        stdout = "",
        stderr = ""
      )

      execute(
        "new ListBuffer[String]",
        "",
        stdout = "",
        stderr = ""
      )

      execute(
        "sys.exit(1)",
        "",
        stdout = "",
        stderr = ""
      )
    }

  def extraCp(scalaVersion: String, kernelShapelessVersion: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit = {

    val sbv = scalaVersion.split('.').take(2).mkString(".")

    val testShapelessVersion = "2.3.3" // no need to bump that one

    assert(kernelShapelessVersion != testShapelessVersion)

    val shapelessJar = coursierapi.Fetch.create()
      .addDependencies(
        coursierapi.Dependency.of("com.chuusai", "shapeless_" + sbv, testShapelessVersion)
          .withTransitive(false)
      )
      .fetch()
      .asScala
      .toList
    assert(shapelessJar.length == 1)

    runner.withSession("--extra-class-path", shapelessJar.mkString(File.pathSeparator)) {
      implicit session =>
        execute(
          "import shapeless._" + ls +
            """val l = 1 :: "aa" :: true :: HNil""",
          "import shapeless._" + ls +
            """l: Int :: String :: Boolean :: HNil = 1 :: "aa" :: true :: HNil"""
        )

        execute(
          s"""val check = HNil.getClass.getProtectionDomain.getCodeSource.getLocation.toExternalForm.endsWith("-$testShapelessVersion.jar")""",
          "check: Boolean = true"
        )

        execute(
          s"""val kernelCheck = kernel.kernelClassLoader.loadClass(HNil.getClass.getName).getProtectionDomain.getCodeSource.getLocation.toExternalForm.stripSuffix("/").stripSuffix("!").endsWith("-$kernelShapelessVersion.jar")""",
          "kernelCheck: Boolean = true"
        )
    }
  }

  def inspections(scalaVersion: String)(implicit sessionId: SessionId, runner: Runner): Unit = {

    def sbv =
      if (scalaVersion.startsWith("2.")) scalaVersion.split('.').take(2).mkString(".")
      else "3"

    // os-lib isn't on the class path of users, so we add it, along with its sources, to get
    // the docs of its methods
    val extraJars = Seq(Nil, Seq("sources")).flatMap { classifiers =>
      coursierapi.Fetch.create()
        .addDependencies(coursierapi.Dependency.of("com.lihaoyi", "os-lib_" + sbv, "0.9.0"))
        .addClassifiers(classifiers: _*)
        .fetch()
        .asScala
        .toList
    }

    runner.withSession("--extra-class-path", extraJars.mkString(File.pathSeparator)) {
      implicit session =>
        if (runner.differedStartUp)
          // In two step start up, we need the actual kernel to have started to get inspection results
          execute("val n = 2", "n: Int = 2")

        if (scalaVersion.startsWith("2.")) {
          val code   = "os.read"
          val result = inspect(code, code.length - 3, detailed = true)
          val expected = Seq(
            """<div><pre>os.read.type</pre><pre>Reads the contents of a `os.Path` or other `os.Source` as a
              |`java.lang.String`. Defaults to reading the entire file as UTF-8, but you can
              |also select a different `charSet` to use, and provide an `offset`/`count` to
              |read from if the source supports seeking.</pre></div>""".stripMargin
          )
          if (result != expected) {
            pprint.err.log(expected)
            pprint.err.log(result)
            pprint.err.log(expected.map(_.length))
            pprint.err.log(result.map(_.length))
          }
          expect(result == expected)
        }
        else {
          // Scala 3 inspections are only made of text, with ANSI colors
          def inspectText(code: String, pos: Int): Seq[String] =
            inspect(code, pos, detailed = true, mimeType = "text/plain")
              .flatMap(_.replaceAll("\u001b\\[[0-9;]*m", "").linesIterator)

          // the docs of Scala 3 libraries are read from their TASTy files
          val code   = "os.read"
          val result = inspectText(code, code.length - 3)
          if (!result.exists(_.startsWith("Reads the contents of a")))
            pprint.err.log(result)
          expect(result.exists(_.startsWith("Reads the contents of a")))

          // those of Java libraries from their source JARs
          val javaCode   = "coursierapi.Fetch.create().withFetchCacheIKnowWhatImDoing"
          val javaResult = inspectText(javaCode, javaCode.length - 3)
          if (!javaResult.exists(_.contains("Cache the list of artifacts itself.")))
            pprint.err.log(javaResult)
          expect(javaResult.exists(_.contains("Cache the list of artifacts itself.")))
        }
    }
  }

  def compilationError(scalaVersion: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit = {

    val errorOutput =
      if (scalaVersion.startsWith("2."))
        """cmd1.sc:2: not found: value foo
          |  foo
          |  ^
          |cmd1.sc:3: not found: value bar
          |  bar
          |  ^
          |cmd1.sc:4: not found: value other
          |  other
          |  ^
          |""".stripMargin
      else
        """-- [E006] Not Found Error: cmd1.sc:2:2 -----------------------------------------
          |2 |  foo
          |  |  ^^^
          |  |  Not found: foo
          |  |
          |  | longer explanation available when compiling with `-explain`
          |-- [E006] Not Found Error: cmd1.sc:3:2 -----------------------------------------
          |3 |  bar
          |  |  ^^^
          |  |  Not found: bar
          |  |
          |  | longer explanation available when compiling with `-explain`
          |-- [E006] Not Found Error: cmd1.sc:4:2 -----------------------------------------
          |4 |  other
          |  |  ^^^^^
          |  |  Not found: other
          |  |
          |  | longer explanation available when compiling with `-explain`
          |""".stripMargin

    runner.withSession() { implicit session =>
      execute(
        """val n = {
          |  foo
          |  bar
          |  other
          |}
          |""".stripMargin,
        expectError = true,
        stderr = errorOutput,
        errors = Seq(
          ("", "Compilation Failed", List("Compilation Failed"))
        )
      )
    }
  }

  // The Scala 3 compiler prints "***** missing reference" messages to System.err while compiling,
  // when looking for imports to suggest, with Scala 2.13 libraries like plotly-scala on the class
  // path (see MissingReferenceFilter)
  def noMissingReferenceMessages()(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit =
    runner.withSession() { implicit session =>
      execute(
        """//> using dep "org.plotly-scala:plotly-almond_2.13:0.8.5"
          |""".stripMargin,
        reply = "",
        ignoreStreams = true
      )
      execute(
        "plotly.Scatter(Seq(1, 2), Seq(3, 4)).notAMember",
        stderr =
          """-- [E008] Not Found Error: cmd2.sc:1:37 ----------------------------------------
            |1 |plotly.Scatter(Seq(1, 2), Seq(3, 4)).notAMember
            |  |^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
            |  |value notAMember is not a member of plotly.Scatter
            |""".stripMargin,
        errors = Seq(
          ("", "Compilation Failed", List("Compilation Failed"))
        )
      )
    }

  def addDependency(scalaVersion: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit =
    runner.withSession() { implicit session =>

      execute(
        """//> using dep "org.typelevel::cats-kernel:2.6.1"
          |import cats.kernel._
          |val msg =
          |  Monoid.instance[String]("", (a, b) => a + b)
          |    .combineAll(List("Hello", "", ""))
          |""".stripMargin,
        s"""import cats.kernel._
           |msg: String = "Hello"""".stripMargin
      )
    }

  def addDependencyWithClassifier(scalaVersion: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit = {

    // The natives-* artifacts of lwjgl only contain native libraries. Finding the one of the
    // requested classifier on the class path, but neither the one of the other classifier nor the
    // classes of the main lwjgl JAR, means the classifier was taken into account.
    val checks =
      """def found(path: String) = getClass.getClassLoader.getResource(path) != null
        |val linuxNativeLibFound = found("linux/x64/org/lwjgl/liblwjgl.so")
        |val macOsNativeLibFound = found("macos/x64/org/lwjgl/liblwjgl.dylib")
        |val mainJarFound = found("org/lwjgl/Version.class")
        |""".stripMargin

    // Each classifier is loaded in its own session, so that the other one isn't already there

    runner.withSession() { implicit session =>
      execute(
        """//> using dep "org.lwjgl:lwjgl:3.3.3,classifier=natives-linux"
          |""".stripMargin + checks,
        """defined function found
          |linuxNativeLibFound: Boolean = true
          |macOsNativeLibFound: Boolean = false
          |mainJarFound: Boolean = false""".stripMargin,
        ignoreStreams = true // ignoring coursier messages (printed when downloading things)
      )
    }

    // same thing via an import $ivy
    runner.withSession() { implicit session =>
      execute(
        """import $ivy.`org.lwjgl:lwjgl:3.3.3,classifier=natives-macos`
          |""".stripMargin + checks,
        s"""defined function found
           |linuxNativeLibFound: Boolean = false
           |macOsNativeLibFound: Boolean = true
           |mainJarFound: Boolean = false""".stripMargin,
        trimReplyLines = true,
        ignoreStreams = true
      )
    }
  }

  def addRepository(scalaVersion: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit =
    runner.withSession() { implicit session =>
      // jvm-repr ships with Almond, so this only checks that the directive is accepted
      execute(
        """//> using repository "jitpack"
          |//> using dep "com.github.jupyter:jvm-repr:0.4.0"
          |import jupyter._
          |""".stripMargin,
        "import jupyter._"
      )
    }

  def importFile(scalaVersion: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit =
    runner.withSession() { implicit session =>

      // scripts are looked up relative to the working directory of the kernel, that we don't
      // know from here, so we write them from the kernel itself (with java.nio, as os-lib
      // isn't on the class path of users)
      execute(
        """java.nio.file.Files.write(java.nio.file.Paths.get("Foo.sc"), "def foo() = \"bar\"\n".getBytes("UTF-8")): Unit""",
        ""
      )

      // Ammonite prints "Compiling …/Foo.sc" on stdout when compiling the script
      execute(
        "import $file.Foo",
        "",
        trimReplyLines = true,
        ignoreStreams = true
      )

      execute(
        "Foo.foo()",
        """res3: String = "bar""""
      )

      // scripts that changed are loaded again
      execute(
        """java.nio.file.Files.write(java.nio.file.Paths.get("Foo.sc"), "def foo() = \"baz\"\n".getBytes("UTF-8")): Unit""",
        ""
      )

      // Ammonite prints "Compiling …/Foo.sc" on stdout when compiling the script
      execute(
        "import $file.Foo",
        "",
        trimReplyLines = true,
        ignoreStreams = true
      )

      execute(
        "Foo.foo()",
        """res6: String = "baz""""
      )

      // via a directive
      execute(
        """locally {
          |  val path = java.nio.file.Paths.get("sub", "my-script.sc")
          |  java.nio.file.Files.createDirectories(path.getParent)
          |  java.nio.file.Files.write(path, "def value = 2\n".getBytes("UTF-8"))
          |  ()
          |}""".stripMargin,
        ""
      )

      execute(
        """//> using script sub/my-script.sc
          |val n = `my-script`.value
          |""".stripMargin,
        "n: Int = 2",
        ignoreStreams = true
      )
    }

  def addScalacOption(scalaVersion: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit =
    runner.withSession() { implicit session =>
      execute(
        """@deprecated("foo", "0.1")
          |def getValue0(): Int = 2
          |val n0 = getValue0()
          |""".stripMargin,
        """defined function getValue0
          |n0: Int = 2""".stripMargin,
        stderr =
          if (scalaVersion.startsWith("2."))
            """cmd1.sc:3: method getValue0 in class Helper is deprecated (since 0.1): foo
              |val n0 = getValue0()
              |         ^
              |""".stripMargin
          else
            """-- Warning: cmd1.sc:3:9 --------------------------------------------------------
              |3 |val n0 = getValue0()
              |  |         ^^^^^^^^^
              |  |         method getValue0 in class Helper is deprecated since 0.1: foo
              |""".stripMargin
      )

      val scalaVersion0 = Version(scalaVersion)
      val errorMessage =
        if (scalaVersion.startsWith("2.13."))
          if (scalaVersion0 >= Version("2.13.15") && scalaVersion0 < Version("2.13.18"))
            // we pass -deprecation, so we shouldn't get an advice about adding -deprecation
            // com-lihaoyi/Ammonite#1703 or a related PR should fix that
            """1 deprecation (since 0.1); re-run enabling -deprecation for details, or try -help
              |No warnings can be incurred under -Werror.
              |""".stripMargin
          else
            """cmd2.sc:4: method getValue in class Helper is deprecated (since 0.1): foo
              |val n = getValue()
              |        ^
              |No warnings can be incurred under -Werror.
              |""".stripMargin
        else if (scalaVersion.startsWith("2.12."))
          """cmd2.sc:4: method getValue in class Helper is deprecated (since 0.1): foo
            |val n = getValue()
            |        ^
            |No warnings can be incurred under -Xfatal-warnings.
            |""".stripMargin
        else if (scalaVersion.startsWith("3.3."))
          """-- Error: cmd2.sc:4:8 ----------------------------------------------------------
            |4 |val n = getValue()
            |  |        ^^^^^^^^
            |  |        method getValue in class Helper is deprecated since 0.1: foo
            |""".stripMargin
        else if (scalaVersion0 < Version("3.8.0"))
          """-- Warning: cmd2.sc:4:8 --------------------------------------------------------
            |4 |val n = getValue()
            |  |        ^^^^^^^^
            |  |        method getValue in class Helper is deprecated since 0.1: foo
            |No warnings can be incurred under -Werror (or -Xfatal-warnings)
            |""".stripMargin
        else
          """-- Warning: cmd2.sc:4:8 --------------------------------------------------------
            |4 |val n = getValue()
            |  |        ^^^^^^^^
            |  |        method getValue in class Helper is deprecated since 0.1: foo
            |No warnings can be incurred under -Werror
            |""".stripMargin

      // -Xfatal-warnings is a deprecated alias of -Werror from Scala 3.8 on
      val fatalWarningsOption =
        if (scalaVersion.startsWith("2.") || scalaVersion0 < Version("3.8.0")) "-Xfatal-warnings"
        else "-Werror"

      execute(
        s"""//> using option "$fatalWarningsOption" "-deprecation"
           |@deprecated("foo", "0.1")
           |def getValue(): Int = 2
           |val n = getValue()
           |""".stripMargin,
        expectError = true,
        stderr = errorMessage,
        errors = Seq(
          ("", "Compilation Failed", List("Compilation Failed"))
        )
      )
    }

  def completion(scalaVersion: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit =
    runner.withSession() { implicit session =>
      execute(
        "val l = 1 :: 2 :: Nil",
        "l: List[Int] = List(1, 2)"
      )
      val res = complete(
        "l.#"
      )

      // Scala 3.10.0 and later don't offer the deprecated ArrowAssoc.→ in completions anymore
      val offersUnicodeArrow =
        scalaVersion.startsWith("2.") || Version(scalaVersion) < Version("3.10.0")
      // Since Scala 3.10.1, completions also list the alternatives of members brought by
      // implicit conversions that the direct members don't shadow, like the deprecated
      // methods of IterableOnceExtensionMethods
      val offersConversionAlternatives =
        !scalaVersion.startsWith("2.") && Version(scalaVersion) >= Version("3.10.1")

      val expectedMatches =
        if (scalaVersion.startsWith("2.12"))
          Seq(
            "!=",
            "++",
            "++:",
            "+:",
            ":+",
            "::",
            ":::",
            "==",
            "WithFilter",
            "addString",
            "aggregate",
            "andThen",
            "apply",
            "applyOrElse",
            "asInstanceOf",
            "canEqual",
            "collect",
            "collectFirst",
            "combinations",
            "companion",
            "compose",
            "contains",
            "containsSlice",
            "copyToArray",
            "copyToBuffer",
            "corresponds",
            "count",
            "diff",
            "distinct",
            "drop",
            "dropRight",
            "dropWhile",
            "endsWith",
            "equals",
            "exists",
            "filter",
            "filterNot",
            "find",
            "flatMap",
            "flatten",
            "fold",
            "foldLeft",
            "foldRight",
            "forall",
            "foreach",
            "genericBuilder",
            "getClass",
            "groupBy",
            "grouped",
            "hasDefiniteSize",
            "hashCode",
            "head",
            "headOption",
            "indexOf",
            "indexOfSlice",
            "indexWhere",
            "indices",
            "init",
            "inits",
            "intersect",
            "isDefinedAt",
            "isEmpty",
            "isInstanceOf",
            "isTraversableAgain",
            "iterator",
            "last",
            "lastIndexOf",
            "lastIndexOfSlice",
            "lastIndexWhere",
            "lastOption",
            "length",
            "lengthCompare",
            "lift",
            "map",
            "mapConserve",
            "max",
            "maxBy",
            "min",
            "minBy",
            "mkString",
            "nonEmpty",
            "orElse",
            "padTo",
            "par",
            "partition",
            "patch",
            "permutations",
            "prefixLength",
            "product",
            "productArity",
            "productElement",
            "productIterator",
            "productPrefix",
            "reduce",
            "reduceLeft",
            "reduceLeftOption",
            "reduceOption",
            "reduceRight",
            "reduceRightOption",
            "repr",
            "reverse",
            "reverseIterator",
            "reverseMap",
            "reverse_:::",
            "runWith",
            "sameElements",
            "scan",
            "scanLeft",
            "scanRight",
            "segmentLength",
            "seq",
            "size",
            "slice",
            "sliding",
            "sortBy",
            "sortWith",
            "sorted",
            "span",
            "splitAt",
            "startsWith",
            "stringPrefix",
            "sum",
            "tail",
            "tails",
            "take",
            "takeRight",
            "takeWhile",
            "to",
            "toArray",
            "toBuffer",
            "toIndexedSeq",
            "toIterable",
            "toIterator",
            "toList",
            "toMap",
            "toParArray",
            "toSeq",
            "toSet",
            "toStream",
            "toString",
            "toTraversable",
            "toVector",
            "transpose",
            "union",
            "unzip",
            "unzip3",
            "updated",
            "view",
            "withFilter",
            "zip",
            "zipAll",
            "zipWithIndex"
          )
        else if (scalaVersion.startsWith("2.13."))
          Seq(
            "!=",
            "++",
            "++:",
            "+:",
            ":+",
            ":++",
            "::",
            ":::",
            "==",
            "`reverse_:::`",
            "addString",
            "andThen",
            "appended",
            "appendedAll",
            "apply",
            "applyOrElse",
            "asInstanceOf",
            "canEqual",
            "collect",
            "collectFirst",
            "combinations",
            "compose",
            "concat",
            "contains",
            "containsSlice",
            "copyToArray",
            "corresponds",
            "count",
            "diff",
            "distinct",
            "distinctBy",
            "drop",
            "dropRight",
            "dropWhile",
            "elementWise",
            "empty",
            "endsWith",
            "equals",
            "exists",
            "filter",
            "filterNot",
            "find",
            "findLast",
            "flatMap",
            "flatten",
            "fold",
            "foldLeft",
            "foldRight",
            "forall",
            "foreach",
            "getClass",
            "groupBy",
            "groupMap",
            "groupMapReduce",
            "grouped",
            "hashCode",
            "head",
            "headOption",
            "indexOf",
            "indexOfSlice",
            "indexWhere",
            "indices",
            "init",
            "inits",
            "intersect",
            "isDefinedAt",
            "isEmpty",
            "isInstanceOf",
            "isTraversableAgain",
            "iterableFactory",
            "iterator",
            "knownSize",
            "last",
            "lastIndexOf",
            "lastIndexOfSlice",
            "lastIndexWhere",
            "lastOption",
            "lazyZip",
            "length",
            "lengthCompare",
            "lengthIs",
            "lift",
            "map",
            "mapConserve",
            "max",
            "maxBy",
            "maxByOption",
            "maxOption",
            "min",
            "minBy",
            "minByOption",
            "minOption",
            "mkString",
            "nonEmpty",
            "orElse",
            "padTo",
            "partition",
            "partitionMap",
            "patch",
            "permutations",
            "prepended",
            "prependedAll",
            "product",
            "reduce",
            "reduceLeft",
            "reduceLeftOption",
            "reduceOption",
            "reduceRight",
            "reduceRightOption",
            "reverse",
            "reverseIterator",
            "runWith",
            "sameElements",
            "scan",
            "scanLeft",
            "scanRight",
            "search",
            "segmentLength",
            "size",
            "sizeCompare",
            "sizeIs",
            "slice",
            "sliding",
            "sortBy",
            "sortWith",
            "sorted",
            "span",
            "splitAt",
            "startsWith",
            "stepper",
            "sum",
            "tail",
            "tails",
            "take",
            "takeRight",
            "takeWhile",
            "tapEach",
            "to",
            "toArray",
            "toBuffer",
            "toIndexedSeq",
            "toList",
            "toMap",
            "toSeq",
            "toSet",
            "toString",
            "toVector",
            "transpose",
            "unapply",
            "unzip",
            "unzip3",
            "updated",
            "view",
            "withFilter",
            "zip",
            "zipAll",
            "zipWithIndex"
          )
        else
          Seq(
            "!=",
            "++",
            "++:",
            "+:",
            "->",
            "/:",
            ":+",
            ":++",
            "::",
            ":::",
            ":\\",
            "==",
            "CombinationsItr",
            "Maximized",
            "PermutationsItr",
            "addString",
            "aggregate",
            "andThen",
            "appended",
            "appendedAll",
            "apply",
            "applyOrElse",
            "asInstanceOf",
            "canEqual",
            "collect",
            "collectFirst",
            "combinations",
            "companion",
            "compose",
            "concat",
            "contains",
            "containsSlice",
            "copyToArray",
            "copyToBuffer",
            "corresponds",
            "count",
            "diff",
            "distinct",
            "distinctBy",
            "drop",
            "dropRight",
            "dropWhile",
            "elementWise",
            "empty",
            "endsWith",
            "ensuring",
            "equals",
            "exists",
            "filter",
            "filterNot",
            "find",
            "findLast",
            "flatMap",
            "flatten",
            "fold",
            "foldLeft",
            "foldRight",
            "forall",
            "foreach",
            "formatted",
            "getClass",
            "groupBy",
            "groupMap",
            "groupMapReduce",
            "grouped",
            "hasDefiniteSize",
            "hashCode",
            "head",
            "headOption",
            "indexOf",
            "indexOfSlice",
            "indexWhere",
            "indices",
            "init",
            "inits",
            "intersect",
            "isDefinedAt",
            "isEmpty",
            "isInstanceOf",
            "isTraversableAgain",
            "iterableFactory",
            "iterator",
            "knownSize",
            "last",
            "lastIndexOf",
            "lastIndexOfSlice",
            "lastIndexWhere",
            "lastOption",
            "lazyZip",
            "length",
            "lengthCompare",
            "lengthIs",
            "lift",
            "map",
            "mapConserve",
            "max",
            "maxBy",
            "maxByOption",
            "maxOption",
            "min",
            "minBy",
            "minByOption",
            "minOption",
            "mkString",
            "nn",
            "nonEmpty",
            "orElse",
            "padTo",
            "partition",
            "partitionMap",
            "patch",
            "permutations",
            "prefixLength",
            "prepended",
            "prependedAll",
            "product",
            "reduce",
            "reduceLeft",
            "reduceLeftOption",
            "reduceOption",
            "reduceRight",
            "reduceRightOption",
            "repr",
            "reverse",
            "reverseIterator",
            "reverseMap",
            "reverse_:::",
            "runWith",
            "runtimeChecked",
            "sameElements",
            "scan",
            "scanLeft",
            "scanRight",
            "search",
            "segmentLength",
            "seq",
            "size",
            "sizeCompare",
            "sizeIs",
            "slice",
            "sliding",
            "sortBy",
            "sortWith",
            "sorted",
            "span",
            "splitAt",
            "startsWith",
            "stepper",
            "sum",
            "tail",
            "tails",
            "take",
            "takeRight",
            "takeWhile",
            "tapEach",
            "to",
            "toArray",
            "toBuffer",
            "toIndexedSeq",
            "toIterable",
            "toIterator",
            "toList",
            "toMap",
            "toSeq",
            "toSet",
            "toStream",
            "toString",
            "toTraversable",
            "toVector",
            "transpose",
            "unapply",
            "union",
            "unzip",
            "unzip3",
            "updated",
            "view",
            "withFilter",
            "zip",
            "zipAll",
            "zipWithIndex",
            "→"
          ).filter(_ != "→" || offersUnicodeArrow)
      val matches = res.flatMap(_.matches)
      if (matches != expectedMatches) {
        pprint.err.log(expectedMatches)
        pprint.err.log(matches)
      }
      expect(matches == expectedMatches)

      val expectedTypes0 =
        if (scalaVersion.startsWith("2.12."))
          Seq(
            ("!=", "Method"),
            ("++", "Method"),
            ("++:", "Method"),
            ("+:", "Method"),
            (":+", "Method"),
            ("::", "Method"),
            (":::", "Method"),
            ("==", "Method"),
            ("WithFilter", "Class"),
            ("addString", "Method"),
            ("aggregate", "Method"),
            ("andThen", "Method"),
            ("apply", "Method"),
            ("applyOrElse", "Method"),
            ("asInstanceOf", "Method"),
            ("canEqual", "Method"),
            ("collect", "Method"),
            ("collectFirst", "Method"),
            ("combinations", "Method"),
            ("companion", "Method"),
            ("compose", "Method"),
            ("contains", "Method"),
            ("containsSlice", "Method"),
            ("copyToArray", "Method"),
            ("copyToBuffer", "Method"),
            ("corresponds", "Method"),
            ("count", "Method"),
            ("diff", "Method"),
            ("distinct", "Method"),
            ("drop", "Method"),
            ("dropRight", "Method"),
            ("dropWhile", "Method"),
            ("endsWith", "Method"),
            ("equals", "Method"),
            ("exists", "Method"),
            ("filter", "Method"),
            ("filterNot", "Method"),
            ("find", "Method"),
            ("flatMap", "Method"),
            ("flatten", "Method"),
            ("fold", "Method"),
            ("foldLeft", "Method"),
            ("foldRight", "Method"),
            ("forall", "Method"),
            ("foreach", "Method"),
            ("genericBuilder", "Method"),
            ("getClass", "Method"),
            ("groupBy", "Method"),
            ("grouped", "Method"),
            ("hasDefiniteSize", "Method"),
            ("hashCode", "Method"),
            ("head", "Method"),
            ("headOption", "Method"),
            ("indexOf", "Method"),
            ("indexOfSlice", "Method"),
            ("indexWhere", "Method"),
            ("indices", "Method"),
            ("init", "Method"),
            ("inits", "Method"),
            ("intersect", "Method"),
            ("isDefinedAt", "Method"),
            ("isEmpty", "Method"),
            ("isInstanceOf", "Method"),
            ("isTraversableAgain", "Method"),
            ("iterator", "Method"),
            ("last", "Method"),
            ("lastIndexOf", "Method"),
            ("lastIndexOfSlice", "Method"),
            ("lastIndexWhere", "Method"),
            ("lastOption", "Method"),
            ("length", "Method"),
            ("lengthCompare", "Method"),
            ("lift", "Method"),
            ("map", "Method"),
            ("mapConserve", "Method"),
            ("max", "Method"),
            ("maxBy", "Method"),
            ("min", "Method"),
            ("minBy", "Method"),
            ("mkString", "Method"),
            ("nonEmpty", "Method"),
            ("orElse", "Method"),
            ("padTo", "Method"),
            ("par", "Method"),
            ("partition", "Method"),
            ("patch", "Method"),
            ("permutations", "Method"),
            ("prefixLength", "Method"),
            ("product", "Method"),
            ("productArity", "Method"),
            ("productElement", "Method"),
            ("productIterator", "Method"),
            ("productPrefix", "Method"),
            ("reduce", "Method"),
            ("reduceLeft", "Method"),
            ("reduceLeftOption", "Method"),
            ("reduceOption", "Method"),
            ("reduceRight", "Method"),
            ("reduceRightOption", "Method"),
            ("repr", "Method"),
            ("reverse", "Method"),
            ("reverseIterator", "Method"),
            ("reverseMap", "Method"),
            ("reverse_:::", "Method"),
            ("runWith", "Method"),
            ("sameElements", "Method"),
            ("scan", "Method"),
            ("scanLeft", "Method"),
            ("scanRight", "Method"),
            ("segmentLength", "Method"),
            ("seq", "Method"),
            ("size", "Method"),
            ("slice", "Method"),
            ("sliding", "Method"),
            ("sortBy", "Method"),
            ("sortWith", "Method"),
            ("sorted", "Method"),
            ("span", "Method"),
            ("splitAt", "Method"),
            ("startsWith", "Method"),
            ("stringPrefix", "Method"),
            ("sum", "Method"),
            ("tail", "Method"),
            ("tails", "Method"),
            ("take", "Method"),
            ("takeRight", "Method"),
            ("takeWhile", "Method"),
            ("to", "Method"),
            ("toArray", "Method"),
            ("toBuffer", "Method"),
            ("toIndexedSeq", "Method"),
            ("toIterable", "Method"),
            ("toIterator", "Method"),
            ("toList", "Method"),
            ("toMap", "Method"),
            ("toParArray", "Method"),
            ("toSeq", "Method"),
            ("toSet", "Method"),
            ("toStream", "Method"),
            ("toString", "Method"),
            ("toTraversable", "Method"),
            ("toVector", "Method"),
            ("transpose", "Method"),
            ("union", "Method"),
            ("unzip", "Method"),
            ("unzip3", "Method"),
            ("updated", "Method"),
            ("view", "Method"),
            ("withFilter", "Method"),
            ("zip", "Method"),
            ("zipAll", "Method"),
            ("zipWithIndex", "Method")
          )
        else if (scalaVersion.startsWith("2.13."))
          Seq(
            ("!=", "Method"),
            ("++", "Method"),
            ("++:", "Method"),
            ("+:", "Method"),
            (":+", "Method"),
            (":++", "Method"),
            ("::", "Method"),
            (":::", "Method"),
            ("==", "Method"),
            ("`reverse_:::`", "Method"),
            ("addString", "Method"),
            ("andThen", "Method"),
            ("appended", "Method"),
            ("appendedAll", "Method"),
            ("apply", "Method"),
            ("applyOrElse", "Method"),
            ("asInstanceOf", "Method"),
            ("canEqual", "Method"),
            ("collect", "Method"),
            ("collectFirst", "Method"),
            ("combinations", "Method"),
            ("compose", "Method"),
            ("concat", "Method"),
            ("contains", "Method"),
            ("containsSlice", "Method"),
            ("copyToArray", "Method"),
            ("corresponds", "Method"),
            ("count", "Method"),
            ("diff", "Method"),
            ("distinct", "Method"),
            ("distinctBy", "Method"),
            ("drop", "Method"),
            ("dropRight", "Method"),
            ("dropWhile", "Method"),
            ("elementWise", "Method"),
            ("empty", "Method"),
            ("endsWith", "Method"),
            ("equals", "Method"),
            ("exists", "Method"),
            ("filter", "Method"),
            ("filterNot", "Method"),
            ("find", "Method"),
            ("findLast", "Method"),
            ("flatMap", "Method"),
            ("flatten", "Method"),
            ("fold", "Method"),
            ("foldLeft", "Method"),
            ("foldRight", "Method"),
            ("forall", "Method"),
            ("foreach", "Method"),
            ("getClass", "Method"),
            ("groupBy", "Method"),
            ("groupMap", "Method"),
            ("groupMapReduce", "Method"),
            ("grouped", "Method"),
            ("hashCode", "Method"),
            ("head", "Method"),
            ("headOption", "Method"),
            ("indexOf", "Method"),
            ("indexOfSlice", "Method"),
            ("indexWhere", "Method"),
            ("indices", "Method"),
            ("init", "Method"),
            ("inits", "Method"),
            ("intersect", "Method"),
            ("isDefinedAt", "Method"),
            ("isEmpty", "Method"),
            ("isInstanceOf", "Method"),
            ("isTraversableAgain", "Method"),
            ("iterableFactory", "Method"),
            ("iterator", "Method"),
            ("knownSize", "Method"),
            ("last", "Method"),
            ("lastIndexOf", "Method"),
            ("lastIndexOfSlice", "Method"),
            ("lastIndexWhere", "Method"),
            ("lastOption", "Method"),
            ("lazyZip", "Method"),
            ("length", "Method"),
            ("lengthCompare", "Method"),
            ("lengthIs", "Method"),
            ("lift", "Method"),
            ("map", "Method"),
            ("mapConserve", "Method"),
            ("max", "Method"),
            ("maxBy", "Method"),
            ("maxByOption", "Method"),
            ("maxOption", "Method"),
            ("min", "Method"),
            ("minBy", "Method"),
            ("minByOption", "Method"),
            ("minOption", "Method"),
            ("mkString", "Method"),
            ("nonEmpty", "Method"),
            ("orElse", "Method"),
            ("padTo", "Method"),
            ("partition", "Method"),
            ("partitionMap", "Method"),
            ("patch", "Method"),
            ("permutations", "Method"),
            ("prepended", "Method"),
            ("prependedAll", "Method"),
            ("product", "Method"),
            ("reduce", "Method"),
            ("reduceLeft", "Method"),
            ("reduceLeftOption", "Method"),
            ("reduceOption", "Method"),
            ("reduceRight", "Method"),
            ("reduceRightOption", "Method"),
            ("reverse", "Method"),
            ("reverseIterator", "Method"),
            ("runWith", "Method"),
            ("sameElements", "Method"),
            ("scan", "Method"),
            ("scanLeft", "Method"),
            ("scanRight", "Method"),
            ("search", "Method"),
            ("segmentLength", "Method"),
            ("size", "Method"),
            ("sizeCompare", "Method"),
            ("sizeIs", "Method"),
            ("slice", "Method"),
            ("sliding", "Method"),
            ("sortBy", "Method"),
            ("sortWith", "Method"),
            ("sorted", "Method"),
            ("span", "Method"),
            ("splitAt", "Method"),
            ("startsWith", "Method"),
            ("stepper", "Method"),
            ("sum", "Method"),
            ("tail", "Method"),
            ("tails", "Method"),
            ("take", "Method"),
            ("takeRight", "Method"),
            ("takeWhile", "Method"),
            ("tapEach", "Method"),
            ("to", "Method"),
            ("toArray", "Method"),
            ("toBuffer", "Method"),
            ("toIndexedSeq", "Method"),
            ("toList", "Method"),
            ("toMap", "Method"),
            ("toSeq", "Method"),
            ("toSet", "Method"),
            ("toString", "Method"),
            ("toVector", "Method"),
            ("transpose", "Method"),
            ("unapply", "Method"),
            ("unzip", "Method"),
            ("unzip3", "Method"),
            ("updated", "Method"),
            ("view", "Method"),
            ("withFilter", "Method"),
            ("zip", "Method"),
            ("zipAll", "Method"),
            ("zipWithIndex", "Method")
          )
        else
          Seq(
            ("!=", "Method"),
            ("++", "Method"),
            ("++:", "Method"),
            ("+:", "Method"),
            ("->", "Method"),
            ("/:", "Method"),
            (":+", "Method"),
            (":++", "Method"),
            ("::", "Method"),
            (":::", "Method"),
            (":\\", "Method"),
            ("==", "Method"),
            ("CombinationsItr", "Object"),
            ("Maximized", "Object"),
            ("PermutationsItr", "Object"),
            ("addString", "Method"),
            ("addString", "Method"),
            ("addString", "Method"),
            ("aggregate", "Method"),
            ("andThen", "Method"),
            ("andThen", "Method"),
            ("appended", "Method"),
            ("appendedAll", "Method"),
            ("apply", "Method"),
            ("applyOrElse", "Method"),
            ("asInstanceOf", "Method"),
            ("canEqual", "Method"),
            ("collect", "Method"),
            ("collectFirst", "Method"),
            ("combinations", "Method"),
            ("companion", "Method"),
            ("compose", "Method"),
            ("compose", "Method"),
            ("concat", "Method"),
            ("contains", "Method"),
            ("containsSlice", "Method"),
            ("copyToArray", "Method"),
            ("copyToArray", "Method"),
            ("copyToArray", "Method"),
            ("copyToBuffer", "Method"),
            ("corresponds", "Method"),
            ("corresponds", "Method"),
            ("count", "Method"),
            ("diff", "Method"),
            ("distinct", "Method"),
            ("distinctBy", "Method"),
            ("drop", "Method"),
            ("dropRight", "Method"),
            ("dropWhile", "Method"),
            ("elementWise", "Method"),
            ("empty", "Method"),
            ("endsWith", "Method"),
            ("ensuring", "Method"),
            ("ensuring", "Method"),
            ("ensuring", "Method"),
            ("ensuring", "Method"),
            ("equals", "Method"),
            ("exists", "Method"),
            ("filter", "Method"),
            ("filterNot", "Method"),
            ("find", "Method"),
            ("findLast", "Method"),
            ("flatMap", "Method"),
            ("flatten", "Method"),
            ("fold", "Method"),
            ("foldLeft", "Method"),
            ("foldRight", "Method"),
            ("forall", "Method"),
            ("foreach", "Method"),
            ("formatted", "Method"),
            ("getClass", "Method"),
            ("groupBy", "Method"),
            ("groupMap", "Method"),
            ("groupMapReduce", "Method"),
            ("grouped", "Method"),
            ("hasDefiniteSize", "Method"),
            ("hashCode", "Method"),
            ("head", "Method"),
            ("headOption", "Method"),
            ("indexOf", "Method"),
            ("indexOf", "Method"),
            ("indexOfSlice", "Method"),
            ("indexOfSlice", "Method"),
            ("indexWhere", "Method"),
            ("indexWhere", "Method"),
            ("indices", "Method"),
            ("init", "Method"),
            ("inits", "Method"),
            ("intersect", "Method"),
            ("isDefinedAt", "Method"),
            ("isEmpty", "Method"),
            ("isInstanceOf", "Method"),
            ("isTraversableAgain", "Method"),
            ("iterableFactory", "Method"),
            ("iterator", "Method"),
            ("knownSize", "Method"),
            ("last", "Method"),
            ("lastIndexOf", "Method"),
            ("lastIndexOfSlice", "Method"),
            ("lastIndexOfSlice", "Method"),
            ("lastIndexWhere", "Method"),
            ("lastIndexWhere", "Method"),
            ("lastOption", "Method"),
            ("lazyZip", "Method"),
            ("length", "Method"),
            ("lengthCompare", "Method"),
            ("lengthCompare", "Method"),
            ("lengthIs", "Method"),
            ("lift", "Method"),
            ("map", "Method"),
            ("mapConserve", "Method"),
            ("max", "Method"),
            ("maxBy", "Method"),
            ("maxByOption", "Method"),
            ("maxOption", "Method"),
            ("min", "Method"),
            ("minBy", "Method"),
            ("minByOption", "Method"),
            ("minOption", "Method"),
            ("mkString", "Method"),
            ("mkString", "Method"),
            ("mkString", "Method"),
            ("nn", "Method"),
            ("nonEmpty", "Method"),
            ("orElse", "Method"),
            ("padTo", "Method"),
            ("partition", "Method"),
            ("partitionMap", "Method"),
            ("patch", "Method"),
            ("permutations", "Method"),
            ("prefixLength", "Method"),
            ("prepended", "Method"),
            ("prependedAll", "Method"),
            ("product", "Method"),
            ("reduce", "Method"),
            ("reduceLeft", "Method"),
            ("reduceLeftOption", "Method"),
            ("reduceOption", "Method"),
            ("reduceRight", "Method"),
            ("reduceRightOption", "Method"),
            ("repr", "Method"),
            ("reverse", "Method"),
            ("reverseIterator", "Method"),
            ("reverseMap", "Method"),
            ("reverse_:::", "Method"),
            ("runWith", "Method"),
            ("runtimeChecked", "Method"),
            ("sameElements", "Method"),
            ("scan", "Method"),
            ("scanLeft", "Method"),
            ("scanRight", "Method"),
            ("search", "Method"),
            ("search", "Method"),
            ("segmentLength", "Method"),
            ("segmentLength", "Method"),
            ("seq", "Method"),
            ("size", "Method"),
            ("sizeCompare", "Method"),
            ("sizeCompare", "Method"),
            ("sizeIs", "Method"),
            ("slice", "Method"),
            ("sliding", "Method"),
            ("sliding", "Method"),
            ("sortBy", "Method"),
            ("sortWith", "Method"),
            ("sorted", "Method"),
            ("span", "Method"),
            ("splitAt", "Method"),
            ("startsWith", "Method"),
            ("stepper", "Method"),
            ("sum", "Method"),
            ("tail", "Method"),
            ("tails", "Method"),
            ("take", "Method"),
            ("takeRight", "Method"),
            ("takeWhile", "Method"),
            ("tapEach", "Method"),
            ("to", "Method"),
            ("toArray", "Method"),
            ("toBuffer", "Method"),
            ("toIndexedSeq", "Method"),
            ("toIterable", "Method"),
            ("toIterator", "Method"),
            ("toList", "Method"),
            ("toMap", "Method"),
            ("toSeq", "Method"),
            ("toSet", "Method"),
            ("toStream", "Method"),
            ("toString", "Method"),
            ("toTraversable", "Method"),
            ("toVector", "Method"),
            ("transpose", "Method"),
            ("unapply", "Method"),
            ("union", "Method"),
            ("unzip", "Method"),
            ("unzip3", "Method"),
            ("updated", "Method"),
            ("view", "Method"),
            ("view", "Method"),
            ("withFilter", "Method"),
            ("zip", "Method"),
            ("zipAll", "Method"),
            ("zipWithIndex", "Method"),
            ("→", "Method")
          ).filter(_._1 != "→" || offersUnicodeArrow)
      val expectedTypes =
        if (offersConversionAlternatives) {
          val conversionAlternatives = Seq(
            "copyToBuffer",
            "max",
            "min",
            "product",
            "reduce",
            "reduceLeft",
            "reduceLeftOption",
            "reduceOption",
            "reduceRight",
            "reduceRightOption",
            "sum"
          )
          (expectedTypes0 ++ conversionAlternatives.map((_, "Method"))).sorted
        }
        else expectedTypes0

      val metadata = ujson.read(res.head.metadata.value)
      val types    = metadata.obj("_jupyter_types_experimental")
      val types0 = types.arr.map { entry =>
        val entry0 = entry.obj
        (entry0("text").str, entry0("type").str)
      }
      // JupyterLab matches types with matches by index, and inserts the text of the former,
      // so these need to be aligned
      val texts = types0.map(_._1).toSeq
      if (texts != matches) {
        pprint.err.log(matches)
        pprint.err.log(texts)
      }
      expect(texts == matches)
      // the expected types list the kinds of all the symbols of a completion (overloads,
      // a class and its companion, …), but only one kind is sent per completion
      val unexpectedTypes = types0.filterNot(expectedTypes.toSet)
      if (unexpectedTypes.nonEmpty)
        pprint.err.log(unexpectedTypes)
      expect(unexpectedTypes.isEmpty)
    }

  def exceptionHandler()(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit = {

    val predef =
      """class CustomException(val value: String) extends Exception
        |
        |var customExceptionValues = List.empty[String]
        |
        |kernel.handleExceptions {
        |  case ex: CustomException =>
        |    customExceptionValues = ex.value :: customExceptionValues
        |}
        |""".stripMargin

    val tmpDir     = os.temp.dir(prefix = "almond.exception-handler-test")
    val predefPath = tmpDir / "predef.sc"
    os.write(predefPath, predef)

    runner.withSession("--predef", predefPath.toString) { implicit session =>
      execute(
        "customExceptionValues.reverse",
        "res1: List[String] = List()"
      )
      execute(
        """throw new CustomException("foo")""",
        expectError = true
      )
      execute(
        "customExceptionValues.reverse",
        """res3: List[String] = List("foo")"""
      )
      execute(
        """throw new CustomException("bar")""",
        expectError = true
      )
      execute(
        "customExceptionValues.reverse",
        """res5: List[String] = List("foo", "bar")"""
      )
    }
  }

  // several exception handlers, and one that uses stderr
  def moreExceptionHandlers()(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit = {

    val predef =
      """class CustomException(val value: String) extends Exception
        |
        |var customExceptionValues = List.empty[String]
        |
        |kernel.handleExceptions {
        |  case ex: CustomException =>
        |    customExceptionValues = ex.value :: customExceptionValues
        |  case ex: ArithmeticException =>
        |    System.err.println("Division by 0 detected")
        |}
        |""".stripMargin

    val tmpDir     = os.temp.dir(prefix = "almond.exception-handler-test")
    val predefPath = tmpDir / "predef.sc"
    os.write(predefPath, predef)

    runner.withSession("--predef", predefPath.toString) { implicit session =>
      execute(
        "customExceptionValues.reverse",
        "res1: List[String] = List()"
      )
      execute(
        """throw new CustomException("foo")""",
        expectError = true
      )
      execute(
        "customExceptionValues.reverse",
        """res3: List[String] = List("foo")"""
      )
      execute(
        """throw new CustomException("bar")""",
        expectError = true
      )
      execute(
        "customExceptionValues.reverse",
        """res5: List[String] = List("foo", "bar")"""
      )
      execute(
        """2 / 0""",
        expectError = true,
        stderr = "Division by 0 detected" + System.lineSeparator()
      )
    }
  }

  // several exception handlers, and one that uses stderr
  def metadata()(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit = {

    val predef =
      s"""kernel.handleExceptions {
         |  case ex: ArithmeticException =>
         |    System.err.println(
         |      "Detected division by 0 with metadata " +
         |        kernel.currentExecuteRequest().map(_.metadata) +
         |        ", and parent header entries " +
         |        kernel.currentExecuteRequest().flatMap(_.parentHeader).map(_.entries.toVector.sorted)
         |    )
         |}
         |""".stripMargin

    val tmpDir     = os.temp.dir(prefix = "almond.exception-handler-test")
    val predefPath = tmpDir / "predef.sc"
    os.write(predefPath, predef)

    runner.withSession("--predef", predefPath.toString) { implicit session =>
      execute(
        "2 / 0",
        metadata = RawJson("""{"foo": "thing"}""".getBytes(StandardCharsets.UTF_8)),
        parentHeaderOpt = Some(
          Header(
            msg_id = "msg_id_valuez",
            username = "username_valuez",
            session = "session_valuez",
            msg_type = "msg_type_valuez",
            version = None,
            rawContentOpt = Some(
              RawJson(
                """{
                  |  "msg_id": "msg_id_value",
                  |  "username": "username_value",
                  |  "session": "session_value",
                  |  "msg_type": "msg_type_value",
                  |  "otherThing": "otherThingValue",
                  |  "version": "5.4"
                  |}""".stripMargin.getBytes(StandardCharsets.UTF_8)
              )
            ),
            date = None
          )
        ),
        expectError = true,
        stderr =
          """Detected division by 0 with metadata Some({"foo": "thing"}), """ +
            """and parent header entries Some(Vector((msg_id,msg_id_value), (msg_type,msg_type_value), (otherThing,otherThingValue), (session,session_value), (username,username_value), (version,5.4)))""" +
            System.lineSeparator()
      )
    }
  }

  def almondJackson(scalaVersion: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit = {

    val predef =
      """import $ivy.`sh.almond::json-api-jackson:_`
        |import almond.api.AlmondJackson.Extensions._
        |import almond.interpreter.api.DisplayData
        |""".stripMargin

    val tmpDir     = os.temp.dir(prefix = "almond.jackson-api-test")
    val predefPath = tmpDir / "predef.sc"
    os.write(predefPath, predef)

    runner.withSession("--predef", predefPath.toString) {
      implicit session =>
        execute(
          """case class Data(foo: String, ok: Boolean)
            |val data = Seq(
            |  Data("thing", true),
            |  Data("other", false)
            |)
            |""".stripMargin,
          if (scalaVersion.startsWith("2.12."))
            """defined class Data
              |data: Seq[Data] = List(Data("thing", true), Data("other", false))""".stripMargin
          else
            """defined class Data
              |data: Seq[Data] = List(
              |  Data(foo = "thing", ok = true),
              |  Data(foo = "other", ok = false)
              |)""".stripMargin
        )
        execute(
          """publish.displayData("application/thing", data)""",
          "",
          displays = Seq(
            "application/thing" ->
              """[{"foo":"thing","ok":true},{"foo":"other","ok":false}]"""
          )
        )
        execute(
          "publish.addPayloadObject(data)",
          "",
          replyPayloads = Seq(
            """[{"foo":"thing","ok":true},{"foo":"other","ok":false}]"""
          )
        )
        val tq = "\"\"\""
        execute(
          s"""def data0 = {
             |  DisplayData()
             |    .addStringifiedJson("application/thing", $tq{"thing" -> "foo"}$tq)
             |    .add("application/other", $tq{"looks": "like JSON", "but": "sent as string"}$tq)
             |    .addJson("application/check", data)
             |}
             |publish.display(data0)
             |""".stripMargin,
          "defined function data0",
          displays = Seq(
            "application/thing" -> """{"thing" -> "foo"}""",
            "application/other" -> """"{\"looks\": \"like JSON\", \"but\": \"sent as string\"}"""",
            "application/check" -> """[{"foo":"thing","ok":true},{"foo":"other","ok":false}]"""
          )
        )
        execute(
          """def data0 = scala.collection.immutable.ListMap(
            |  "application/foo" -> "thing",
            |  "application/other" -> data
            |)
            |publish.displayDataObject(data0)
            |""".stripMargin,
          "defined function data0",
          displays = Seq(
            "application/foo"   -> "\"thing\"",
            "application/other" -> """[{"foo":"thing","ok":true},{"foo":"other","ok":false}]"""
          )
        )
        execute(
          """def data0 = {
            |  import java.util.LinkedHashMap
            |  val m = new LinkedHashMap[String, Any]
            |  m.put("application/foo", "thing")
            |  m.put("application/other", data)
            |  m
            |}
            |publish.displayDataObject(data0)
            |""".stripMargin,
          "defined function data0",
          displays = Seq(
            "application/foo"   -> "\"thing\"",
            "application/other" -> """[{"foo":"thing","ok":true},{"foo":"other","ok":false}]"""
          )
        )
    }
  }

  def customWrapperName()(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit =
    runner.withSession("--wrapper-name", "cell") { implicit session =>
      execute(
        "val n = 2 + 2",
        "n: Int = 4"
      )
      execute(
        "class C",
        "defined class C"
      )
      execute(
        """val className = classOf[C].getName.stripPrefix("ammonite.$sess.")""",
        "className: String = \"cell2$Helper$C\""
      )
    }

  def packageCells(scalaVersion: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit = {

    runner.withSession() { implicit session =>
      execute(
        """package thing
          |
          |object Thing {
          |  def value = 2
          |}
          |""".stripMargin,
        ""
      )
      execute(
        "import thing.Thing",
        "import thing.Thing"
      )
      execute(
        "val n = Thing.value + Thing.value",
        "n: Int = 4"
      )
      execute(
        """package thing
          |
          |object Other {
          |  def message = s"Thing value is ${Thing.value}"
          |}
          |""".stripMargin,
        ""
      )
      execute(
        "val message = thing.Other.message",
        """message: String = "Thing value is 2""""
      )
    }
  }

  private def customPkgNameTest(pkgName: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit =
    runner.withSession("--pkg-name", pkgName) { implicit session =>
      execute(
        "val n = 2 + 2",
        "n: Int = 4",
        ignoreStreams = true
      )
      execute(
        "val m = n + n",
        "m: Int = 8",
        ignoreStreams = true
      )
      execute(
        "class C",
        "defined class C",
        ignoreStreams = true
      )
      execute(
        "val className = classOf[C].getName",
        s"""className: String = "$pkgName.cmd3$$Helper$$C"""",
        ignoreStreams = true
      )
    }

  def customPkgName()(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit =
    customPkgNameTest("notebook.thing")

  def customShortPkgName()(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit =
    customPkgNameTest("notebook")

  def outputDirectory()(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit = {
    val dir = os.temp.dir(prefix = "almond-test")
    try {
      runner.withSession("--pkg-name", "foo.thing", "--output-dir", dir.toString) {
        implicit session =>
          execute(
            "class C",
            "defined class C",
            ignoreStreams = true
          )

          execute(
            "val clsName = new C().getClass.getName",
            """clsName: String = "foo.thing.cmd1$Helper$C""""
          )

          execute(
            "val cellClsName = classOf[foo.thing.cmd1].getName",
            """cellClsName: String = "foo.thing.cmd1""""
          )

          execute(
            """Thread.currentThread().getContextClassLoader.loadClass("foo.thing.cmd1$Helper$C")""",
            "ignored",
            ignoreReply = true
          )
      }

      runner.withSession("--pkg-name", "foo.other", "--output-dir", dir.toString) {
        implicit session =>
          execute(
            "class C",
            "defined class C",
            ignoreStreams = true
          )

          execute(
            "val clsName = new C().getClass.getName",
            """clsName: String = "foo.other.cmd1$Helper$C""""
          )

          execute(
            "val cellClsName = classOf[foo.other.cmd1].getName",
            """cellClsName: String = "foo.other.cmd1""""
          )

          execute(
            """Thread.currentThread().getContextClassLoader.loadClass("foo.other.cmd1$Helper$C")""",
            "ignored",
            ignoreReply = true
          )

          // classes from the first session shouldn't be available at compile-time in the second one
          execute(
            "val firstSessCellClsName = classOf[foo.thing.cmd1].getName",
            expectError = true,
            ignoreStreams = true,
            partialErrors = Seq(("", "Compilation Failed"))
          )

          // classes from the first session shouldn't be available at runtime in the second one
          execute(
            """Thread.currentThread().getContextClassLoader.loadClass("foo.thing.cmd1$Helper$C")""",
            expectError = true,
            partialErrors = Seq(("java.lang.ClassNotFoundException", "foo.thing.cmd1$Helper$C"))
          )
      }
    }
    finally
      os.remove.all(dir)
  }

  def throwableGetMessageThrows(scalaVersion: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit =
    runner.withSession() { implicit session =>
      execute(
        """class TestException extends Exception("") {
          |  override def getMessage: String = throw new NullPointerException
          |}
          |""".stripMargin,
        "defined class TestException"
      )

      val stackTrace =
        if (scalaVersion.startsWith("2.12."))
          Seq(
            "ammonite.$sess.cmd2$Helper.<init>(cmd2.sc:1)",
            "ammonite.$sess.cmd2$.<init>(cmd2.sc:6)",
            "ammonite.$sess.cmd2$.<clinit>(cmd2.sc:-1)"
          )
        else if (scalaVersion.startsWith("2.13."))
          Seq(
            "ammonite.$sess.cmd2$Helper.<init>(cmd2.sc:1)",
            "ammonite.$sess.cmd2$.<clinit>(cmd2.sc:6)"
          )
        else
          Seq(
            "ammonite.$sess.cmd2$Helper.<init>(cmd2.sc:1)",
            "ammonite.$sess.cmd2$.<clinit>(cmd2.sc:-1)"
          )

      execute(
        "throw new TestException",
        errors = Seq(
          (
            "ammonite.$sess.cmd1$Helper$TestException",
            "[no message: caught java.lang.NullPointerException]",
            List(
              "ammonite.$sess.cmd1$Helper$TestException: [no message: caught java.lang.NullPointerException]",
              "    ammonite.$sess.cmd1$Helper$TestException"
            ) ++ stackTrace.map("      " + _)
          )
        )
      )
    }

  def throwableGetStackTraceThrows(scalaVersion: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit =
    runner.withSession() { implicit session =>
      execute(
        """class TestException extends Exception("") {
          |  override def getStackTrace: Array[StackTraceElement] = throw new NullPointerException
          |}
          |""".stripMargin,
        "defined class TestException"
      )

      execute(
        "throw new TestException",
        errors = Seq(
          (
            "ammonite.$sess.cmd1$Helper$TestException",
            "",
            List(
              "ammonite.$sess.cmd1$Helper$TestException",
              "    ammonite.$sess.cmd1$Helper$TestException: ",
              "      Caught java.lang.NullPointerException while trying to get stack trace"
            )
          )
        )
      )
    }

  /** Using directives are only looked for in comments at the top of cells, so this is reported as a
    * parsing error of the cell code (its exact message depending on the Scala version). It used to
    * be reported as a malformed directive.
    */
  /** Invalid compiler options are reported with a one-line error on Scala 2, without breaking later
    * cells. Scala 3, like its compiler, only warns about unknown options.
    */
  def invalidCompilerOption(scalaVersion: String)(implicit
    sessionId: SessionId,
    runner: Runner
  ): Unit =
    runner.withSession() { implicit session =>
      if (scalaVersion.startsWith("2."))
        execute(
          """//> using option "-Xnot-an-option"
            |1
            |""".stripMargin,
          stdout = "",
          stderr = "",
          errors = {
            // prefixed with the position of the directive, by Ammonite
            val msg = "(console):1:11: bad option: '-Xnot-an-option'"
            Seq(("", msg, List(msg)))
          }
        )
      else
        execute(
          """//> using option "-Xnot-an-option"
            |1
            |""".stripMargin,
          "res1: Int = 1",
          // prefixed with the position of the directive, by Ammonite
          stderr =
            "(console):1:11: bad option '-Xnot-an-option' was ignored" + System.lineSeparator()
        )
      execute(
        "val n = 1 + 1",
        "n: Int = 2"
      )
    }

  def unclosedStringLitteral()(implicit sessionId: SessionId, runner: Runner): Unit =
    runner.withSession() { implicit session =>
      execute(
        """"aaa""",
        expectError = true,
        ignoreStreams = true
      )
      execute(
        "val n = 1 + 1",
        "n: Int = 2"
      )
    }

  /** The JARs on the class path of users, without their versions, with the Scala versions we test.
    *
    * These are scala-kernel-api and its dependencies, that users get without asking for them, and
    * whose versions take precedence over the ones of the dependencies they add. Update these lists
    * when a change of dependencies of scala-kernel-api, or a Scala version bump, changes them on
    * purpose.
    */
  private def expectedUserJars(scalaVersion: String): Seq[String] = {
    val isScala2 = scalaVersion.startsWith("2.")
    val sbv =
      if (isScala2) scalaVersion.split('.').take(2).mkString(".")
      else "3"
    val shared = Seq(
      // almond
      s"api_$sbv",
      s"scala-kernel-api_$sbv",
      // our Ammonite fork
      s"ammonite-compiler_$sbv",
      s"ammonite-repl-api_$sbv",
      s"ammonite-util_$sbv",
      // from ammonite-repl-api
      s"geny_$sbv",
      // the coursier API, from scala-kernel-api and ammonite-repl-api
      "interface",
      // from ammonite-util (pprint and scala-collection-compat also from scala-kernel-api)
      s"pprint_$sbv",
      s"fansi_$sbv",
      s"sourcecode_$sbv",
      s"scala-collection-compat_$sbv",
      "scala-library"
    )
    val scala2 = Seq(
      // from ammonite-compiler
      s"scalaparse_$sbv",
      s"fastparse_$sbv",
      s"scala-xml_$sbv",
      // the Scala 2 compiler
      "scala-compiler",
      "scala-reflect"
    )
    // from the Scala 2.13 compiler
    val scala213 = Seq(
      "jline",
      "java-diff-utils"
    )
    val scala3 = Seq(
      // from ammonite-compiler
      "asm",
      // the Scala 3 compiler
      s"scala3-library_$sbv",
      s"scala3-compiler_$sbv",
      "scala3-interfaces",
      s"tasty-core_$sbv",
      "compiler-interface",
      "util-interface"
    ) ++ {
      // the Scala 3 compiler depends on the ASM JARs themselves rather than on scala-asm since
      // 3.10.0 (asm itself is already there, from ammonite-compiler)
      if (isScala2 || Version(scalaVersion) < Version("3.10.0")) Seq("scala-asm")
      else Seq("asm-analysis", "asm-commons", "asm-tree", "asm-util")
    }
    val specific =
      if (sbv == "2.12") scala2
      else if (sbv == "2.13") scala2 ++ scala213
      else scala3
    shared ++ specific
  }

  def userClassPath(scalaVersion: String)(implicit sessionId: SessionId, runner: Runner): Unit =
    runner.withSession() { implicit session =>
      val expected = expectedUserJars(scalaVersion).map("\"" + _ + "\"").mkString(", ")
      // Walks the class loaders of the cell up to the system one (excluded, it has the JARs of the
      // launcher, and on Java 8 its parent has the ones of the JDK), and prints the JARs that
      // differ from the expected ones, so that a failure lists only those
      execute(
        s"""locally {
           |  def loaders(cl: ClassLoader): List[ClassLoader] =
           |    if (cl == null || cl == ClassLoader.getSystemClassLoader) Nil
           |    else cl :: loaders(cl.getParent)
           |  val jars = loaders(Thread.currentThread().getContextClassLoader)
           |    .flatMap {
           |      case cl: java.net.URLClassLoader => cl.getURLs.toList
           |      case _                           => Nil
           |    }
           |    // standalone launchers have URLs like jar:file:/…/launcher!/…/foo-1.0.jar!/
           |    .map(_.getPath.stripSuffix("!/").split('/').last)
           |    .filter(name => name.endsWith(".jar") && !name.endsWith("-sources.jar"))
           |    .map(_.stripSuffix(".jar").replaceFirst("-[0-9].*$$", ""))
           |    .distinct
           |  val expected = Seq[String]($expected)
           |  for (jar <- jars.diff(expected).sorted)
           |    println(s"unexpected: $$jar")
           |  for (jar <- expected.diff(jars).sorted)
           |    println(s"missing: $$jar")
           |}""".stripMargin,
        "",
        stdout = ""
      )
    }

  /** Sends a request of the Jupyter debugger protocol, and returns the content of its reply */
  private def debugRequest(
    conv: Conversation,
    seq: Int,
    command: String,
    arguments: ujson.Obj = ujson.Obj()
  ): ujson.Obj = {
    val request = ujson.Obj(
      "type"      -> "request",
      "seq"       -> seq,
      "command"   -> command,
      "arguments" -> arguments
    )
    val reply = conv.request(
      Channel.Control,
      Debug.requestType,
      RawJson(ujson.write(request).getBytes(StandardCharsets.UTF_8)),
      timeout = 2.minutes
    )
    expect(reply.header.msg_type == Debug.replyType.messageType)
    val content = ujson.Obj.from(ujson.read(reply.content.value).obj)
    expect(content("command").str == command)
    expect(content("request_seq").num.toInt == seq)
    content
  }

  /** Drives the debugger of a kernel like JupyterLab does, via the Jupyter debugger protocol
    *
    * This sets a breakpoint in a cell, runs it, inspects the stack and the variables of the paused
    * cell, steps, and resumes it. It then checks that a second debug session works, and that
    * disconnecting while a cell is paused (like JupyterLab does when users turn off its debugger)
    * resumes it.
    *
    * With the launcher, this also checks that it answers the debugInfo request front-ends send upon
    * connecting, before the actual kernel starts.
    */
  def debugger()(implicit sessionId: SessionId, runner: Runner): Unit =
    runner.withSession("--debugger") { implicit session =>
      if (runner.differedStartUp)
        Conversation() { conv =>
          val info = debugRequest(conv, 1, "debugInfo")
          expect(info("success").bool)
          expect(!info("body")("isStarted").bool)
          expect(info("body")("hashMethod").str == "Murmur2")
          // nothing to debug before the actual kernel starts
          val init = debugRequest(conv, 2, "initialize", ujson.Obj("adapterID" -> "almond"))
          expect(!init("success").bool)
        }

      execute("val warmup = 1", "warmup: Int = 1")

      Conversation() { conv =>

        import Codecs.unitCodec
        val kernelInfo = conv.request(Channel.Requests, KernelInfo.requestType, ())
        expect(ujson.read(kernelInfo.content.value).obj.get("debugger").contains(ujson.True))

        var seq = 0
        def dap(command: String, arguments: ujson.Obj = ujson.Obj()): ujson.Obj = {
          seq += 1
          val content = debugRequest(conv, seq, command, arguments)
          if (!content.value.get("success").contains(ujson.True))
            sys.error(s"Debug request $command failed: $content")
          content
        }
        def event(name: String): ujson.Obj =
          conv.await(s"$name debug event", 2.minutes) {
            case (Channel.Publish, m)
                if m.header.msg_type == Debug.eventType.messageType &&
                ujson.read(m.content.value)("event").str == name =>
              ujson.Obj.from(ujson.read(m.content.value).obj)
          }
        def executeCell(code: String): Header =
          conv.send(
            Channel.Requests,
            ProtocolExecute.requestType,
            ProtocolExecute.Request(code, stop_on_error = Some(true))
          )
        def executeReply(request: Header): ujson.Obj = {
          val reply = conv.reply(request, 2.minutes)
          conv.idle(request)
          ujson.Obj.from(ujson.read(reply.content.value).obj)
        }
        def executeResult(request: Header): String =
          conv.await("execute result") {
            case (Channel.Publish, m)
                if m.header.msg_type == ProtocolExecute.resultType.messageType &&
                m.parent_header.exists(_.msg_id == request.msg_id) =>
              ujson.read(m.content.value)("data")("text/plain").str
          }
        def topFrame(threadId: Int): ujson.Obj = {
          val frames = dap("stackTrace", ujson.Obj("threadId" -> threadId))("body")("stackFrames")
          ujson.Obj.from(frames.arr.head.obj)
        }
        def variables(frameId: Int): Map[String, String] =
          dap("scopes", ujson.Obj("frameId" -> frameId))("body")("scopes").arr.toVector
            .flatMap { scope =>
              val ref = scope("variablesReference")
              dap("variables", ujson.Obj("variablesReference" -> ref))("body")("variables").arr
            }
            .map(v => v("name").str -> v("value").str)
            .toMap

        def startSession(): Unit = {
          dap(
            "initialize",
            ujson.Obj(
              "clientID"             -> "almond-tests",
              "adapterID"            -> "almond",
              "pathFormat"           -> "path",
              "linesStartAt1"        -> true,
              "columnsStartAt1"      -> true,
              "supportsVariableType" -> true
            )
          )
          val info = dap("debugInfo")("body")
          expect(info("hashMethod").str == "Murmur2")
          dap("attach")
        }
        def setBreakpoint(code: String, line: Int): String = {
          val path = dap("dumpCell", ujson.Obj("code" -> code))("body")("sourcePath").str
          val bps = dap(
            "setBreakpoints",
            ujson.Obj(
              "source"      -> ujson.Obj("path" -> path),
              "breakpoints" -> ujson.Arr(ujson.Obj("line" -> line)),
              "lines"       -> ujson.Arr(line)
            )
          )("body")("breakpoints").arr
          expect(bps.length == 1)
          expect(bps.head("line").num.toInt == line)
          path
        }

        startSession()
        val code =
          """def f(x: Int) = {
            |  val y = x * 2
            |  y + 1
            |}
            |val r = f(20)
            |""".stripMargin
        val path = setBreakpoint(code, 2)
        dap("configurationDone")

        val exec     = executeCell(code)
        val threadId = event("stopped")("body")("threadId").num.toInt

        val frame = topFrame(threadId)
        expect(frame("source")("path").str == path)
        expect(frame("line").num.toInt == 2)
        val vars = variables(frame("id").num.toInt)
        expect(vars.get("x").contains("20"))

        dap("next", ujson.Obj("threadId" -> threadId))
        val threadId0 = event("stopped")("body")("threadId").num.toInt
        val frame0    = topFrame(threadId0)
        expect(frame0("source")("path").str == path)
        expect(frame0("line").num.toInt == 3)
        expect(variables(frame0("id").num.toInt).get("y").contains("40"))

        dap("continue", ujson.Obj("threadId" -> threadId0))
        event("continued")
        expect(executeReply(exec)("status").str == "ok")
        expect(executeResult(exec).linesIterator.toVector.last == "r: Int = 41")

        dap("disconnect", ujson.Obj("restart" -> false, "terminateDebuggee" -> false))

        // a second debug session, disconnecting while the cell is paused
        startSession()
        val code2 =
          """val a = r + 1
            |val b = a + 1
            |""".stripMargin
        val path2 = setBreakpoint(code2, 2)
        dap("configurationDone")
        val exec2 = executeCell(code2)
        val frame2 =
          topFrame(event("stopped")("body")("threadId").num.toInt)
        expect(frame2("source")("path").str == path2)
        expect(frame2("line").num.toInt == 2)
        dap("disconnect", ujson.Obj("restart" -> false, "terminateDebuggee" -> false))
        expect(executeReply(exec2)("status").str == "ok")
        expect(executeResult(exec2).linesIterator.toVector.last == "b: Int = 43")

        // the kernel still runs cells fine, without debugger
        val exec3 = executeCell("val c = b + 1")
        expect(executeReply(exec3)("status").str == "ok")
        expect(executeResult(exec3) == "c: Int = 44")
      }
    }
}
