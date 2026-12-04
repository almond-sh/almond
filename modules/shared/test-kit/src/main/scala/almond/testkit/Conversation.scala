package almond.testkit

import almond.channels.{Channel, Message => RawMessage}
import almond.interpreter.Message
import almond.protocol.{Header, MessageType, Protocol, RawJson, Status}
import cats.effect.IO
import cats.effect.std.Queue
import cats.effect.unsafe.IORuntime
import com.github.plokhotnyuk.jsoniter_scala.core.{JsonValueCodec, readFromArray}
import fs2.Stream

import java.util.UUID
import java.util.concurrent.TimeoutException

import scala.collection.mutable
import scala.concurrent.duration.{DurationInt, FiniteDuration}

/** Exchanges messages with a kernel one at a time, from the calling thread
  *
  * Unlike the helpers of [[Dsl]], that send a request and wait for the kernel to be done with it,
  * this lets tests send requests while the kernel is busy with former ones, and wait for specific
  * messages, like when a debugger is paused in a cell that's being run.
  *
  * Messages are kept once received, so that tests can wait for them in any order.
  */
final class Conversation private (
  sessionId: Dsl.SessionId,
  toKernel: Queue[IO, Option[(Channel, RawMessage)]],
  session: Dsl.Session
) {

  private val lock              = new Object
  private val received          = new mutable.ArrayBuffer[(Channel, Message[RawJson])]
  private val consumed          = new mutable.HashSet[Int]
  private val issues            = new mutable.ListBuffer[String]
  @volatile private var failure = Option.empty[Throwable]

  private val specLint = new ClientStreams.SpecLint

  private[testkit] def onMessage(channel: Channel, message: Message[RawJson]): Unit =
    lock.synchronized {
      val issues0 = specLint.issues(message)
      if (issues0.nonEmpty)
        issues += s"Message of type ${message.header.msg_type} on $channel doesn't follow the " +
          s"Jupyter protocol: ${issues0.mkString(", ")}"
      received += channel -> message
      lock.notifyAll()
    }

  private[testkit] def onFailure(e: Throwable): Unit =
    lock.synchronized {
      failure = Some(e)
      lock.notifyAll()
    }

  /** Sends a message to the kernel, returns its header */
  def send[T: JsonValueCodec](
    channel: Channel,
    msgType: MessageType[T],
    content: T
  ): Header = {
    val header = Header(
      msg_id = UUID.randomUUID().toString,
      username = "test",
      session = sessionId.sessionId,
      msg_type = msgType.messageType,
      version = Some(Protocol.versionStr)
    )
    val msg = Message(header, content).on(channel)
    toKernel.offer(Some(msg)).unsafeRunSync()(session.helperIORuntime)
    header
  }

  /** Waits for the first message not returned before that `f` accepts */
  def await[T](what: String, timeout: FiniteDuration = 1.minute)(
    f: PartialFunction[(Channel, Message[RawJson]), T]
  ): T = {
    val deadline = System.nanoTime() + timeout.toNanos
    lock.synchronized {
      var res = Option.empty[T]
      while (res.isEmpty) {
        if (issues.nonEmpty)
          throw new Exception(issues.mkString(System.lineSeparator()))
        for (e <- failure)
          throw new Exception(s"Error while waiting for $what", e)
        res = received.indices.iterator
          .filter(!consumed(_))
          .map(idx => (idx, f.lift(received(idx))))
          .collectFirst {
            case (idx, Some(t)) =>
              consumed += idx
              t
          }
        if (res.isEmpty) {
          val remaining = (deadline - System.nanoTime()) / 1000000L
          if (remaining <= 0L) {
            val types = received.map { case (c, m) => s"${m.header.msg_type} on $c" }
            throw new TimeoutException(
              s"Timeout after $timeout while waiting for $what (received: ${types.mkString(", ")})"
            )
          }
          lock.wait(remaining)
        }
      }
      res.get
    }
  }

  /** Waits for the reply to the message with that header */
  def reply(request: Header, timeout: FiniteDuration = 1.minute): Message[RawJson] =
    await(s"reply to ${request.msg_type}", timeout) {
      case (_, m) if m.header.msg_type.endsWith("_reply") && isChild(m, request) => m
    }

  /** Waits for the idle status that follows the processing of the message with that header */
  def idle(request: Header, timeout: FiniteDuration = 1.minute): Unit =
    await(s"idle status after ${request.msg_type}", timeout) {
      case (Channel.Publish, m)
          if m.header.msg_type == Status.messageType.messageType && isChild(m, request) &&
          readFromArray(m.content.value)(Status.codec).execution_state ==
            Status.idle.execution_state =>
    }

  /** Sends a request, and waits for its reply and for the kernel to be idle again */
  def request[T: JsonValueCodec](
    channel: Channel,
    msgType: MessageType[T],
    content: T,
    timeout: FiniteDuration = 1.minute
  ): Message[RawJson] = {
    val header = send(channel, msgType, content)
    val reply0 = reply(header, timeout)
    idle(header, timeout)
    reply0
  }

  private def isChild(m: Message[RawJson], parent: Header): Boolean =
    m.parent_header.exists(_.msg_id == parent.msg_id)

  private[testkit] def close(): Unit =
    toKernel.offer(None).unsafeRunSync()(session.helperIORuntime)
}

object Conversation {

  /** Runs `f`, that exchanges messages with the kernel of `session` via the passed [[Conversation]]
    *
    * @param timeout
    *   how long the whole exchange can take
    */
  def apply[T](timeout: FiniteDuration = 3.minutes)(f: Conversation => T)(implicit
    sessionId: Dsl.SessionId,
    session: Dsl.Session
  ): T = {
    implicit val ioRuntime: IORuntime = session.helperIORuntime
    val toKernel = Queue.unbounded[IO, Option[(Channel, RawMessage)]].unsafeRunSync()
    val conv     = new Conversation(sessionId, toKernel, session)

    val streams = ClientStreams(
      Stream.fromQueueNoneTerminated(toKernel),
      _.evalMap {
        case (c, raw) =>
          IO.fromEither(Message.parse[RawJson](raw)).map(conv.onMessage(c, _))
      },
      mutable.ListBuffer.empty
    )

    val runThread = new Thread("almond-test-conversation") {
      setDaemon(true)
      override def run(): Unit =
        try session.run(streams, timeout)
        catch {
          case e: Throwable =>
            conv.onFailure(e)
        }
    }
    runThread.start()

    try f(conv)
    finally {
      conv.close()
      runThread.join(1.minute.toMillis)
    }
  }
}
