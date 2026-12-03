package almond.interpreter.messagehandlers

import almond.channels.{Channel, Message => RawMessage}
import almond.interpreter.{KernelSession, Message}
import almond.interpreter.comm.CommTargetManager
import almond.logger.LoggerContext
import almond.protocol.{Comm, CommInfo, MessageType}
import cats.effect.IO
import cats.effect.std.Queue
import com.github.plokhotnyuk.jsoniter_scala.core.JsonValueCodec

import scala.concurrent.ExecutionContext
import almond.protocol.RawJson

final case class CommMessageHandlers(
  commManager: CommTargetManager,
  session: KernelSession,
  logCtx: LoggerContext,
  isExecuting: IO[Boolean] = IO.pure(false)
) {

  @deprecated("The queueEc parameter is unused, use the constructor not accepting it", "0.15.1")
  def this(
    commManager: CommTargetManager,
    session: KernelSession,
    queueEc: ExecutionContext,
    logCtx: LoggerContext,
    isExecuting: IO[Boolean]
  ) =
    this(commManager, session, logCtx, isExecuting)

  @deprecated("The queueEc parameter is unused, use the constructor not accepting it", "0.15.1")
  def this(
    commManager: CommTargetManager,
    session: KernelSession,
    queueEc: ExecutionContext,
    logCtx: LoggerContext
  ) =
    this(commManager, session, logCtx)

  /** Comm messages can be processed while a cell is running (widget interactions, …). In that case,
    * these don't publish busy / idle statuses, which would wrongly report the kernel as idle while
    * the cell is still running.
    */
  private def handler[T: JsonValueCodec](messageType: MessageType[T])(
    handle: (Message[T], Queue[IO, (Channel, RawMessage)]) => IO[Unit]
  ): MessageHandler =
    MessageHandler.blockingWithStatus(
      Set(Channel.Requests),
      messageType,
      session,
      logCtx,
      _ => isExecuting.map(!_)
    ) { (_, message, queue) =>
      handle(message, queue)
    }

  def commOpenHandler: MessageHandler =
    handler(Comm.openType) {
      (message, queue) =>
        commManager.target(message.content.target_name) match {
          case None =>
            // comm messages from the kernel go on IOPub, frontends don't expect them on shell
            message
              .publish(
                session,
                Comm.closeType,
                Comm.Close(message.content.comm_id, RawJson.emptyObj)
              )
              .enqueueOn(Channel.Publish, queue)

          case Some(target) =>
            commManager.addId(target, message.content.comm_id)
            target.open(
              message.content.comm_id,
              message.content.data.value,
              message.buffers,
              Some(message.header)
            )
        }
    }

  def commMessageHandler: MessageHandler =
    handler(Comm.messageType) {
      (message, _) =>
        commManager.fromId(message.content.comm_id) match {
          case None => // FIXME Log error
            IO.unit
          case Some(target) =>
            target.message(
              message.content.comm_id,
              message.content.data.value,
              message.buffers,
              Some(message.header)
            )
        }
    }

  def commCloseHandler: MessageHandler =
    handler(Comm.closeType) {
      (message, _) =>
        commManager.removeId(message.content.comm_id) match {
          case None => // FIXME Log error
            IO.unit
          case Some(target) =>
            target.close(message.content.comm_id, message.content.data.value)
        }
    }

  def commInfoHandler: MessageHandler =
    handler(CommInfo.requestType) {
      (message, queue) =>

        val commsIO =
          message.content.target_name match {
            case None =>
              commManager.allInfos
            case Some(name) =>
              val info = CommInfo.Info(name)
              commManager.allIds(name).map(_.map(_ -> info).toMap)
          }

        for {
          comms <- commsIO
          _ <- queue.offer(
            message
              .reply(session, CommInfo.replyType, CommInfo.Reply(comms))
              .on(Channel.Requests)
          )
        } yield ()
    }

  def messageHandler: MessageHandler =
    commOpenHandler.orElse(
      commMessageHandler,
      commCloseHandler,
      commInfoHandler
    )

}

object CommMessageHandlers {

  @deprecated("The queueEc parameter is unused, use the overload not accepting it", "0.15.1")
  def apply(
    commManager: CommTargetManager,
    session: KernelSession,
    queueEc: ExecutionContext,
    logCtx: LoggerContext,
    isExecuting: IO[Boolean]
  ): CommMessageHandlers =
    CommMessageHandlers(commManager, session, logCtx, isExecuting)

  @deprecated("The queueEc parameter is unused, use the overload not accepting it", "0.15.1")
  def apply(
    commManager: CommTargetManager,
    session: KernelSession,
    queueEc: ExecutionContext,
    logCtx: LoggerContext
  ): CommMessageHandlers =
    CommMessageHandlers(commManager, session, logCtx)
}
