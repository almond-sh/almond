package almond.interpreter.messagehandlers

import almond.channels.Channel
import almond.interpreter.{KernelSession, Message}
import almond.interpreter.TestInterpreter.StringBOps
import almond.logger.LoggerContext
import almond.protocol.{Header, MessageType, RawJson, Status}
import cats.effect.IO
import cats.effect.unsafe.IORuntime
import utest._

import scala.concurrent.ExecutionContext
import scala.concurrent.duration.DurationInt

object MessageHandlerTests extends TestSuite {

  private implicit val ioRuntime: IORuntime = IORuntime.global

  private val session  = KernelSession.create()
  private val queueEc  = ExecutionContext.global
  private val logCtx   = LoggerContext.nop
  private val testType = MessageType[RawJson]("test_request")
  private val testInput = Message(
    Header(
      msg_id = "4f4a1b0e-1a1d-4d1b-9a3e-1c2a5f7d0b11",
      username = "",
      session = "66fee418-b43a-42b2-bba9-cc91ffac014a",
      msg_type = testType.messageType,
      version = Some("5.4")
    ),
    RawJson("{}".bytes)
  )

  /** Runs the stream handler returns for testInput, failing if it doesn't end in time
    *
    * @return
    *   the types of the messages the stream emitted, with the state of the status ones
    */
  private def run(handler: MessageHandler): Seq[String] = {
    val stream = handler.handle(Channel.Requests, testInput) match {
      case Some(Right(s)) => s
      case other          => sys.error(s"Unexpected handler result: $other")
    }
    stream
      .compile
      .toList
      .timeout(10.seconds)
      .unsafeRunSync()
      .map {
        case (channel, rawMsg) =>
          val msg = Message.parse[RawJson](rawMsg).fold(e => throw e, identity)
          if (msg.header.msg_type == Status.messageType.messageType) {
            val state = msg.decodeAs[Status].fold(e => throw e, identity).content
            s"$channel ${msg.header.msg_type} ${state.execution_state}"
          }
          else
            s"$channel ${msg.header.msg_type}"
      }
  }

  private def blocking(publishStatus: Boolean)(main: IO[Unit]): MessageHandler =
    MessageHandler.blocking(
      Channel.Requests,
      testType,
      session,
      queueEc,
      logCtx,
      publishStatus = publishStatus
    )((_, _) => main)

  private def blocking0(main: IO[Unit]): MessageHandler =
    MessageHandler.blocking0(Channel.Requests, testType, session, queueEc, logCtx) {
      (_, _, _) => main
    }

  private val busyIdle = Seq(
    s"${Channel.Publish} status busy",
    s"${Channel.Publish} status idle"
  )

  val tests = Tests {

    test("blocking") {
      test("success") {
        val res = run(blocking(publishStatus = true)(IO.unit))
        assert(res == busyIdle)
      }
      test("error") {
        val res = run(blocking(publishStatus = true)(IO.raiseError(new Exception("foo"))))
        assert(res == busyIdle)
      }
      test("canceled") {
        // Status idle isn't sent then, but the stream should still end
        val res = run(blocking(publishStatus = true)(IO.canceled))
        assert(res == busyIdle.take(1))
      }
      test("canceledNoStatus") {
        val res = run(blocking(publishStatus = false)(IO.canceled))
        assert(res.isEmpty)
      }
    }

    test("blocking0") {
      test("success") {
        val res = run(blocking0(IO.unit))
        assert(res == busyIdle)
      }
      test("error") {
        val res = run(blocking0(IO.raiseError(new Exception("foo"))))
        assert(res == busyIdle)
      }
      test("canceled") {
        val res = run(blocking0(IO.canceled))
        assert(res == busyIdle.take(1))
      }
    }
  }

}
