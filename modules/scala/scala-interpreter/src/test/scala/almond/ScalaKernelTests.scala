package almond

import java.io.{ByteArrayOutputStream, File, PrintStream}
import java.net.{URI, URLClassLoader}
import java.nio.charset.StandardCharsets
import java.util.UUID

import almond.amm.AlmondCompilerLifecycleManager
import almond.channels.Channel
import almond.interpreter.Message
import almond.interpreter.messagehandlers.MessageHandler
import almond.interpreter.TestInterpreter.StringBOps
import almond.kernel.{Kernel, KernelThreads}
import almond.protocol.{Execute => ProtocolExecute, _}
import almond.testkit.{ClientStreams, Dsl}
import almond.testkit.TestLogging.logCtx
import almond.TestUtil.{IOOps, KernelOps, execute => executeMessage, interpreterParams, isScala212}
import almond.util.SequentialExecutionContext
import almond.util.ThreadUtil.{
  attemptShutdownExecutionContext,
  singleThreadedExecutionContextExecutorService
}
import ammonite.util.Colors
import cats.effect.IO
import fs2.Stream
import utest._

import scala.collection.compat._
import scala.collection.immutable.ListMap
import scala.jdk.CollectionConverters._
import java.net.URI

object ScalaKernelTests extends TestSuite {

  import almond.interpreter.TestInterpreter.StringBOps

  val interpreterEc  = singleThreadedExecutionContextExecutorService("test-interpreter")
  val cancellablesEc = singleThreadedExecutionContextExecutorService("test-cancellables")
  val bgVarEc        = new SequentialExecutionContext

  val threads = KernelThreads.create("test")

  implicit def runner: Dsl.Runner = TestUtil.kernelRunner(threads, interpreterEc, cancellablesEc)

  val sp = " "
  val ls = System.lineSeparator()

  val scalaVersion = ammonite.compiler.CompilerBuilder.scalaVersion

  override def utestAfterAll() = {
    threads.attemptShutdown()
    if (!attemptShutdownExecutionContext(interpreterEc))
      println(s"Don't know how to shutdown $interpreterEc")
  }

  def withConsoleRedirect(f: (=> String, => String) => Unit): Unit = {
    val consoleOut = new ByteArrayOutputStream()
    val consoleErr = new ByteArrayOutputStream()
    val outStream  = new PrintStream(consoleOut, true)
    val errStream  = new PrintStream(consoleErr, true)
    val oldOut     = System.out
    val oldErr     = System.err
    try {
      System.setOut(outStream)
      System.setErr(errStream)

      f(
        consoleOut.toString(StandardCharsets.UTF_8.name()),
        consoleErr.toString(StandardCharsets.UTF_8.name())
      )
    }
    finally {
      System.setOut(oldOut)
      System.setErr(oldErr)
    }
  }

  val tests = Tests {

    test("stdin") {

      val interpreter = new ScalaInterpreter(
        params = interpreterParams,
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      // How the pseudo-client behaves

      val inputHandler = MessageHandler(Channel.Input, Input.requestType) { msg =>

        val resp = Input.Reply("32")

        msg
          .clearParentHeader // leave parent_header empty, like the jupyter UI does (rather than filling it from the input_request message)
          .clearMetadata
          .update(Input.replyType, resp)
          .streamOn(Channel.Input)
      }

      val ignoreExpectedReplies = MessageHandler.discard {
        case (Channel.Publish, _)                                          =>
        case (Channel.Requests, m) if m.header.msg_type == "execute_reply" =>
      }

      // When the pseudo-client exits

      val exitMsgId = UUID.randomUUID().toString

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, m) =>
          IO.pure(
            m.header.msg_type == "execute_reply" &&
            m.parent_header.exists(_.msg_id == exitMsgId)
          )

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      // Initial messages from client

      val input = Stream(
        executeMessage("val n = scala.io.StdIn.readInt()"),
        executeMessage("val m = new java.util.Scanner(System.in).nextInt()"),
        executeMessage("""val s = "exit"""", msgId = exitMsgId)
      )

      val streams =
        ClientStreams.create(
          input,
          stopWhen,
          inputHandler.orElse(ignoreExpectedReplies),
          ioRuntime = threads.ioRuntime
        )

      kernel.run(streams.source, streams.sink, Nil)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      val replies = streams.executeReplies

      val expectedReplies = Map(
        1 -> "n: Int = 32",
        2 -> "m: Int = 32",
        3 -> """s: String = "exit""""
      )

      assert(replies == expectedReplies)
    }

    test("stop on error") {

      // There's something non-deterministic in this test.
      // It requires the 3 cells to execute to be sent at once at the beginning.
      // The exception running the first cell must make the kernel discard (not compile
      // nor run) the other two, that are queued.
      // That means, the other 2 cells must have been queued when the first cell's thrown
      // exception is caught by the kernel.
      // Because of that, we can't rely on individual calls to 'kernel.execute' like
      // the other tests do, as these send messages one after the other, sending the
      // next one when the previous one is done running (so no messages would be queued.)

      val interpreter = new ScalaInterpreter(
        params = interpreterParams,
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      val lastMsgId = UUID.randomUUID().toString

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, m) =>
          IO.pure(
            m.header.msg_type == "execute_reply" && m.parent_header.exists(_.msg_id == lastMsgId)
          )

      val input = Stream(
        executeMessage("""sys.error("foo")"""),
        executeMessage("val n = 2"),
        executeMessage("""val s = "other"""", lastMsgId)
      )

      val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

      kernel.run(streams.source, streams.sink, Nil)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      val messageTypes = streams.generatedMessageTypes()

      // no execute_input for the aborted cells
      val expectedMessageTypes = Seq(
        "execute_input",
        "error",
        "execute_reply",
        "execute_reply",
        "execute_reply"
      )

      assert(messageTypes == expectedMessageTypes)

      def checkError(ename: String, evalue: String, traceback: List[String]) = {
        assert(ename == "java.lang.RuntimeException")
        assert(evalue == "foo")
        assert(traceback.exists(_.contains("java.lang.RuntimeException: foo")))
        assert(traceback.exists(_.contains("ammonite.")))
      }

      val executeResultErrors = streams.executeResultErrors
      assert(executeResultErrors.size == 1)
      checkError(
        executeResultErrors.head.ename,
        executeResultErrors.head.evalue,
        executeResultErrors.head.traceback
      )

      val executeErrors = streams.executeErrors
      checkError(executeErrors(1)._1, executeErrors(1)._2, executeErrors(1)._3)

      val replies = streams.executeReplies

      // first code is in error, subsequent ones are cancelled because of the stop-on-error, so no results here
      val expectedReplies = Map()

      assert(replies == expectedReplies)
    }

    test("jvm-repr") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.jvmRepr()
    }

    test("result display") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.resultDisplay()
    }

    test("updatable display") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.updatableDisplay()
    }

    test("progress bar") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.progressBar()
    }

    test("clear output") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.clearOutput()
    }

    test("auto-update Future results upon completion") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.autoUpdateFutureUponCompletion(scalaVersion)
    }

    test("auto-update Future results in background upon completion") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.autoUpdateFutureInBackgroundUponCompletion(scalaVersion)
    }

    test("auto-update Rx stuff upon change") {
      if (isScala212) {
        implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
        almond.integration.Tests.autoUpdateRxStuffUponChange()
        ""
      }
      else
        "Disabled"
    }

    test("handle interrupt messages") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.handleInterruptMessages()
    }

    test("interrupt ignored by user code") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.interruptIgnoredByUserCode()
    }

    test("start from custom class loader") {

      val loader = new URLClassLoader(Array(), interpreterParams.initialClassLoader) {
        override def getResource(name: String) =
          if (name == "foo")
            URI.create("https://google.fr").toURL
          else
            super.getResource(name)
      }

      val interpreter = new ScalaInterpreter(
        params = interpreterParams.copy(
          initialClassLoader = loader
        ),
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      kernel.execute(
        """val url = Thread.currentThread().getContextClassLoader.getResource("foo")""",
        "url: java.net.URL = https://google.fr"
      )

      kernel.execute(
        """assert(url.toString == "https://google.fr")""",
        ""
      )
    }

    test("exit") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.exit()
    }

    test("trap output") {

      implicit val runner: Dsl.Runner = TestUtil.kernelRunner(
        threads,
        interpreterEc,
        cancellablesEc,
        processParams = _.copy(trapOutput = true)
      )
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      almond.integration.Tests.trapOutput()
    }

    test("quiet=false") {
      withConsoleRedirect { (stdout, stderr) =>
        implicit val runner: Dsl.Runner = TestUtil.kernelRunner(
          threads,
          interpreterEc,
          cancellablesEc,
          processParams = _.copy(quiet = false)
        )
        implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

        almond.integration.Tests.quietOutput(stdout, stderr, quiet = false)
      }
    }

    test("quiet=false compilation error") {
      withConsoleRedirect { (stdout, stderr) =>
        implicit val runner: Dsl.Runner = TestUtil.kernelRunner(
          threads,
          interpreterEc,
          cancellablesEc,
          processParams = _.copy(quiet = false)
        )
        implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

        almond.integration.Tests.quietOutputCompilationError(
          stdout,
          stderr,
          quiet = false,
          scalaVersion
        )
      }
    }

    test("quiet=true") {
      withConsoleRedirect { (stdout, stderr) =>
        implicit val runner: Dsl.Runner = TestUtil.kernelRunner(
          threads,
          interpreterEc,
          cancellablesEc,
          processParams = _.copy(quiet = true)
        )
        implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

        almond.integration.Tests.quietOutput(stdout, stderr, quiet = true)
      }
    }

    test("quiet=true compilation error") {
      withConsoleRedirect { (stdout, stderr) =>
        implicit val runner: Dsl.Runner = TestUtil.kernelRunner(
          threads,
          interpreterEc,
          cancellablesEc,
          processParams = _.copy(quiet = true)
        )
        implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

        almond.integration.Tests.quietOutputCompilationError(
          stdout,
          stderr,
          quiet = true,
          scalaVersion
        )
      }
    }

    test("last exception") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.lastException()
    }

    test("history") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.history()
    }

    test("history_request") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      runner.withSession() { implicit session =>
        assert(Dsl.history() == History.Reply.Simple(Nil))

        Dsl.execute("val a = 1", "a: Int = 1")
        Dsl.execute("val b = a + 2", "b: Int = 3")
        Dsl.execute("val a = 1", "a: Int = 1")

        // JupyterLab ConsoleHistory scratchpad request
        val tail = Dsl.history(
          History.Request(
            output = false,
            raw = true,
            hist_access_type = History.AccessType.Tail,
            n = Some(500)
          )
        )
        assert(
          tail == History.Reply.Simple(
            List(
              (1, 1, "val a = 1"),
              (1, 2, "val b = a + 2"),
              (1, 3, "val a = 1")
            )
          )
        )

        val uniqueSearch = Dsl.history(
          History.Request(
            output = false,
            raw = true,
            hist_access_type = History.AccessType.Search,
            pattern = Some("val *"),
            unique = true
          )
        )
        assert(
          uniqueSearch == History.Reply.Simple(
            List(
              (1, 2, "val b = a + 2"),
              (1, 3, "val a = 1")
            )
          )
        )
      }
    }

    test("update vars") {
      if (AlmondCompilerLifecycleManager.isAtLeast_2_12_7 && TestUtil.isScala2) {

        val interpreter = new ScalaInterpreter(
          params = interpreterParams.copy(
            updateBackgroundVariablesEcOpt = Some(bgVarEc)
          ),
          logCtx = logCtx
        )

        val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
          .unsafeRunTimedOrThrow(threads.ioRuntime)

        implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

        val lastMsgId = UUID.randomUUID().toString
        val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
          (_, m) =>
            IO.pure(
              m.header.msg_type == "execute_reply" && m.parent_header.exists(_.msg_id == lastMsgId)
            )

        // Initial messages from client

        val input = Stream(
          executeMessage("""var n = 2"""),
          executeMessage("""n = n + 1"""),
          executeMessage("""n += 2""", lastMsgId)
        )

        val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

        kernel.run(streams.source, streams.sink, Nil)
          .unsafeRunTimedOrThrow(threads.ioRuntime)

        val requestsMessageTypes = streams.generatedMessageTypes(Set(Channel.Requests)).toVector
        val publishMessageTypes  = streams.generatedMessageTypes(Set(Channel.Publish)).toVector

        val expectedRequestsMessageTypes = Seq(
          "execute_reply",
          "execute_reply",
          "execute_reply"
        )

        val expectedPublishMessageTypes = Seq(
          Set(
            "execute_input",
            "display_data"
          ),
          Set(
            "execute_input",
            "update_display_data"
          ),
          Set(
            "execute_input",
            "update_display_data"
          )
        )

        assert(requestsMessageTypes == expectedRequestsMessageTypes)
        assert(TestUtil.comparePublishMessageTypes(
          expectedPublishMessageTypes,
          publishMessageTypes
        ))

        val displayData = streams.displayData.map {
          case (d, b) =>
            val d0 = d.copy(
              data = ListMap(d.data.view.filterKeys(_ == "text/plain").toSeq: _*)
            )
            (d0, b)
        }
        val id = {
          val ids = displayData.flatMap(_._1.transient.display_id).toSet
          assert(ids.size == 1)
          ids.head
        }

        val expectedDisplayData = List(
          ProtocolExecute.DisplayData(
            ListMap("text/plain" -> RawJson("\"n: Int = 2\"".bytes)),
            ListMap(),
            ProtocolExecute.DisplayData.Transient(Some(id))
          ) -> false,
          ProtocolExecute.DisplayData(
            ListMap("text/plain" -> RawJson("\"n: Int = 3\"".bytes)),
            ListMap(),
            ProtocolExecute.DisplayData.Transient(Some(id))
          ) -> true,
          ProtocolExecute.DisplayData(
            ListMap("text/plain" -> RawJson("\"n: Int = 5\"".bytes)),
            ListMap(),
            ProtocolExecute.DisplayData.Transient(Some(id))
          ) -> true
        )

        assert(displayData == expectedDisplayData)
      }
    }

    test("coalesce var updates") {
      // see https://github.com/almond-sh/almond/issues/996
      if (AlmondCompilerLifecycleManager.isAtLeast_2_12_7 && TestUtil.isScala2) {

        val interpreter = new ScalaInterpreter(
          params = interpreterParams.copy(
            updateBackgroundVariablesEcOpt = Some(bgVarEc)
          ),
          logCtx = logCtx
        )

        val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
          .unsafeRunTimedOrThrow(threads.ioRuntime)

        implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

        val lastMsgId = UUID.randomUUID().toString
        val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
          (_, m) =>
            IO.pure(
              m.header.msg_type == "execute_reply" && m.parent_header.exists(_.msg_id == lastMsgId)
            )

        val count = 20000
        val input = Stream(
          executeMessage(
            """var funcCount = 0L
              |def fastLoop() = { funcCount += 1 }""".stripMargin
          ),
          executeMessage(s"for (i <- Iterator.range(0, $count)) fastLoop()", lastMsgId)
        )

        val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

        kernel.run(streams.source, streams.sink, Nil)
          .unsafeRunTimedOrThrow(threads.ioRuntime)

        val messageTypes =
          streams.generatedMessageTypes(Set(Channel.Publish, Channel.Requests)).toVector
        val (firstCell, rest) = messageTypes.splitAt(messageTypes.indexOf("execute_reply") + 1)
        assert(firstCell.count(_ == "display_data") == 1)
        // Not checking that execute_reply comes last: updates are enqueued before it, but via
        // the background messages queue, which Kernel merges with replies in a non-deterministic
        // order. They're still all received before the kernel stream completes.
        assert(rest.count(_ == "execute_reply") == 1)

        // Before updates were coalesced, one update was sent per increment
        val updateCount = rest.count(_ == "update_display_data")
        assert(updateCount >= 1)
        assert(updateCount < 100)

        import ClientStreams.RawJsonOps
        val updates = streams.displayData.collect {
          case (d, true) =>
            d.data.get("text/plain").map(_.stringOrEmpty).getOrElse("")
        }
        assert(updates.length == updateCount)
        // The latest value should have been sent by the time the cell is done
        val lastUpdate = updates.last
        assert(lastUpdate.linesIterator.next() == s"funcCount: Long = ${count}L")
      }
    }

    def updateLazyValsTest(): Unit = {

      val interpreter = new ScalaInterpreter(
        params = interpreterParams.copy(
          updateBackgroundVariablesEcOpt = Some(bgVarEc)
        ),
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      val lastMsgId = UUID.randomUUID().toString
      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, m) =>
          IO.pure(
            m.header.msg_type == "execute_reply" && m.parent_header.exists(_.msg_id == lastMsgId)
          )

      // Initial messages from client

      val input = Stream(
        executeMessage("""lazy val n = 2"""),
        executeMessage("""val a = { n; () }"""),
        executeMessage("""val b = { n; () }""", lastMsgId)
      )

      val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

      kernel.run(streams.source, streams.sink, Nil)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      val requestsMessageTypes = streams.generatedMessageTypes(Set(Channel.Requests)).toVector
      val publishMessageTypes  = streams.generatedMessageTypes(Set(Channel.Publish)).toVector

      val expectedRequestsMessageTypes = Seq(
        "execute_reply",
        "execute_reply",
        "execute_reply"
      )

      val expectedPublishMessageTypes = Seq(
        Set(
          "execute_input",
          "display_data"
        ),
        Set(
          "execute_input",
          "update_display_data"
        ),
        Set(
          "execute_input"
        )
      )

      assert(requestsMessageTypes == expectedRequestsMessageTypes)
      assert(TestUtil.comparePublishMessageTypes(expectedPublishMessageTypes, publishMessageTypes))

      val displayData = streams.displayData.map {
        case (d, b) =>
          val d0 = d.copy(
            data = ListMap(d.data.view.filterKeys(_ == "text/plain").toSeq: _*)
          )
          (d0, b)
      }
      val id = {
        val ids = displayData.flatMap(_._1.transient.display_id).toSet
        assert(ids.size == 1)
        ids.head
      }

      val expectedDisplayData = List(
        ProtocolExecute.DisplayData(
          ListMap("text/plain" -> RawJson("\"n: Int = [lazy]\"".bytes)),
          ListMap(),
          ProtocolExecute.DisplayData.Transient(Some(id))
        ) -> false,
        ProtocolExecute.DisplayData(
          ListMap("text/plain" -> RawJson("\"n: Int = 2\"".bytes)),
          ListMap(),
          ProtocolExecute.DisplayData.Transient(Some(id))
        ) -> true
      )

      assert(displayData == expectedDisplayData)
    }

    test("update lazy vals") {
      if (TestUtil.isScala2) updateLazyValsTest()
      else "disabled"
    }

    test("execute hooks") {

      val predef =
        """private val foos0 = new scala.collection.mutable.ListBuffer[String]
          |
          |def foos(): List[String] =
          |  foos0.result()
          |
          |kernel.addExecuteHook { code =>
          |  import almond.api.JupyterApi
          |
          |  var errorOpt = Option.empty[JupyterApi.ExecuteHookResult]
          |  val remainingCode = code.linesWithSeparators.zip(code.linesIterator)
          |    .map {
          |      case (originalLine, line) =>
          |        if (line == "%AddFoo") ""
          |        else if (line.startsWith("%AddFoo ")) {
          |          foos0 ++= line.split("\\s+").drop(1).toSeq
          |          ""
          |        }
          |        else if (line == "%Error") {
          |          errorOpt = Some(JupyterApi.ExecuteHookResult.Error("thing", "erroring", List("aa", "bb")))
          |          ""
          |        }
          |        else if (line == "%Abort") {
          |          errorOpt = Some(JupyterApi.ExecuteHookResult.Abort)
          |          ""
          |        }
          |        else if (line == "%Exit") {
          |          errorOpt = Some(JupyterApi.ExecuteHookResult.Exit)
          |          ""
          |        }
          |        else
          |          originalLine
          |    }
          |    .mkString
          |
          |  errorOpt.toLeft(remainingCode)
          |}
          |""".stripMargin

      val interpreter = new ScalaInterpreter(
        params = interpreterParams.copy(
          predefCode = predef
        ),
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      kernel.execute(
        "val before = foos()",
        "before: List[String] = List()"
      )
      kernel.execute("""%AddFoo a""", "")
      kernel.execute("""%AddFoo b""", "")
      kernel.execute(
        "val after = foos()",
        """after: List[String] = List("a", "b")"""
      )
      kernel.execute(
        "%Error",
        errors = Seq(
          ("thing", "erroring", List("thing: erroring", "    aa", "    bb"))
        )
      )
      kernel.execute("%Abort")
      kernel.execute(
        """val a = "a"
          |""".stripMargin,
        """a: String = "a""""
      )
      kernel.execute(
        """%Exit
          |val b = "b"
          |""".stripMargin,
        ""
      )
    }

    test("upfront dependencies") {

      val predef =
        """val predefName = classOf[picocli.CommandLine].getSimpleName
          |""".stripMargin

      val interpreter = new ScalaInterpreter(
        params = interpreterParams.copy(
          predefCode = predef,
          dependencies = Seq(dependency.parser.DependencyParser.parse("info.picocli:picocli:4.7.3")
            .fold(err => sys.error(err), identity))
        ),
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      kernel.execute(
        "val fromPredef = predefName",
        """fromPredef: String = "CommandLine""""
      )
      kernel.execute(
        "val fromCell = classOf[picocli.CommandLine.Command].getName",
        """fromCell: String = "picocli.CommandLine$Command""""
      )
    }

    test("simple exception handler") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.exceptionHandler()
    }

    test("more exception handlers") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.moreExceptionHandlers()
    }

    test("toree AddDeps") {
      toreeAddDepsTest()
    }
    // unsupported yet, needs tweaking in the Ammonite dependency parser
    // test("toree AddDeps intransitive") {
    //   toreeAddDepsTest(transitive = false)
    // }

    def toreeAddDepsTest(transitive: Boolean = true): Unit = {

      val interpreter = new ScalaInterpreter(
        params = interpreterParams.copy(
          toreeMagics = true
        ),
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      val sbv =
        if (scalaVersion.startsWith("2.")) scalaVersion.split('.').take(2).mkString(".")
        else "2.13" // dotty compat

      kernel.execute(
        "import org.scalacheck.ScalacheckShapeless",
        errors = Seq(
          ("", "Compilation Failed", List("Compilation Failed"))
        ),
        ignoreStreams = true
      )
      kernel.execute(
        "import org.scalacheck.Arbitrary",
        errors = Seq(
          ("", "Compilation Failed", List("Compilation Failed"))
        ),
        ignoreStreams = true
      )
      val suffix = if (transitive) " --transitive" else ""
      kernel.execute(
        s"%AddDeps     com.github.alexarchambault scalacheck-shapeless_1.16_$sbv 1.3.1" + suffix,
        "",
        ignoreStreams = true // ignoring coursier messages (that it prints when downloading things)
      )
      kernel.execute(
        "import org.scalacheck.ScalacheckShapeless",
        "import org.scalacheck.ScalacheckShapeless"
      )
      if (transitive)
        kernel.execute(
          "import org.scalacheck.Arbitrary",
          "import org.scalacheck.Arbitrary"
        )
      else
        kernel.execute(
          "import org.scalacheck.Arbitrary",
          errors = Seq(
            ("", "Compilation Failed", List("Compilation Failed"))
          ),
          ignoreStreams = true
        )
    }

    test("toree AddDeps repository") {

      val repoDir = os.temp.dir(prefix = "almond-toree-adddeps-repo")
      def removeRepoDir(): Unit =
        try os.remove.all(repoDir)
        catch {
          // the interpreter class loader keeps the JAR open, so Windows can't delete it
          case _: java.nio.file.FileSystemException if scala.util.Properties.isWin =>
        }
      val resourceName = "almond-toree-adddeps-test.txt"

      try {
        val baseDir = repoDir / "almond" / "test" / "toree-adddeps-test" / "0.1"
        os.makeDir.all(baseDir)
        os.write(
          baseDir / "toree-adddeps-test-0.1.pom",
          """<?xml version="1.0" encoding="UTF-8"?>
            |<project>
            |  <modelVersion>4.0.0</modelVersion>
            |  <groupId>almond.test</groupId>
            |  <artifactId>toree-adddeps-test</artifactId>
            |  <version>0.1</version>
            |</project>
            |""".stripMargin
        )
        val jarContent = {
          val baos = new ByteArrayOutputStream
          val zos  = new java.util.zip.ZipOutputStream(baos)
          zos.putNextEntry(new java.util.zip.ZipEntry(resourceName))
          zos.write("foo".getBytes(StandardCharsets.UTF_8))
          zos.closeEntry()
          zos.close()
          baos.toByteArray
        }
        os.write(baseDir / "toree-adddeps-test-0.1.jar", jarContent)

        val interpreter = new ScalaInterpreter(
          params = interpreterParams.copy(
            toreeMagics = true
          ),
          logCtx = logCtx
        )

        val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
          .unsafeRunTimedOrThrow(threads.ioRuntime)

        implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

        val repo = repoDir.toNIO.toUri.toASCIIString
        kernel.execute(
          s"%AddDeps almond.test toree-adddeps-test 0.1 --repository $repo",
          // Ammonite echoes the import $repo, with the backquoted repository blanked out
          "import $repo.$" + " " * (repo.length + 1) +
            (if (scalaVersion.startsWith("2.")) "; " else ";"),
          ignoreStreams =
            true // ignoring coursier messages (that it prints when downloading things)
        )
        kernel.execute(
          s"""val found = getClass.getClassLoader.getResource("$resourceName") != null""",
          "found: Boolean = true"
        )
      }
      finally removeRepoDir()
    }

    test("toree AddJar file") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.toreeAddJarFile(scalaVersion, sameCell = false)
    }

    test("toree AddJar file same cell") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.toreeAddJarFile(scalaVersion, sameCell = true)
    }

    test("toree AddJar URL") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.toreeAddJarURL(scalaVersion, sameCell = false)
    }

    test("toree AddJar URL same cell") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.toreeAddJarURL(scalaVersion, sameCell = true)
    }

    test("toree Html") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.toreeHtml()
    }

    test("toree Truncation") {

      val interpreter = new ScalaInterpreter(
        params = interpreterParams.copy(
          toreeMagics = true
        ),
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      val nl = System.lineSeparator()

      // magic-only cells get an execution count too, hence the result names

      kernel.execute(
        "%truncation",
        "",
        stdout =
          "Truncation is currently on" + nl
      )
      kernel.execute(
        "%truncation off",
        "",
        stdout =
          "Output will NOT be truncated" + nl
      )
      kernel.execute(
        "(1 to 200).toVector",
        "res3: Vector[Int] = " + (1 to 200).toVector.toString
      )
      kernel.execute(
        "%truncation on",
        "",
        stdout =
          "Output WILL be truncated." + nl
      )
      kernel.execute(
        "(1 to 200).toVector",
        "res5: Vector[Int] = " +
          (1 to 38)
            .toVector
            .map("  " + _ + "," + nl)
            .mkString("Vector(" + nl, "", "...")
      )
    }

    test("toree custom cell magic") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.toreeCustomCellMagic()
    }

    test("payloads") {

      val interpreter = new ScalaInterpreter(
        params = interpreterParams,
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      val tq = "\"\"\""

      // simple payload
      kernel.execute(
        """publish.addPayload("{}")""",
        "",
        replyPayloads = Seq("{}")
      )

      // multiple payloads
      kernel.execute(
        s"""publish.addPayload($tq{"source": "foo"}$tq); publish.addPayload($tq{"source": "thing"}$tq)""",
        "",
        replyPayloads = Seq("""{"source": "foo"}""", """{"source": "thing"}""")
      )

      // payload in cell that throws an exception, not sent in the error reply
      kernel.execute(
        s"""publish.addPayload($tq{"source": "other"}$tq); throw new Exception("foo")""",
        replyPayloads = Nil,
        expectError = true
      )
    }

    test("no payload from exception handler") {

      val tq = "\"\"\""
      val predef =
        s"""class CustomException(val value: String) extends Exception
           |
           |kernel.handleExceptions {
           |  case ex: CustomException =>
           |    publish.addPayload(s$tq{"source": "foo", "value": "$${ex.value}"}$tq)
           |}
           |""".stripMargin

      val interpreter = new ScalaInterpreter(
        params = interpreterParams.copy(
          predefCode = predef
        ),
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      // error replies don't have payloads
      kernel.execute(
        """throw new CustomException("thing")""",
        expectError = true,
        replyPayloads = Nil
      )
    }

    test("post-run hooks") {

      val predef =
        """
          |kernel.addPostRunHook { res =>
          |  System.err.println(res)
          |  res
          |}
          |
          |import almond.interpreter.api._
          |""".stripMargin

      val interpreter = new ScalaInterpreter(
        params = interpreterParams.copy(
          predefCode = predef
        ),
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      kernel.execute(
        "val n = 2",
        "n: Int = 2",
        stderr =
          "Success(DisplayData(ListMap(text/plain -> String(n: Int = 2)), ListMap(), None))" + System.lineSeparator()
      )
      kernel.execute(
        """kernel.addPostRunHook { res =>
          |  if (res.asError.exists(_.message.contains("THE ERROR")))
          |    ExecuteResult.Success(DisplayData.text("avoided THE ERROR"))
          |  else
          |    res
          |}
          |""".stripMargin,
        "res2: Boolean = true",
        stderr =
          "Success(DisplayData(ListMap(text/plain -> String(res2: Boolean = true)), ListMap(), None))" + System.lineSeparator()
      )
      kernel.execute(
        """throw new Exception("THE ERROR")""",
        "avoided THE ERROR",
        stderr =
          if (scalaVersion.startsWith("2.12."))
            "Error(java.lang.Exception,THE ERROR,List(java.lang.Exception: THE ERROR,   ammonite.$sess.cmd3$Helper.<init>(cmd3.sc:1),   ammonite.$sess.cmd3$.<init>(cmd3.sc:6),   ammonite.$sess.cmd3$.<clinit>(cmd3.sc:-1)))" + System.lineSeparator()
          else if (scalaVersion.startsWith("2.13."))
            "Error(java.lang.Exception,THE ERROR,List(java.lang.Exception: THE ERROR,   ammonite.$sess.cmd3$Helper.<init>(cmd3.sc:1),   ammonite.$sess.cmd3$.<clinit>(cmd3.sc:6)))" + System.lineSeparator()
          else
            "Error(java.lang.Exception,THE ERROR,List(java.lang.Exception: THE ERROR,   ammonite.$sess.cmd3$Helper.<init>(cmd3.sc:1),   ammonite.$sess.cmd3$.<clinit>(cmd3.sc:-1)))" + System.lineSeparator()
      )
    }

    test("metadata") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.metadata()
    }

    test("evaluator hook") {
      import almond.testkit.Dsl._

      implicit val runner: Dsl.Runner = TestUtil.kernelRunner(
        threads,
        interpreterEc,
        cancellablesEc,
        processParams = _.copy(
          evaluatorHookOpt = Some(
            new almond.amm.HookEvaluator.Hook {
              def wrap[T](f: => T): T = {
                val current = evaluatorHookThreadLocal.get()
                try {
                  evaluatorHookThreadLocal.set("the value")
                  f
                }
                finally
                  evaluatorHookThreadLocal.set(current)
              }
            }
          )
        )
      )
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      runner.withSession() { implicit session =>
        assert(evaluatorHookThreadLocal.get().isEmpty)
        execute(
          "val value = almond.ScalaKernelTests.evaluatorHookThreadLocal.get()",
          """value: String = "the value""""
        )
        assert(evaluatorHookThreadLocal.get().isEmpty)
      }
    }

    test("silent imports") {
      val interpreter = new ScalaInterpreter(
        params = interpreterParams.copy(
          silentImports = true
        ),
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      kernel.execute("import scala.collection.mutable", "")
      kernel.execute(
        """import scala.util.Try, scala.util.Success
          |val s = mutable.Set(Try(2).get)
          |""".stripMargin,
        if (scalaVersion.startsWith("2.12.")) "s: mutable.Set[Int] = Set(2)"
        else "s: mutable.Set[Int] = HashSet(2)"
      )
    }

    test("execute hooks handling magics with toree magics") {
      val interpreter = new ScalaInterpreter(
        params = interpreterParams.copy(
          toreeMagics = true
        ),
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      // the %sql example of api-jupyter.md
      kernel.execute(
        """kernel.addExecuteHook { code =>
          |  import almond.api.JupyterApi
          |  import almond.interpreter.api.DisplayData
          |
          |  if (code.linesIterator.take(1).toList == List("%sql")) {
          |    val sql = code.linesWithSeparators.drop(1).mkString
          |    Left(JupyterApi.ExecuteHookResult.Success(DisplayData.text("SQL: " + sql.trim)))
          |  }
          |  else
          |    Right(code)
          |}
          |""".stripMargin,
        "res1: Boolean = true"
      )
      kernel.execute(
        """%sql
          |SELECT id, name FROM my_table
          |""".stripMargin,
        "SQL: SELECT id, name FROM my_table",
        stderr = "" // no warning about an unrecognized magic
      )

      // magics that no hook handles are errors
      kernel.execute(
        """%nopenope
          |1
          |""".stripMargin,
        stdout = "",
        stderr = "",
        errors = Seq(
          ("", "Line magic %nopenope not found", List("Line magic %nopenope not found"))
        )
      )
      kernel.execute(
        """%%nopenope
          |1
          |""".stripMargin,
        stdout = "",
        stderr = "",
        errors = Seq(
          ("", "Cell magic %%nopenope not found", List("Cell magic %%nopenope not found"))
        )
      )
      // the known ones still work
      kernel.execute(
        """%%html
          |<b>foo</b>
          |""".stripMargin,
        "",
        displaysHtml = Seq("<b>foo</b>" + ls)
      )
    }

    test("execution counts") {
      val interpreter = new ScalaInterpreter(
        params = interpreterParams.copy(
          toreeMagics = true
        ),
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      // like with ipykernel, every non-empty cell gets an execution count, whatever it does,
      // and the result names follow it
      kernel.execute("1", "res1: Int = 1")
      kernel.execute("val x: Int = \"a\"", expectError = true, ignoreStreams = true)
      kernel.execute("2", "res3: Int = 2")
      kernel.execute("%LsMagic", "", ignoreStreams = true)
      kernel.execute("", "")
      kernel.execute("3", "res5: Int = 3")
      // code loaded with repl.load doesn't take an execution count
      kernel.execute("""repl.load("val loaded = 6")""", "", ignoreStreams = true)
      kernel.execute("loaded + 1", "res7: Int = 7")
    }

    test("repl load output") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      runner.withSession() { implicit session =>
        // no "Compiling /…/(console)" message
        Dsl.execute(
          """repl.load("val loaded = 41")""",
          "",
          stdout = "",
          stderr = ""
        )
        Dsl.execute("loaded + 1", "res2: Int = 42")
      }
    }

    test("invalid compiler option") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.invalidCompilerOption(scalaVersion)
    }

    test("unclosed string litteral") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      almond.integration.Tests.unclosedStringLitteral()
    }

    test("completion while a cell is compiling") {

      val interpreter = new ScalaInterpreter(
        params = interpreterParams,
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      val firstMsgId  = UUID.randomUUID().toString
      val bigMsgId    = UUID.randomUUID().toString
      val lastMsgId   = UUID.randomUUID().toString
      val completeIds = (1 to 20).map(_ => UUID.randomUUID().toString)

      // takes a few seconds to compile
      val bigCell = (1 to 400)
        .map { i =>
          s"""val v$i = (1 to 10).toList.map(_ + $i).filter(_ % 2 == 0).map(_.toString).mkString(",")"""
        }
        .mkString(System.lineSeparator())

      def completeMessage(id: String) =
        Message(
          Header(
            msg_id = id,
            username = "test",
            session = sessionId.sessionId,
            msg_type = Complete.requestType.messageType,
            version = Some(Protocol.versionStr)
          ),
          Complete.Request("List(1).hea", 11)
        ).on(Channel.Requests)

      val input = Stream(
        executeMessage("val n = 2", firstMsgId),
        executeMessage(bigCell, bigMsgId)
      ) ++
        Stream.emits(completeIds).evalMap { id =>
          IO.sleep(scala.concurrent.duration.DurationInt(100).millis).as(completeMessage(id))
        } ++
        Stream(executeMessage("val m = n + 1", lastMsgId))

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, m) =>
          IO.pure(
            m.header.msg_type == "execute_reply" && m.parent_header.exists(_.msg_id == lastMsgId)
          )

      val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

      kernel.run(streams.source, streams.sink, Nil)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      val replies = streams.executeReplies
      assert(replies.get(1).contains("n: Int = 2"))
      assert(replies.get(2).exists(_.contains("v400: String = ")))
      assert(replies.get(3).contains("m: Int = 3"))
      assert(streams.executeErrors.isEmpty)

      val completeReplies = streams.completeReplies
      assert(completeReplies.length == completeIds.length)
      assert(completeReplies.forall(_.matches.contains("head")))
    }

    test("completion while a cell is running") {

      val interpreter = new ScalaInterpreter(
        params = interpreterParams,
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      val firstMsgId    = UUID.randomUUID().toString
      val sleepMsgId    = UUID.randomUUID().toString
      val completeMsgId = UUID.randomUUID().toString

      // Only send the completion request once the second cell is running
      val latch = new java.util.concurrent.CountDownLatch(1)
      ScalaKernelTests.latch = latch

      val input = Stream(
        executeMessage("val n = 2", firstMsgId),
        executeMessage(
          "almond.ScalaKernelTests.latch.countDown(); Thread.sleep(5000L)",
          sleepMsgId
        )
      ) ++
        Stream.exec(IO.blocking(latch.await())) ++
        Stream(
          Message(
            Header(
              msg_id = completeMsgId,
              username = "test",
              session = sessionId.sessionId,
              msg_type = Complete.requestType.messageType,
              version = Some(Protocol.versionStr)
            ),
            Complete.Request("n.toSt", 6)
          ).on(Channel.Requests)
        )

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, m) =>
          IO.pure(
            m.header.msg_type == "execute_reply" && m.parent_header.exists(_.msg_id == sleepMsgId)
          )

      val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

      kernel.run(streams.source, streams.sink, Nil)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      val fromKernel = streams.generatedMessages.toVector.collect {
        case Left((c, m)) => (c, m)
      }
      def isReply(tpe: String, parentId: String)(cm: (Channel, Message[RawJson])) =
        cm._1 == Channel.Requests && cm._2.header.msg_type == tpe &&
        cm._2.parent_header.exists(_.msg_id == parentId)
      val completeReplyIdx = fromKernel.indexWhere(isReply("complete_reply", completeMsgId))
      val executeReplyIdx  = fromKernel.indexWhere(isReply("execute_reply", sleepMsgId))
      assert(completeReplyIdx >= 0)
      assert(executeReplyIdx >= 0)
      assert(completeReplyIdx < executeReplyIdx)

      val completions = streams.completeReplies.flatMap(_.matches)
      assert(completions.contains("toString"))

      // The kernel must still be reported as busy until the cell is done running
      def statuses(messages: Seq[(Channel, Message[RawJson])]) =
        messages.collect {
          case (Channel.Publish, m) if m.header.msg_type == Status.messageType.messageType =>
            com.github.plokhotnyuk.jsoniter_scala.core
              .readFromArray(m.content.value)(Status.codec)
              .execution_state
        }
      val statusesBeforeExecuteReply = statuses(fromKernel.take(executeReplyIdx))
      assert(statusesBeforeExecuteReply.lastOption.contains("busy"))
      val statusesDuringCompletion =
        statuses(fromKernel.slice(completeReplyIdx, executeReplyIdx))
      assert(!statusesDuringCompletion.contains("idle"))
    }

    test("kernel info on control channel while a cell is running") {

      val interpreter = new ScalaInterpreter(
        params = interpreterParams,
        logCtx = logCtx
      )

      val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()

      val sleepMsgId      = UUID.randomUUID().toString
      val kernelInfoMsgId = UUID.randomUUID().toString

      // Only send the kernel info request once the cell is running
      val latch = new java.util.concurrent.CountDownLatch(1)
      ScalaKernelTests.latch = latch

      val input = Stream(
        executeMessage(
          "almond.ScalaKernelTests.latch.countDown(); Thread.sleep(3000L)",
          sleepMsgId
        )
      ) ++
        Stream.exec(IO.blocking(latch.await())) ++
        Stream(
          Message(
            Header(
              msg_id = kernelInfoMsgId,
              username = "test",
              session = sessionId.sessionId,
              msg_type = KernelInfo.requestType.messageType,
              version = Some(Protocol.versionStr)
            ),
            ()
          ).on(Channel.Control)(Codecs.unitCodec)
        )

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, m) =>
          IO.pure(
            m.header.msg_type == "execute_reply" && m.parent_header.exists(_.msg_id == sleepMsgId)
          )

      val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

      kernel.run(streams.source, streams.sink, Nil)
        .unsafeRunTimedOrThrow(threads.ioRuntime)

      val fromKernel = streams.generatedMessages.toVector.collect {
        case Left((c, m)) => (c, m)
      }
      val kernelInfoReplyIdx = fromKernel.indexWhere {
        case (c, m) =>
          c == Channel.Control && m.header.msg_type == "kernel_info_reply" &&
          m.parent_header.exists(_.msg_id == kernelInfoMsgId)
      }
      val executeReplyIdx = fromKernel.indexWhere {
        case (c, m) =>
          c == Channel.Requests && m.header.msg_type == "execute_reply" &&
          m.parent_header.exists(_.msg_id == sleepMsgId)
      }
      assert(kernelInfoReplyIdx >= 0)
      assert(executeReplyIdx >= 0)
      assert(kernelInfoReplyIdx < executeReplyIdx)

      // The kernel must still be reported as busy until the cell is done running
      def statuses(messages: Seq[(Channel, Message[RawJson])]) =
        messages.collect {
          case (Channel.Publish, m) if m.header.msg_type == Status.messageType.messageType =>
            m -> com.github.plokhotnyuk.jsoniter_scala.core
              .readFromArray(m.content.value)(Status.codec)
              .execution_state
        }
      val statusesBeforeExecuteReply = statuses(fromKernel.take(executeReplyIdx))
      assert(statusesBeforeExecuteReply.lastOption.map(_._2).contains("busy"))
      val kernelInfoStatuses = statusesBeforeExecuteReply.filter {
        case (m, _) =>
          m.parent_header.exists(_.msg_id == kernelInfoMsgId)
      }
      assert(kernelInfoStatuses.isEmpty)
    }

    test("interrupt while a cell is running") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      val interruptMsgId                    = UUID.randomUUID().toString
      requestWhileCellRunning(
        Message(
          Header(
            msg_id = interruptMsgId,
            username = "test",
            session = sessionId.sessionId,
            msg_type = Interrupt.requestType.messageType,
            version = Some(Protocol.versionStr)
          ),
          Interrupt.Request
        ).on(Channel.Control),
        interruptMsgId,
        Channel.Control,
        Interrupt.replyType.messageType
      )
    }

    test("comm info request while a cell is running") {
      implicit val sessionId: Dsl.SessionId = Dsl.SessionId()
      val commInfoMsgId                     = UUID.randomUUID().toString
      requestWhileCellRunning(
        Message(
          Header(
            msg_id = commInfoMsgId,
            username = "test",
            session = sessionId.sessionId,
            msg_type = CommInfo.requestType.messageType,
            version = Some(Protocol.versionStr)
          ),
          CommInfo.Request()
        ).on(Channel.Requests),
        commInfoMsgId,
        Channel.Requests,
        CommInfo.replyType.messageType
      )
    }
  }

  /** Sends `request` while a cell is running, and checks that the kernel answers it without
    * publishing busy / idle statuses for it, which would wrongly report the kernel as idle while
    * the cell is still running.
    */
  private def requestWhileCellRunning(
    request: (Channel, almond.channels.Message),
    requestMsgId: String,
    replyChannel: Channel,
    replyType: String
  )(implicit sessionId: Dsl.SessionId): Unit = {

    val interpreter = new ScalaInterpreter(
      params = interpreterParams,
      logCtx = logCtx
    )

    val kernel = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
      .unsafeRunTimedOrThrow(threads.ioRuntime)

    val sleepMsgId = UUID.randomUUID().toString

    // Only send the request once the cell is running
    val latch0 = new java.util.concurrent.CountDownLatch(1)
    latch = latch0

    val input = Stream(
      executeMessage(
        "almond.ScalaKernelTests.latch.countDown(); Thread.sleep(3000L)",
        sleepMsgId
      )
    ) ++
      Stream.exec(IO.blocking(latch0.await())) ++
      Stream(request)

    def isExecuteReply(c: Channel, m: Message[RawJson]) =
      c == Channel.Requests && m.header.msg_type == "execute_reply" &&
      m.parent_header.exists(_.msg_id == sleepMsgId)
    def isReply(c: Channel, m: Message[RawJson]) =
      c == replyChannel && m.header.msg_type == replyType &&
      m.parent_header.exists(_.msg_id == requestMsgId)

    // Some requests (interrupt) can make the cell end before they're answered, so we wait for both
    // replies
    val remainingReplies = new java.util.concurrent.atomic.AtomicInteger(2)
    val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
      (c, m) =>
        IO {
          (isExecuteReply(c, m) || isReply(c, m)) && remainingReplies.decrementAndGet() == 0
        }

    val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

    kernel.run(streams.source, streams.sink, Nil)
      .unsafeRunTimedOrThrow(threads.ioRuntime)

    val fromKernel = streams.generatedMessages.toVector.collect {
      case Left((c, m)) => (c, m)
    }
    assert(fromKernel.exists { case (c, m) => isReply(c, m) })
    assert(fromKernel.exists { case (c, m) => isExecuteReply(c, m) })

    val requestStatuses = fromKernel.collect {
      case (Channel.Publish, m)
          if m.header.msg_type == Status.messageType.messageType &&
          m.parent_header.exists(_.msg_id == requestMsgId) =>
        com.github.plokhotnyuk.jsoniter_scala.core
          .readFromArray(m.content.value)(Status.codec)
          .execution_state
    }
    assert(requestStatuses.isEmpty)
  }

  val evaluatorHookThreadLocal = ThreadLocal.withInitial(() => "")

  @volatile var latch: java.util.concurrent.CountDownLatch = null

}
