package almond.interpreter.messagehandlers

import fs2.Stream
import almond.channels.{Channel, Message => RawMessage}
import almond.interpreter.{KernelSession, Message}
import almond.interpreter.util.FastUnboundedQueue
import almond.logger.{Logger, LoggerContext}
import almond.protocol.{MessageType, RawJson, Status}
import cats.effect.IO
import cats.effect.std.Queue

import scala.concurrent.ExecutionContext

/** Wraps a partial function, able to handle some [[Message]]s arriving via a given [[Channel]].
  *
  * If a [[Message]] is handled, one can get either a [[Throwable]], meaning the message was
  * malformed, or a [[Stream]] of [[RawMessage]] to be sent on a given [[Channel]] as answer.
  */
final case class MessageHandler(
  handler: PartialFunction[
    (Channel, Message[RawJson]),
    Either[Throwable, Stream[IO, (Channel, RawMessage)]]
  ]
) {

  def orElse(other: MessageHandler*): MessageHandler =
    MessageHandler(
      other.foldLeft(handler)((acc, h) => acc.orElse(h.handler))
    )

  private lazy val lifted = handler.lift

  def handle(
    channel: Channel,
    message: Message[RawJson]
  ): Option[Either[Throwable, Stream[IO, (Channel, RawMessage)]]] =
    lifted((channel, message))

  def handle(
    channel: Channel,
    message: RawMessage
  ): Option[Either[Throwable, Stream[IO, (Channel, RawMessage)]]] =
    Message.parse[RawJson](message) match {
      case Left(error) =>
        Some(Left(new Exception(s"Error decoding message: $error")))
      case Right(message0) =>
        handle(channel, message0)
    }

  def handleOrLogError(
    channel: Channel,
    message: RawMessage,
    log: Logger
  ): Option[Stream[IO, (Channel, RawMessage)]] =
    handle(channel, message).map {
      case Left(e) =>
        log.error(s"Ignoring error decoding message${System.lineSeparator()}$message", e)
        Stream.empty
      case Right(s) => s
    }

  private[almond] def handleOrLogError(
    channel: Channel,
    message: Message[RawJson],
    log: Logger
  ): Option[Stream[IO, (Channel, RawMessage)]] =
    handle(channel, message).map {
      case Left(e) =>
        log.error(s"Ignoring error decoding message${System.lineSeparator()}$message", e)
        Stream.empty
      case Right(s) => s
    }

}

object MessageHandler {

  import com.github.plokhotnyuk.jsoniter_scala.core.JsonValueCodec

  def empty: MessageHandler =
    MessageHandler(PartialFunction.empty)

  /** Constructs a [[MessageHandler]], able to handle a [[Message]] of a single type from a single
    * [[Channel]].
    *
    * The passed handler should return a [[Stream]] of messages as a response to the incoming
    * message.
    *
    * @param channel:
    *   [[Channel]] this [[MessageHandler]] handles [[Message]]s from
    * @param messageType:
    *   type of the [[Message]]s this [[MessageHandler]] handles
    */
  def apply[T](
    channel: Channel,
    messageType: MessageType[T]
  )(
    handler: Message[T] => Stream[IO, (Channel, RawMessage)]
  )(implicit codec: JsonValueCodec[T]): MessageHandler =
    MessageHandler {
      case (`channel`, message) if message.messageType == messageType =>
        tryDecode[T](message).map(handler)
    }

  def create0[T](
    channel: Channel,
    messageType: MessageType[T]
  )(
    handler: (RawMessage, Message[T]) => Stream[IO, (Channel, RawMessage)]
  )(implicit codec: JsonValueCodec[T]): MessageHandler =
    MessageHandler {
      case (`channel`, message) if message.messageType == messageType =>
        // wish we didn't have to call asRawMessage here, but rather had the original RawMessage
        tryDecode[T](message).map(m => handler(message.asRawMessage, m))
    }

  /** Constructs a [[MessageHandler]], able to handle a [[Message]] of a single type from one of
    * several [[Channel]]s.
    *
    * The passed handler should return a [[Stream]] of messages as a response to the incoming
    * message.
    *
    * @param channels:
    *   Set of [[Channel]]s this [[MessageHandler]] handles [[Message]]s from
    * @param messageType:
    *   type of the [[Message]]s this [[MessageHandler]] handles
    */
  def apply[T](
    channels: Set[Channel],
    messageType: MessageType[T]
  )(
    handler: (Channel, Message[T]) => Stream[IO, (Channel, RawMessage)]
  )(implicit codec: JsonValueCodec[T]): MessageHandler =
    MessageHandler {
      case (channel, message) if message.messageType == messageType && channels.contains(channel) =>
        tryDecode[T](message).map(msg => handler(channel, msg))
    }

  private def tryDecode[T: JsonValueCodec](message: Message[RawJson])
    : Either[Exception, Message[T]] =
    message
      .decodeAs[T]
      .left
      .map(e => new Exception(s"Error decoding message: $e"))

  /** Constructs a [[MessageHandler]], that reports the kernel as busy while a [[Message]] is being
    * processed.
    *
    * Messages can be pushed to the queue passed to the handler, while the [[IO]] it returns is
    * being run.
    *
    * @param channel:
    *   [[Channel]] this [[MessageHandler]] handles [[Message]]s from
    * @param messageType:
    *   type of the [[Message]]s this [[MessageHandler]] handles
    * @param session:
    *   session of the kernel, used in the headers of the status messages
    * @param publishStatus:
    *   whether to publish the kernel status (busy, then idle) around the processing of messages
    */
  def blocking[T: JsonValueCodec](
    channel: Channel,
    messageType: MessageType[T],
    session: KernelSession,
    logCtx: LoggerContext,
    publishStatus: Boolean
  )(
    handler: (Message[T], Queue[IO, (Channel, RawMessage)]) => IO[Unit]
  ): MessageHandler =
    MessageHandler(channel, messageType) { message =>
      blockingTaskStream(message, session, logCtx, publishStatus = publishStatus) { queue =>
        handler(message, queue)
      }
    }

  /** Like [[blocking]] above, publishing the kernel status */
  def blocking[T: JsonValueCodec](
    channel: Channel,
    messageType: MessageType[T],
    session: KernelSession,
    logCtx: LoggerContext
  )(
    handler: (Message[T], Queue[IO, (Channel, RawMessage)]) => IO[Unit]
  ): MessageHandler =
    blocking(channel, messageType, session, logCtx, publishStatus = true)(handler)

  @deprecated("The queueEc parameter is unused, use the overload without it", "0.15.1")
  def blocking[T: JsonValueCodec](
    channel: Channel,
    messageType: MessageType[T],
    session: KernelSession,
    queueEc: ExecutionContext,
    logCtx: LoggerContext,
    publishStatus: Boolean = true
  )(
    handler: (Message[T], Queue[IO, (Channel, RawMessage)]) => IO[Unit]
  ): MessageHandler =
    blocking(channel, messageType, session, logCtx, publishStatus)(handler)

  def blocking[T: JsonValueCodec](
    channels: Set[Channel],
    messageType: MessageType[T],
    session: KernelSession,
    logCtx: LoggerContext,
    publishStatus: Channel => Boolean
  )(
    handler: (Channel, Message[T], Queue[IO, (Channel, RawMessage)]) => IO[Unit]
  ): MessageHandler =
    MessageHandler(channels, messageType) { (channel, message) =>
      blockingTaskStream(
        message,
        session,
        logCtx,
        publishStatus = publishStatus(channel)
      ) { queue =>
        handler(channel, message, queue)
      }
    }

  @deprecated("The queueEc parameter is unused, use the overload without it", "0.15.1")
  def blocking[T: JsonValueCodec](
    channels: Set[Channel],
    messageType: MessageType[T],
    session: KernelSession,
    queueEc: ExecutionContext,
    logCtx: LoggerContext,
    publishStatus: Channel => Boolean
  )(
    handler: (Channel, Message[T], Queue[IO, (Channel, RawMessage)]) => IO[Unit]
  ): MessageHandler =
    blocking(channels, messageType, session, logCtx, publishStatus)(handler)

  /** Like [[blocking]], but whether the kernel status is published or not is decided right before
    * the message starts being processed, by running `publishStatus`.
    */
  def blockingWithStatus[T: JsonValueCodec](
    channels: Set[Channel],
    messageType: MessageType[T],
    session: KernelSession,
    logCtx: LoggerContext,
    publishStatus: Channel => IO[Boolean]
  )(
    handler: (Channel, Message[T], Queue[IO, (Channel, RawMessage)]) => IO[Unit]
  ): MessageHandler =
    MessageHandler(channels, messageType) { (channel, message) =>
      blockingTaskStreamWithStatus(
        message,
        session,
        logCtx,
        publishStatus(channel)
      ) { queue =>
        handler(channel, message, queue)
      }
    }

  @deprecated("The queueEc parameter is unused, use the overload without it", "0.15.1")
  def blockingWithStatus[T: JsonValueCodec](
    channels: Set[Channel],
    messageType: MessageType[T],
    session: KernelSession,
    queueEc: ExecutionContext,
    logCtx: LoggerContext,
    publishStatus: Channel => IO[Boolean]
  )(
    handler: (Channel, Message[T], Queue[IO, (Channel, RawMessage)]) => IO[Unit]
  ): MessageHandler =
    blockingWithStatus(channels, messageType, session, logCtx, publishStatus)(handler)

  /** Like [[blocking]], but the handler can push errors to the queue, to stop processing messages
    * (see [[CloseExecutionException]])
    *
    * Errors of the [[IO]] the handler returns are only logged.
    */
  def blocking0[T: JsonValueCodec](
    channel: Channel,
    messageType: MessageType[T],
    session: KernelSession,
    logCtx: LoggerContext
  )(
    handler: (
      RawMessage,
      Message[T],
      Queue[IO, Either[Throwable, (Channel, RawMessage)]]
    ) => IO[Unit]
  ): MessageHandler =
    MessageHandler.create0(channel, messageType) { (rawMessage, message) =>
      blockingTaskStream0(message, session, logCtx) { queue =>
        handler(rawMessage, message, queue)
      }
    }

  private[almond] def blocking0Lazy[T: JsonValueCodec](
    channel: Channel,
    messageType: MessageType[T],
    session: KernelSession,
    logCtx: LoggerContext
  )(
    handler: (
      () => RawMessage,
      Message[T],
      Queue[IO, Either[Throwable, (Channel, RawMessage)]]
    ) => IO[Unit]
  ): MessageHandler =
    MessageHandler {
      case (`channel`, message) if message.messageType == messageType =>
        tryDecode[T](message).map { m =>
          blockingTaskStream0(m, session, logCtx) { queue =>
            handler(() => message.asRawMessage, m, queue)
          }
        }
    }

  @deprecated("The queueEc parameter is unused, use the overload without it", "0.15.1")
  def blocking0[T: JsonValueCodec](
    channel: Channel,
    messageType: MessageType[T],
    session: KernelSession,
    queueEc: ExecutionContext,
    logCtx: LoggerContext
  )(
    handler: (
      RawMessage,
      Message[T],
      Queue[IO, Either[Throwable, (Channel, RawMessage)]]
    ) => IO[Unit]
  ): MessageHandler =
    blocking0(channel, messageType, session, logCtx)(handler)

  private def blockingTaskStream(
    currentMessage: Message[_],
    session: KernelSession,
    logCtx: LoggerContext,
    publishStatus: Boolean
  )(
    run: Queue[IO, (Channel, RawMessage)] => IO[Unit]
  ): Stream[IO, (Channel, RawMessage)] =
    blockingTaskStreamWithStatus(
      currentMessage,
      session,
      logCtx,
      IO.pure(publishStatus)
    )(run)

  private def blockingTaskStreamWithStatus(
    currentMessage: Message[_],
    session: KernelSession,
    logCtx: LoggerContext,
    publishStatus0: IO[Boolean]
  )(
    run: Queue[IO, (Channel, RawMessage)] => IO[Unit]
  ): Stream[IO, (Channel, RawMessage)] = {

    val log = logCtx(getClass)

    /*
     * While the task returned by run is being evaluated, messages can be pushed to the queue it is passed.
     */

    def status(queue: Queue[IO, (Channel, RawMessage)], state: Status): IO[Unit] =
      currentMessage
        .publish(session, Status.messageType, state)
        .enqueueOn(Channel.Publish, queue)

    val poisonPill: (Channel, RawMessage) = null // a bit meh

    val task = for {
      publishStatus <- publishStatus0
      queue         <- IO(new FastUnboundedQueue[(Channel, RawMessage)])
      main = run(queue)
      _ <- {
        val t = for {
          _ <- if (publishStatus) status(queue, Status.busy) else IO.unit
          _ <- main.attempt.map { a =>
            a.left.foreach { e =>
              log.error(s"Error while processing ${currentMessage.header.msg_type} message", e)
            }
          }
          _ <- if (publishStatus) status(queue, Status.idle) else IO.unit
        } yield ()

        val t0 = t.attempt.flatMap {
          case Left(e) =>
            log.error(
              s"Internal error while processing ${currentMessage.header.msg_type} message",
              e
            )
            IO.raiseError(e)
          case Right(()) =>
            IO.unit
        }

        // Offering the pill even if t fails or is canceled, so that the stream below ends,
        // and doesn't block the processing of later messages
        t0.guarantee(queue.offer(poisonPill)).start
      }
    } yield Stream.repeatEval(queue.take).takeWhile(_ != poisonPill)

    Stream.eval(task).flatten
  }

  private def blockingTaskStream0(
    currentMessage: Message[_],
    session: KernelSession,
    logCtx: LoggerContext
  )(
    run: Queue[IO, Either[Throwable, (Channel, RawMessage)]] => IO[Unit]
  ): Stream[IO, (Channel, RawMessage)] = {

    val log = logCtx(getClass)

    /*
     * While the task returned by run is being evaluated, messages can be pushed to the queue it is passed.
     */

    def status(
      queue: Queue[IO, Either[Throwable, (Channel, RawMessage)]],
      state: Status
    ): IO[Unit] = {
      val m = currentMessage.publish(session, Status.messageType, state)
      queue.offer(Right((Channel.Publish, m.asRawMessage)))
    }

    val poisonPill: (Channel, RawMessage) = null // a bit meh

    val task =
      for {
        queue <- IO(new FastUnboundedQueue[Either[Throwable, (Channel, RawMessage)]])
        main = run(queue)
        _ <- {
          val t = for {
            _ <- status(queue, Status.busy)
            _ <- main.attempt.map {
              case Left(e) =>
                // Not passing e to the queue: it would fail the stream, and end the kernel. The
                // handler can still do that on purpose, by pushing errors to the queue itself.
                log.error(s"Error while processing ${currentMessage.header.msg_type} message", e)
              case Right(_) =>
            }
            _ <- status(queue, Status.idle)
          } yield ()

          val t0 = t.attempt.flatMap {
            case Left(e) =>
              log.error(
                s"Internal error while processing ${currentMessage.header.msg_type} message",
                e
              )
              IO.raiseError(e)
            case Right(()) =>
              IO.unit
          }

          // Offering the pill even if t fails or is canceled, so that the stream below ends,
          // and doesn't block the processing of later messages
          t0.guarantee(queue.offer(Right(poisonPill))).start
        }
      } yield Stream.repeatEval(queue.take)
        .evalMap {
          case Left(e)  => IO.raiseError(e)
          case Right(v) => IO.pure(v)
        }
        .takeWhile(_ != poisonPill)

    Stream.eval(task).flatten
  }

  def discard(pf: PartialFunction[(Channel, Message[RawJson]), Unit]): MessageHandler =
    MessageHandler {
      pf.andThen(_ => Right(Stream.empty))
    }

}
