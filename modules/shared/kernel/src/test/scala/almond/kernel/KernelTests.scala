package almond.kernel

import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

import almond.channels.Channel
import almond.interpreter.lsp.LanguageServer
import almond.interpreter.messagehandlers.MessageHandler
import almond.interpreter.{KernelSession, Message, TestInterpreter}
import almond.interpreter.TestInterpreter.StringBOps
import almond.logger.LoggerContext
import almond.protocol.{
  Comm,
  Complete,
  Execute,
  Header,
  History,
  Input,
  Inspect,
  Interrupt,
  KernelInfo,
  MessageType,
  RawJson,
  Shutdown,
  Status
}
import almond.protocol.Codecs.unitCodec
import almond.testkit.ClientStreams
import almond.util.ThreadUtil.{
  attemptShutdownExecutionContext,
  singleThreadedExecutionContextExecutorService
}
import cats.effect.{Deferred, IO}
import com.github.plokhotnyuk.jsoniter_scala.core.JsonValueCodec
import fs2.Stream
import utest._

import scala.concurrent.duration.DurationInt

object KernelTests extends TestSuite {

  val logCtx = LoggerContext.nop // debug: LoggerContext.stderr(almond.logger.Level.Debug)

  val interpreterEc  = singleThreadedExecutionContextExecutorService("test-interpreter")
  val cancellablesEc = singleThreadedExecutionContextExecutorService("test-cancellables")

  val threads = KernelThreads.create("test")

  override def utestAfterAll() = {
    threads.attemptShutdown()
    if (!attemptShutdownExecutionContext(interpreterEc))
      println(s"Don't know how to shutdown $interpreterEc")
  }

  /** Statuses published by the kernel while processing the request with id `parentMsgId` */
  def statuses(streams: ClientStreams, parentMsgId: String): Seq[String] =
    streams.generatedMessages.toVector.collect {
      case Left((Channel.Publish, m))
          if m.header.msg_type == Status.messageType.messageType &&
          m.parent_header.exists(_.msg_id == parentMsgId) =>
        com.github.plokhotnyuk.jsoniter_scala.core
          .readFromArray(m.content.value)(Status.codec)
          .execution_state
    }

  val tests = Tests {

    test("stdin") {

      // These describe how the pseudo-client reacts to incoming messages - it answers input_request, and
      // ignores stuff on the publish channel

      val inputHandler = MessageHandler(Channel.Input, Input.requestType) { msg =>

        val resp = Input.Reply("> " + msg.content.prompt)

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

      // we stop the pseudo-client at the first execute_reply

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, m) =>
          IO.pure(m.header.msg_type == "execute_reply")

      // initial request from client, that triggers the rest

      val input =
        Message(
          Header.random("test", Execute.requestType),
          Execute.Request("input:foo")
        ).streamOn(Channel.Requests)

      val streams =
        ClientStreams.create(
          input,
          stopWhen,
          inputHandler.orElse(ignoreExpectedReplies),
          threads.ioRuntime
        )

      val t = Kernel.create(new TestInterpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .flatMap(_.run(streams.source, streams.sink, Nil))

      // as the first test of this suite, this one also waits for the kernel classes to load and
      // warm up, which can take seconds on a loaded machine
      val res = t.unsafeRunTimed(10.seconds)(threads.ioRuntime)
      assert(res.nonEmpty)

      val inputReply   = streams.singleRequest(Channel.Input, Input.replyType)
      val inputRequest = streams.singleReply(Channel.Input, Input.requestType)

      assert(inputRequest.content.prompt == "foo")
      assert(!inputRequest.content.password)
      assert(inputReply.content.value == "> foo")
    }

    test("client comm") {

      val sessionId  = UUID.randomUUID().toString
      val exitHeader = Header.random("test", Execute.requestType, sessionId)

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, m) =>
          IO.pure(
            m.header.msg_type == "execute_reply" &&
            m.parent_header.exists(_.msg_id == exitHeader.msg_id)
          )

      val input = Stream(
        Message(
          Header.random("test", Execute.requestType, sessionId),
          Execute.Request("comm-open:foo")
        ).on(Channel.Requests),
        Message(
          Header.random("test", Execute.requestType, sessionId),
          Execute.Request("comm-message:foo")
        ).on(Channel.Requests),
        Message(
          Header.random("test", Execute.requestType, sessionId),
          Execute.Request("comm-close:foo")
        ).on(Channel.Requests),
        Message(
          exitHeader,
          Execute.Request("echo:exit")
        ).on(Channel.Requests)
      )

      val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

      val kernelSession = KernelSession.create()

      val t = Kernel
        .create(
          new TestInterpreter,
          interpreterEc,
          threads,
          cancellablesEc,
          logCtx,
          _ => MessageHandler.empty,
          Set.empty,
          kernelSession
        )
        .flatMap(_.run(streams.source, streams.sink, Nil))

      val res = t.unsafeRunTimed(10.seconds)(threads.ioRuntime)
      assert(res.nonEmpty)

      // All kernel messages (startup statuses, replies, outputs, background comm messages)
      // should carry the kernel session, not the client one
      val kernelMessages = streams.generatedMessages.toList.collect {
        case Left((_, m)) => m
      }
      val kernelSessions = kernelMessages.map(_.header.session).distinct
      assert(kernelSessions == List(kernelSession.id))
      val kernelUsernames = kernelMessages.map(_.header.username).distinct
      assert(kernelUsernames == List(kernelSession.username))

      val replies = kernelMessages.filter(_.header.msg_type == Execute.replyType.messageType)
      assert(replies.nonEmpty)
      assert(replies.forall(_.parent_header.exists(_.session == sessionId)))

      // comm messages sent while cells run have their execute request as parent
      val commMessages = kernelMessages.filter(_.header.msg_type.startsWith("comm_"))
      assert(commMessages.nonEmpty)
      assert(
        commMessages.forall(_.parent_header.exists(_.msg_type == Execute.requestType.messageType))
      )

      val msgTypes = streams.generatedMessageTypes()

      // comm messages are sent along with the other messages of the cells
      val expectedMsgTypes = Seq(
        "execute_input",
        "comm_open",
        "execute_reply",
        "execute_input",
        "comm_msg",
        "execute_reply",
        "execute_input",
        "comm_close",
        "execute_reply",
        "execute_input",
        "execute_result",
        "execute_reply"
      )

      assert(msgTypes == expectedMsgTypes)
    }

    // Runs a kernel with a handler for a shell message, that blocks until the client stops
    // (`stopWhen` returns true), and checks that it stops in time
    def withBlockedShell(
      input: Stream[IO, (Channel, almond.channels.Message)],
      stopWhen: (Channel, Message[RawJson]) => Boolean,
      handler: MessageHandler = MessageHandler.discard { case _ => }
    ): ClientStreams = {

      val release = Deferred[IO, Unit].unsafeRunSync()(threads.ioRuntime)

      val blockingHandler =
        MessageHandler(Channel.Requests, MessageType[Unit]("test_blocking_request")) { _ =>
          Stream.exec(release.get)
        }

      val blockingRequest = Message(
        Header.random("test", MessageType[Unit]("test_blocking_request")),
        ()
      ).streamOn(Channel.Requests)

      val stopWhen0: (Channel, Message[RawJson]) => IO[Boolean] =
        (channel, m) =>
          if (stopWhen(channel, m)) release.complete(()).as(true)
          else IO.pure(false)

      val streams = ClientStreams.create(
        blockingRequest ++ input,
        stopWhen0,
        handler,
        ioRuntime = threads.ioRuntime
      )

      val t = Kernel
        .create(
          new TestInterpreter,
          interpreterEc,
          threads,
          cancellablesEc,
          logCtx,
          _ => blockingHandler,
          Set.empty,
          KernelSession.create()
        )
        .flatMap(_.run(streams.source, streams.sink, Nil))

      val res = t.unsafeRunTimed(10.seconds)(threads.ioRuntime)
      assert(res.nonEmpty)

      streams
    }

    test("control messages processed while a shell message is") {
      val input = Message(Header.random("test", Interrupt.requestType), Interrupt.Request)
        .streamOn(Channel.Control)
      val streams = withBlockedShell(
        input,
        (channel, m) =>
          channel == Channel.Control && m.header.msg_type == Interrupt.replyType.messageType
      )
      val reply = streams.singleReply(Channel.Control, Interrupt.replyType)
      assert(reply.content.status == "ok")
    }

    test("stdin messages processed while a shell message is") {

      val inputHandler = MessageHandler(Channel.Input, Input.requestType) { msg =>
        msg
          .clearParentHeader
          .clearMetadata
          .update(Input.replyType, Input.Reply("> " + msg.content.prompt))
          .streamOn(Channel.Input)
      }

      val ignoreExpectedReplies = MessageHandler.discard {
        case (Channel.Publish, _)                                                        =>
        case (Channel.Requests, m) if m.header.msg_type == Execute.replyType.messageType =>
      }

      val input = Message(
        Header.random("test", Execute.requestType),
        Execute.Request("input:foo")
      ).streamOn(Channel.Requests)

      val streams = withBlockedShell(
        input,
        (_, m) => m.header.msg_type == Execute.replyType.messageType,
        inputHandler.orElse(ignoreExpectedReplies)
      )

      val inputReply = streams.singleRequest(Channel.Input, Input.replyType)
      assert(inputReply.content.value == "> foo")
      assert(streams.generatedMessageTypes().contains(Execute.resultType.messageType))
    }

    test("comm_open for unknown target gets comm_close on IOPub") {

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (channel, m) =>
          IO.pure(
            channel == Channel.Publish &&
            m.header.msg_type == Status.messageType.messageType &&
            m.parent_header.exists(_.msg_type == Comm.openType.messageType) &&
            m.decodeAs[Status].toOption.exists(_.content == Status.idle)
          )

      val sessionId = UUID.randomUUID().toString
      val commId    = UUID.randomUUID().toString
      val input = Stream(
        Message(
          Header.random("test", Comm.openType, sessionId),
          Comm.Open(commId, "unknown-target", RawJson.emptyObj)
        ).on(Channel.Requests)
      )

      val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

      val t = Kernel.create(new TestInterpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .flatMap(_.run(streams.source, streams.sink, Nil))

      val res = t.unsafeRunTimed(10.seconds)(threads.ioRuntime)
      assert(res.nonEmpty)

      assert(streams.generatedMessageTypes(channels = Set(Channel.Requests)).isEmpty)

      val close = streams.singleReply(Channel.Publish, Comm.closeType)
      assert(close.content.comm_id == commId)
      assert(close.parent_header.exists(_.msg_type == Comm.openType.messageType))
    }

    test("LSP messages over comms") {

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (channel, m) =>
          IO.pure(
            channel == Channel.Publish &&
            m.header.msg_type == Comm.messageType.messageType
          )

      val sessionId  = UUID.randomUUID().toString
      val commId     = UUID.randomUUID().toString
      val lspMessage = """{"jsonrpc":"2.0","id":1,"method":"initialize"}"""
      val input = Stream(
        Message(
          Header.random("test", Comm.openType, sessionId),
          Comm.Open(commId, LanguageServer.commTarget, RawJson.emptyObj)
        ).on(Channel.Requests),
        Message(
          Header.random("test", Comm.messageType, sessionId),
          Comm.Message(commId, RawJson(s"""{"message":$lspMessage}""".bytes))
        ).on(Channel.Requests)
      )

      val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

      val t = Kernel.create(new TestInterpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .flatMap(_.run(streams.source, streams.sink, Nil))

      val res = t.unsafeRunTimed(10.seconds)(threads.ioRuntime)
      assert(res.nonEmpty)

      val reply = streams.singleReply(Channel.Publish, Comm.messageType)
      assert(reply.content.comm_id == commId)
      assert(reply.content.data.toString == s"""{"message":$lspMessage}""")
    }

    test("stop on error") {

      def replyStatuses(stopOnError: Option[Boolean]): Seq[String] = {

        val replyCount = new AtomicInteger
        val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
          (_, m) =>
            IO {
              m.header.msg_type == "execute_reply" && replyCount.incrementAndGet() == 3
            }

        val sessionId = UUID.randomUUID().toString
        val input = Stream("error-after:200", "echo:foo", "echo:bar").map { code =>
          Message(
            Header.random("test", Execute.requestType, sessionId),
            Execute.Request(code, stop_on_error = stopOnError)
          ).on(Channel.Requests)
        }

        val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

        val t = Kernel.create(new TestInterpreter, interpreterEc, threads, cancellablesEc, logCtx)
          .flatMap(_.run(streams.source, streams.sink, Nil))

        val res = t.unsafeRunTimed(10.seconds)(threads.ioRuntime)
        assert(res.nonEmpty)

        streams.generatedMessages.toList.collect {
          case Left((Channel.Requests, m)) if m.header.msg_type == Execute.replyType.messageType =>
            m.decodeAs[Execute.Reply] match {
              case Left(err) => throw new Exception(s"Error decoding execute_reply: $err")
              case Right(m0) =>
                m0.content match {
                  case _: Execute.Reply.Success => "ok"
                  case _: Execute.Reply.Error   => "error"
                  case _: Execute.Reply.Abort   => "abort"
                }
            }
        }
      }

      test("default") {
        // stop_on_error defaults to true when absent, per the Jupyter messaging spec
        val statuses = replyStatuses(None)
        assert(statuses == Seq("error", "abort", "abort"))
      }

      test("enabled") {
        val statuses = replyStatuses(Some(true))
        assert(statuses == Seq("error", "abort", "abort"))
      }

      test("disabled") {
        val statuses = replyStatuses(Some(false))
        assert(statuses == Seq("error", "ok", "ok"))
      }

      test("aborted replies") {
        val sessionId = UUID.randomUUID().toString
        def request(code: String) =
          Message(
            Header.random("test", Execute.requestType, sessionId),
            Execute.Request(code, stop_on_error = Some(true))
          )

        val requests = Seq(
          request("echo:a"),
          // sleeping, so that the requests that follow are queued when this one fails
          request("error-after:500"),
          request("echo:b"),
          request("echo:c")
        )

        // we stop the pseudo-client at the execute_reply of the last request

        val lastMsgId = requests.last.header.msg_id
        val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
          (_, m) =>
            IO.pure(
              m.header.msg_type == "execute_reply" && m.parent_header.exists(_.msg_id == lastMsgId)
            )

        val input = Stream(requests.map(_.on(Channel.Requests)): _*)

        val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

        val t = Kernel.create(new TestInterpreter, interpreterEc, threads, cancellablesEc, logCtx)
          .flatMap(_.run(streams.source, streams.sink, Nil))

        val res = t.unsafeRunTimed(10.seconds)(threads.ioRuntime)
        assert(res.nonEmpty)

        val msgTypes = streams.generatedMessageTypes()

        // no execute_input for the aborted cells
        val expectedMsgTypes = Seq(
          "execute_input",
          "execute_result",
          "execute_reply",
          "execute_input",
          "error",
          "execute_reply",
          "execute_reply",
          "execute_reply"
        )

        assert(msgTypes == expectedMsgTypes)

        // the error has no name nor stack trace, but its error output still gets a traceback,
        // so that front-ends don't render it as ": error"
        val error = streams.singleReply(Channel.Publish, Execute.errorType)
        assert(error.content.ename == "")
        assert(error.content.evalue == "error")
        assert(error.content.traceback == List("error"))

        val replies = streams.generatedMessages.toList.collect {
          case Left((Channel.Requests, m)) if m.header.msg_type == "execute_reply" =>
            new String(m.content.value, StandardCharsets.UTF_8)
        }

        // no execution_count in aborted replies, like ipykernel
        val expectedAbortReply = """{"status":"aborted"}"""
        assert(replies.drop(2) == Seq(expectedAbortReply, expectedAbortReply))
      }
    }

    test("exception while executing") {
      // An exception thrown by the interpreter must be reported as an error, and not end the kernel

      val sessionId = UUID.randomUUID().toString
      val requests = Seq("throw:boom", "echo:foo").map { code =>
        Message(
          Header.random("test", Execute.requestType, sessionId),
          Execute.Request(code, stop_on_error = Some(false))
        )
      }

      val lastMsgId = requests.last.header.msg_id
      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, m) =>
          IO.pure(
            m.header.msg_type == "execute_reply" && m.parent_header.exists(_.msg_id == lastMsgId)
          )

      val input   = Stream(requests.map(_.on(Channel.Requests)): _*)
      val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

      val t = Kernel.create(new TestInterpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .flatMap(_.run(streams.source, streams.sink, Nil))

      val res = t.unsafeRunTimed(10.seconds)(threads.ioRuntime)
      assert(res.nonEmpty)

      val msgTypes = streams.generatedMessageTypes()
      val expectedMsgTypes = Seq(
        "execute_input",
        "error",
        "execute_reply",
        "execute_input",
        "execute_result",
        "execute_reply"
      )
      assert(msgTypes == expectedMsgTypes)

      val errorReply = streams.generatedMessages.toList.collectFirst {
        case Left((Channel.Requests, m)) if m.header.msg_type == "execute_reply" =>
          m.decodeAs[Execute.Reply] match {
            case Left(err) => throw new Exception(s"Error decoding execute_reply: $err")
            case Right(m0) => m0.content
          }
      }
      errorReply match {
        case Some(e: Execute.Reply.Error) =>
          assert(e.ename == "java.lang.Exception")
          assert(e.evalue == "boom")
        case other =>
          throw new Exception(s"Unexpected reply: $other")
      }
    }

    test("silent execute request") {

      val sessionId  = UUID.randomUUID().toString
      val exitHeader = Header.random("test", Execute.requestType, sessionId)

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, m) =>
          IO.pure(
            m.header.msg_type == "execute_reply" &&
            m.parent_header.exists(_.msg_id == exitHeader.msg_id)
          )

      val input = Stream(
        Message(
          Header.random("test", Execute.requestType, sessionId),
          Execute.Request("echo:foo", silent = Some(true), store_history = Some(true))
        ).on(Channel.Requests),
        Message(
          exitHeader,
          Execute.Request("echo:exit")
        ).on(Channel.Requests)
      )

      val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

      val t = Kernel.create(new TestInterpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .flatMap(_.run(streams.source, streams.sink, Nil))

      val res = t.unsafeRunTimed(10.seconds)(threads.ioRuntime)
      assert(res.nonEmpty)

      val msgTypes = streams.generatedMessageTypes()

      // no execute_input nor execute_result for the silent request
      val expectedMsgTypes = Seq(
        "execute_reply",
        "execute_input",
        "execute_result",
        "execute_reply"
      )

      assert(msgTypes == expectedMsgTypes)

      // the silent request didn't increment the execution count
      val executeInput  = streams.singleReply(Channel.Publish, Execute.inputType)
      val executeResult = streams.singleReply(Channel.Publish, Execute.resultType)
      assert(executeInput.content.code == "echo:exit")
      assert(executeInput.content.execution_count == 1)
      assert(executeResult.content.execution_count == 1)
    }

    test("execution count without store_history") {

      val sessionId  = UUID.randomUUID().toString
      val exitHeader = Header.random("test", Execute.requestType, sessionId)

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, m) =>
          IO.pure(
            m.header.msg_type == "execute_reply" &&
            m.parent_header.exists(_.msg_id == exitHeader.msg_id)
          )

      val input = Stream(
        Message(
          Header.random("test", Execute.requestType, sessionId),
          Execute.Request("echo:a")
        ).on(Channel.Requests),
        Message(
          Header.random("test", Execute.requestType, sessionId),
          Execute.Request("echo:b", store_history = Some(false))
        ).on(Channel.Requests),
        Message(
          exitHeader,
          Execute.Request("echo:exit")
        ).on(Channel.Requests)
      )

      val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

      val t = Kernel.create(new TestInterpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .flatMap(_.run(streams.source, streams.sink, Nil))

      val res = t.unsafeRunTimed(10.seconds)(threads.ioRuntime)
      assert(res.nonEmpty)

      val inputCounts = streams.generatedMessages.toList.collect {
        case Left((Channel.Publish, m)) if m.header.msg_type == Execute.inputType.messageType =>
          val m0 = m.decodeAs[Execute.Input].fold(throw _, identity)
          m0.content.code -> m0.content.execution_count
      }
      val replyCounts = streams.generatedMessages.toList.collect {
        case Left((Channel.Requests, m)) if m.header.msg_type == Execute.replyType.messageType =>
          m.decodeAs[Execute.Reply].fold(throw _, identity).content match {
            case s: Execute.Reply.Success => s.execution_count
            case other                    => throw new Exception(s"Unexpected reply: $other")
          }
      }

      val expectedInputCounts = List("echo:a" -> 1, "echo:b" -> 1, "echo:exit" -> 2)
      val expectedReplyCounts = List(1, 1, 2)

      assert(inputCounts == expectedInputCounts)
      assert(replyCounts == expectedReplyCounts)
    }

    test("execute_result metadata") {

      val sessionId  = UUID.randomUUID().toString
      val exitHeader = Header.random("test", Execute.requestType, sessionId)

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, m) =>
          IO.pure(
            m.header.msg_type == "execute_reply" &&
            m.parent_header.exists(_.msg_id == exitHeader.msg_id)
          )

      val input = Stream(
        Message(
          exitHeader,
          Execute.Request("echo-with-metadata:foo")
        ).on(Channel.Requests)
      )

      val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

      val t = Kernel.create(new TestInterpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .flatMap(_.run(streams.source, streams.sink, Nil))

      val res = t.unsafeRunTimed(10.seconds)(threads.ioRuntime)
      assert(res.nonEmpty)

      val executeResult = streams.singleReply(Channel.Publish, Execute.resultType)
      val metadata = executeResult.content.metadata.map {
        case (k, v) => k -> new String(v.value, StandardCharsets.UTF_8)
      }
      val expectedMetadata = Map("text/plain" -> """{"a": 2}""")
      assert(metadata == expectedMetadata)
    }

    test("history request") {

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, m) => IO.pure(m.header.msg_type == "history_reply")

      val sessionId = UUID.randomUUID().toString
      val input = Stream(
        Message(
          Header.random("test", History.requestType, sessionId),
          History.Request(output = false, raw = false, History.AccessType.Range)
        ).on(Channel.Requests)
      )

      val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

      val interpreter = new TestInterpreter
      val t = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .flatMap(_.run(streams.source, streams.sink, Nil))

      val res = t.unsafeRunTimed(10.seconds)(threads.ioRuntime)
      assert(res.nonEmpty)

      val msgTypes = streams.generatedMessageTypes()

      val expectedMsgTypes = Seq(History.replyType.messageType)

      assert(msgTypes == expectedMsgTypes)
      val reply = streams.singleReply(Channel.Requests, History.replyType)
      assert(reply.content == History.Reply.Simple(Nil))
    }

    test("history request returns executed cells") {

      val sessionId = UUID.randomUUID().toString
      val lastExec = Message(
        Header.random("test", Execute.requestType, sessionId),
        Execute.Request("echo:second")
      )

      val input = Stream(
        Message(
          Header.random("test", Execute.requestType, sessionId),
          Execute.Request("echo:first")
        ).on(Channel.Requests),
        Message(
          Header.random("test", Execute.requestType, sessionId),
          Execute.Request("echo:silent", silent = Some(true))
        ).on(Channel.Requests),
        Message(
          Header.random("test", Execute.requestType, sessionId),
          Execute.Request("echo:no-history", store_history = Some(false))
        ).on(Channel.Requests),
        lastExec.on(Channel.Requests)
      )

      val sendHistoryAfterLastExec = MessageHandler.apply(Channel.Requests, Execute.replyType) { m =>
        if (m.parent_header.exists(_.msg_id == lastExec.header.msg_id))
          Stream(
            Message(
              Header.random("test", History.requestType, sessionId),
              History.Request(
                output = false,
                raw = true,
                hist_access_type = History.AccessType.Tail,
                n = Some(500)
              )
            ).on(Channel.Requests),
            Message(
              Header.random("test", History.requestType, sessionId),
              History.Request(
                output = true,
                raw = true,
                hist_access_type = History.AccessType.Tail,
                n = Some(500)
              )
            ).on(Channel.Requests)
          )
        else
          Stream.empty
      }

      var historyReplyCount = 0
      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, m) =>
          IO {
            if (m.header.msg_type == History.replyType.messageType)
              historyReplyCount += 1
            historyReplyCount == 2
          }

      val streams = ClientStreams.create(
        input,
        stopWhen,
        sendHistoryAfterLastExec.orElse(MessageHandler.discard { case _ => }),
        ioRuntime = threads.ioRuntime
      )

      val interpreter = new TestInterpreter
      val t = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .flatMap(_.run(streams.source, streams.sink, Nil))

      val res = t.unsafeRunTimed(10.seconds)(threads.ioRuntime)
      assert(res.nonEmpty)

      assert(
        streams.historyReplies == Seq(
          History.Reply.Simple(
            List(
              (1, 1, "echo:first"),
              (1, 2, "echo:second")
            )
          ),
          History.Reply.WithOutput(
            List(
              (1, 1, ("echo:first", "first")),
              (1, 2, ("echo:second", "second"))
            )
          )
        )
      )
    }

    test("kernel info request on control channel") {

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (channel, m) =>
          IO.pure(channel == Channel.Control && m.header.msg_type == "kernel_info_reply")

      val request = Message(
        Header.random("test", KernelInfo.requestType),
        ()
      )
      val input = request.streamOn(Channel.Control)

      val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

      val t = Kernel.create(new TestInterpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .flatMap(_.run(streams.source, streams.sink, Nil))

      val res = t.unsafeRunTimed(10.seconds)(threads.ioRuntime)
      assert(res.nonEmpty)

      val reply = streams.singleReply(Channel.Control, KernelInfo.replyType)
      assert(reply.content.implementation == "test")

      val statuses0 = statuses(streams, request.header.msg_id)
      assert(statuses0 == Seq("busy", "idle"))
    }

    def shutdownRequestTest(channel: Channel): Unit = {

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, _) =>
          IO.pure(false)

      val sessionId = UUID.randomUUID().toString
      val request = Message(
        Header.random("test", Shutdown.requestType, sessionId),
        Shutdown.Request(restart = false)
      )
      val input = request.streamOn(channel)

      val streams = ClientStreams.create(input, stopWhen, ioRuntime = threads.ioRuntime)

      val interpreter = new TestInterpreter
      val t = Kernel.create(interpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .flatMap(_.run(streams.source, streams.sink, Nil))

      val res = t.unsafeRunTimed(10.seconds)(threads.ioRuntime)
      assert(res.nonEmpty)

      assert(interpreter.shutdownCalled())

      val msgTypes = streams.generatedMessageTypes(Set(Channel.Publish, channel))

      val expectedMsgTypes = Seq(Shutdown.replyType.messageType)

      assert(msgTypes == expectedMsgTypes)

      val reply = streams.singleReply(channel, Shutdown.replyType)
      assert(!reply.content.restart)

      val statuses0 = statuses(streams, request.header.msg_id)
      assert(statuses0 == Seq("busy", "idle"))
    }

    test("shutdown request") {
      shutdownRequestTest(Channel.Requests)
    }

    test("shutdown request on control channel") {
      shutdownRequestTest(Channel.Control)
    }

    test("completion metadata") {

      val ignoreExpectedReplies = MessageHandler.discard {
        case (Channel.Publish, _)                                           =>
        case (Channel.Requests, m) if m.header.msg_type == "execute_reply"  =>
        case (Channel.Requests, m) if m.header.msg_type == "complete_reply" =>
      }

      // we stop the pseudo-client at the first execute_reply

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, m) =>
          IO.pure(m.header.msg_type == "execute_reply")

      val rawMetadata = """{ "a": 2, "b": [true, false, "s"] }"""

      val sessionId = UUID.randomUUID().toString
      val input = Stream(
        Message(
          Header.random("test", Complete.requestType, sessionId),
          Complete.Request(s"meta:$rawMetadata", 5)
        ).on(Channel.Requests),
        Message(
          Header.random("test", Execute.requestType, sessionId),
          Execute.Request("echo:foo")
        ).on(Channel.Requests)
      )

      val streams =
        ClientStreams.create(input, stopWhen, ignoreExpectedReplies, ioRuntime = threads.ioRuntime)

      val t = Kernel.create(new TestInterpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .flatMap(_.run(streams.source, streams.sink, Nil))

      val res = t.unsafeRunTimed(2.seconds)(threads.ioRuntime)
      assert(res.nonEmpty)

      val msgTypes = streams.generatedMessageTypes(Set(Channel.Requests)).toSet

      // Using a set, as these may be processed concurrently
      val expectedMsgTypes = Set(
        Complete.replyType.messageType,
        Execute.replyType.messageType
      )

      assert(msgTypes == expectedMsgTypes)

      val completeReply    = streams.singleReply(Channel.Requests, Complete.replyType)
      val metadata         = completeReply.content.metadata
      val expectedMetadata = RawJson(rawMetadata.bytes)

      assert(metadata == expectedMetadata)
    }

    // Jupyter protocol >= 5.2: cursor positions are code point offsets, not UTF-16 indices

    def singleRequestReply[Req, Rep](
      reqType: MessageType[Req],
      req: Req,
      repType: MessageType[Rep]
    )(implicit
      reqCodec: JsonValueCodec[Req],
      repCodec: JsonValueCodec[Rep]
    ): Message[Rep] = {

      val ignoreExpectedReplies = MessageHandler.discard {
        case (Channel.Publish, _)                                              =>
        case (Channel.Requests, m) if m.header.msg_type == repType.messageType =>
      }

      val stopWhen: (Channel, Message[RawJson]) => IO[Boolean] =
        (_, m) =>
          IO.pure(m.header.msg_type == repType.messageType)

      val input = Stream(
        Message(Header.random("test", reqType), req).on(Channel.Requests)
      )

      val streams =
        ClientStreams.create(input, stopWhen, ignoreExpectedReplies, ioRuntime = threads.ioRuntime)

      val t = Kernel.create(new TestInterpreter, interpreterEc, threads, cancellablesEc, logCtx)
        .flatMap(_.run(streams.source, streams.sink, Nil))

      val res = t.unsafeRunTimed(2.seconds)(threads.ioRuntime)
      assert(res.nonEmpty)

      streams.singleReply(Channel.Requests, repType)
    }

    test("completion cursor positions as code points") {

      // code points: "word:" is 0-4, 😀 5, ' ' 6, a 7, b 8, 😀 9, c 10
      val code = "word:\ud83d\ude00 ab\ud83d\ude00c"

      val reply = singleRequestReply(
        Complete.requestType,
        Complete.Request(code, 10),
        Complete.replyType
      )

      assert(reply.content.matches == List("ab\ud83d\ude00!"))
      assert(reply.content.cursor_start == 7)
      assert(reply.content.cursor_end == 10)
    }

    test("inspection cursor position as code points") {

      val prefix = "before-cursor:"
      val code   = prefix + "\ud83d\ude00\ud83d\ude00x"

      val reply = singleRequestReply(
        Inspect.requestType,
        Inspect.Request(code, prefix.length + 2, 0),
        Inspect.replyType
      )

      val text = reply.content.data.get("text/plain")
        .map(json => new String(json.value, StandardCharsets.UTF_8))
      val expectedText = "\"" + prefix + "\ud83d\ude00\ud83d\ude00\""

      assert(text == Some(expectedText))
    }

  }

}
