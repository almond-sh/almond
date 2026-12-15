package almond.interpreter.messagehandlers

import almond.channels.{Channel, Message => RawMessage}
import almond.interpreter.api.{CommHandler, DisplayData, ExecuteResult, OutputHandler}
import almond.interpreter.comm.DefaultCommHandler
import almond.interpreter.input.InputHandler
import almond.interpreter.messagehandlers.MessageHandler.{blocking0, blockingWithStatus}
import almond.interpreter.util.DisplayDataOps._
import almond.interpreter.util.{FastUnboundedQueue, Uninterruptible}
import almond.interpreter.{IOInterpreter, IsCompleteResult, KernelSession, Message}
import almond.logger.LoggerContext
import almond.protocol._
import almond.protocol.Codecs.unitCodec
import almond.util.ThreadUtil
import cats.effect.IO
import cats.effect.std.Queue
import cats.effect.unsafe.IORuntime
import cats.syntax.apply._
import fs2.concurrent.SignallingRef

import java.util.concurrent.{
  ConcurrentLinkedQueue,
  ScheduledFuture,
  ScheduledThreadPoolExecutor,
  TimeUnit
}
import java.util.concurrent.atomic.AtomicInteger

import scala.concurrent.ExecutionContext
import scala.jdk.CollectionConverters._

final case class InterpreterMessageHandlers(
  interpreter: IOInterpreter,
  session: KernelSession,
  commHandlerOpt: Option[CommHandler],
  inputHandlerOpt: Option[InputHandler],
  logCtx: LoggerContext,
  runAfterQueued: IO[Unit] => IO[Unit],
  exitSignal: SignallingRef[IO, Boolean],
  noExecuteInputFor: Set[String],
  ioRuntime: IORuntime
) {

  @deprecated("The queueEc parameter is unused, use the constructor not accepting it", "0.15.1")
  def this(
    interpreter: IOInterpreter,
    session: KernelSession,
    commHandlerOpt: Option[CommHandler],
    inputHandlerOpt: Option[InputHandler],
    queueEc: ExecutionContext,
    logCtx: LoggerContext,
    runAfterQueued: IO[Unit] => IO[Unit],
    exitSignal: SignallingRef[IO, Boolean],
    noExecuteInputFor: Set[String],
    ioRuntime: IORuntime
  ) =
    this(
      interpreter,
      session,
      commHandlerOpt,
      inputHandlerOpt,
      logCtx,
      runAfterQueued,
      exitSignal,
      noExecuteInputFor,
      ioRuntime
    )

  import com.github.plokhotnyuk.jsoniter_scala.core._
  import InterpreterMessageHandlers._

  /** Number of execute requests being processed.
    *
    * Other requests (completions, inspections, …) can be processed while an execute request is
    * being processed. In that case, these don't publish busy / idle statuses: the kernel is already
    * reported as busy because of the execute request, and publishing an idle status once they're
    * done would wrongly report it as idle while the cell is still running.
    */
  private val executingCount = new AtomicInteger

  /** Whether an execute request is being processed */
  def isExecuting: IO[Boolean] =
    IO(executingCount.get() > 0)

  /** Handles messages on the shell channel, that don't publish statuses while a cell is running */
  private def shellHandler[T: JsonValueCodec](messageType: MessageType[T])(
    handler: (Message[T], Queue[IO, (Channel, RawMessage)]) => IO[Unit]
  ): MessageHandler =
    blockingWithStatus(
      Set(Channel.Requests),
      messageType,
      session,
      logCtx,
      _ => isExecuting.map(!_)
    ) { (_, message, queue) =>
      handler(message, queue)
    }

  def executeHandler: MessageHandler =
    MessageHandler.blocking0Lazy(Channel.Requests, Execute.requestType, session, logCtx) {
      (rawMessage, message, queue) =>
        val main = executeMain(rawMessage, message, queue)
        IO(executingCount.incrementAndGet())
          .bracket(_ => main)(_ => IO(executingCount.decrementAndGet()).void)
    }

  private def executeMain(
    rawMessage: () => RawMessage,
    message: Message[Execute.Request],
    queue: Queue[IO, Either[Throwable, (Channel, RawMessage)]]
  ): IO[Unit] = {

    // added to from the thread running user code, hence the concurrent collection
    val payloads = new ConcurrentLinkedQueue[RawJson]
    val handler = new QueueOutputHandler(
      message,
      session,
      queue,
      commHandlerOpt,
      payloads,
      ioRuntime
    )

    def payloadsAsJson(): List[RawJson] =
      payloads.asScala.toList

    lazy val inputManagerOpt = inputHandlerOpt.map { h =>
      h.inputManager(message, (c, m) => IO(handler.flush()) *> queue.offer(Right((c, m))))
    }

    // silent requests must not publish execute_input / execute_result, and must not
    // store history nor increment the execution count
    val silent       = message.content.silent.getOrElse(false)
    val storeHistory = !silent && message.content.store_history.getOrElse(true)

    // TODO Evaluate message.content.user_expressions, and send their results in the reply
    // (these are empty for now, the result of the cell is only sent via execute_result)

    for {
      // Set if a former cell failed with stop_on_error. This can't be reset while we're processing
      // this message, as the reset is run on the execute queue, after the cells queued so far.
      aborted     <- interpreter.cancelledSignal.get
      countBefore <- interpreter.executionCount
      inputMessage = Execute.Input(
        // the execution count is only incremented when store_history is true, so that it matches
        // the one sent in the execute_reply below
        execution_count = if (storeHistory) countBefore + 1 else countBefore,
        code = message.content.code
      )
      _ <- {
        // no execute_input for silent requests, nor for cells that we don't run
        if (silent || aborted || noExecuteInputFor.contains(message.header.msg_id))
          IO.unit
        else
          message
            .publish(session, Execute.inputType, inputMessage)
            .enqueueOn0(Channel.Publish, queue)
      }
      res <- {
        if (aborted)
          IO.pure(ExecuteResult.Abort)
        else {
          val run = interpreter
            .execute(
              message.content.code,
              storeHistory,
              if (message.content.allow_stdin.getOrElse(true)) inputManagerOpt else None,
              Some(handler),
              Some(message)
            )
            // Errors here would end the kernel (see MessageHandler.blocking0): we report them as
            // errors of the cell instead
            .handleError(unexpectedErrorResult)
          // comm messages sent while the cell is running go along with its outputs
          val withComm = commHandlerOpt match {
            case Some(commHandler: DefaultCommHandler) =>
              commHandler.sendingTo(queue, message.header, () => handler.flush())(run)
            case _ => run
          }
          withComm.guarantee(IO(handler.close()))
        }
      }
      countAfter <- interpreter.executionCount
      _ <- res match {
        case v: ExecuteResult.Success if silent || v.data.isEmpty =>
          IO.unit
        case v: ExecuteResult.Success =>
          val result = Execute.Result(
            countAfter,
            v.data.jsonData,
            v.data.jsonMetadata,
            transient = Execute.DisplayData.Transient(v.data.idOpt)
          )
          message
            .publish(session, Execute.resultType, result)
            .enqueueOn0(Channel.Publish, queue)
        case e: ExecuteResult.Error =>
          val extra =
            if (message.content.stop_on_error.getOrElse(true))
              interpreter.cancelledSignal.set(true) *>
                runAfterQueued(interpreter.cancelledSignal.set(false))
            else
              IO.unit
          // Front-ends show the traceback of error outputs, or "ename: evalue" when it's empty,
          // which gives ": Compilation Failed" for errors without a name. So we always send a
          // traceback, the first line of the one of the execute_reply below without a stack trace.
          val traceback =
            if (e.stackTrace.isEmpty) List(errorHeader(e))
            else e.stackTrace
          val error = Execute.Error(e.name, e.message, traceback)
          extra *>
            message
              .publish(session, Execute.errorType, error)
              .enqueueOn0(Channel.Publish, queue)
        case ExecuteResult.Abort =>
          IO.unit
        case ExecuteResult.Exit =>
          exitSignal.set(true)
        case ExecuteResult.Close =>
          IO.unit
      }
      respOpt = res match {
        case v: ExecuteResult.Success =>
          Right(Execute.Reply.Success(countAfter, Map.empty, payload = payloadsAsJson()))
        case ex: ExecuteResult.Error =>
          val traceBack = errorHeader(ex) :: ex.stackTrace.map("    " + _)
          val r = Execute.Reply.Error(
            ex.name,
            ex.message,
            traceBack /* or just stackTrace? */,
            countAfter
          )
          Right(r)
        case ExecuteResult.Abort =>
          Right(Execute.Reply.Abort())
        case ExecuteResult.Exit =>
          val payload = Execute.Reply.Success.AskExitPayload("ask_exit", false)
          Right(Execute.Reply.Success(countAfter, Map(), List(RawJson(writeToArray(payload)))))
        case ExecuteResult.Close =>
          Left(new CloseExecutionException(Seq((Channel.Requests, rawMessage()))))
      }
      _ <- {
        respOpt match {
          case Right(resp) =>
            message
              .reply(session, Execute.replyType, resp)
              .enqueueOn0(Channel.Requests, queue)
          case Left(e) =>
            queue.offer(Left(e))
        }
      }
    } yield ()
  }

  def completeHandler: MessageHandler =
    shellHandler(Complete.requestType) { (message, queue) =>

      val code = message.content.code
      for {
        res <- interpreter.complete(code, codePointToCharIndex(code, message.content.cursor_pos))
        reply = Complete.Reply(
          res.completions.toList,
          charIndexToCodePoint(code, res.from),
          charIndexToCodePoint(code, res.until),
          res.metadata
        )
        _ <- message
          .reply(session, Complete.replyType, reply)
          .enqueueOn(Channel.Requests, queue)
      } yield ()
    }

  def otherHandlers: MessageHandler =
    kernelInfoHandler.orElse(
      completeHandler,
      interruptHandler,
      shutdownHandler,
      isCompleteHandler,
      inspectHandler,
      historyHandler
    )

  def isCompleteHandler: MessageHandler =
    shellHandler(IsComplete.requestType) { (message, queue) =>

      for {
        res <- interpreter.isComplete(message.content.code)
        _ <- message
          .reply(
            session,
            IsComplete.replyType,
            res.fold(IsComplete.Reply("unknown")) {
              case i: IsCompleteResult.Incomplete => IsComplete.Reply(i.status, Some(i.indent))
              case c                              => IsComplete.Reply(c.status)
            }
          )
          .enqueueOn(Channel.Requests, queue)
      } yield ()
    }

  def inspectHandler: MessageHandler =
    shellHandler(Inspect.requestType) { (message, queue) =>

      val code = message.content.code
      for {
        resOpt <- interpreter.inspect(
          code,
          codePointToCharIndex(code, message.content.cursor_pos),
          message.content.detail_level
        )
        reply = Inspect.Reply(
          found = resOpt.nonEmpty,
          data = resOpt.map(_.data).getOrElse(Map.empty),
          metadata = resOpt.map(_.metadata).getOrElse(Map.empty)
        )
        _ <- message
          .reply(session, Inspect.replyType, reply)
          .enqueueOn(Channel.Requests, queue)
      } yield ()
    }

  def historyHandler: MessageHandler =
    shellHandler(History.requestType) { (message, queue) =>
      for {
        reply <- interpreter.history(message.content)
        _ <- message
          .reply(session, History.replyType, reply)
          .enqueueOn(Channel.Requests, queue)
      } yield ()
    }

  def kernelInfoHandler: MessageHandler =
    // Protocol 5.5 allows this request on both channels. Like other requests, it publishes
    // busy / idle statuses on both of them, unless a cell is running.
    blockingWithStatus(
      Set(Channel.Requests, Channel.Control),
      MessageType[Unit](KernelInfo.requestType.messageType),
      session,
      logCtx,
      publishStatus = _ => isExecuting.map(!_)
    ) { (channel, message, queue) =>

      for {
        info <- interpreter.kernelInfo
        _ <- message
          .reply(session, KernelInfo.replyType, info)
          .enqueueOn(channel, queue)
      } yield ()
    }

  def shutdownHandler: MessageHandler =
    // v5.3 spec states "The request can be sent on either the control or shell channels.".
    blockingWithStatus(
      Set(Channel.Control, Channel.Requests),
      Shutdown.requestType,
      session,
      logCtx,
      publishStatus = _ => isExecuting.map(!_)
    ) { (channel, message, queue) =>

      for {
        _ <- exitSignal.set(true)
        _ <- interpreter.shutdown
        _ <- message
          .reply(session, Shutdown.replyType, Shutdown.Reply(message.content.restart))
          .enqueueOn(channel, queue)
      } yield ()
    }

  def interruptHandler: MessageHandler =
    // Interrupt requests are typically sent while a cell is running. Like other requests, they
    // don't publish busy / idle statuses in that case, which would wrongly report the kernel as idle.
    blockingWithStatus(
      Set(Channel.Control),
      Interrupt.requestType,
      session,
      logCtx,
      publishStatus = _ => isExecuting.map(!_)
    ) { (_, message, queue) =>

      for {
        _ <- interpreter.interrupt
        _ <- message
          .reply(session, Interrupt.replyType, Interrupt.Reply())
          .enqueueOn(Channel.Control, queue)
      } yield ()
    }

}

object InterpreterMessageHandlers {

  @deprecated("The queueEc parameter is unused, use the overload not accepting it", "0.15.1")
  def apply(
    interpreter: IOInterpreter,
    session: KernelSession,
    commHandlerOpt: Option[CommHandler],
    inputHandlerOpt: Option[InputHandler],
    queueEc: ExecutionContext,
    logCtx: LoggerContext,
    runAfterQueued: IO[Unit] => IO[Unit],
    exitSignal: SignallingRef[IO, Boolean],
    noExecuteInputFor: Set[String],
    ioRuntime: IORuntime
  ): InterpreterMessageHandlers =
    InterpreterMessageHandlers(
      interpreter,
      session,
      commHandlerOpt,
      inputHandlerOpt,
      logCtx,
      runAfterQueued,
      exitSignal,
      noExecuteInputFor,
      ioRuntime
    )

  private def unexpectedErrorResult(e: Throwable): ExecuteResult.Error =
    ExecuteResult.Error(
      e.getClass.getName,
      Option(e.getMessage).getOrElse(""),
      e.getStackTrace.toList.map("at " + _)
    )

  /** "name: message", or just the message for errors without a name */
  private def errorHeader(e: ExecuteResult.Error): String =
    Seq(e.name, e.message)
      .filter(_.nonEmpty)
      .mkString(": ")

  // Jupyter protocol >= 5.2 cursor positions are offsets in unicode code points, while
  // interpreters work with Java String indices (UTF-16 code units). These differ as soon
  // as code contains characters outside of the BMP (emojis, some mathematical letters, …).
  // Positions out of the bounds of the string are shifted as is.

  private[almond] def codePointToCharIndex(s: String, codePointIdx: Int): Int =
    if (codePointIdx <= 0) codePointIdx
    else {
      val count = s.codePointCount(0, s.length)
      if (codePointIdx >= count) s.length + (codePointIdx - count)
      else s.offsetByCodePoints(0, codePointIdx)
    }

  private[almond] def charIndexToCodePoint(s: String, charIdx: Int): Int =
    if (charIdx <= 0) charIdx
    else if (charIdx >= s.length) s.codePointCount(0, s.length) + (charIdx - s.length)
    else s.codePointCount(0, charIdx)

  // Leading-edge coalescing for bursty stdout/stderr writes (like IPython's OutStream):
  // the first write after idle is emitted immediately, while rapid subsequent writes to the same
  // stream are batched up to 10ms or 8KB and flushed before other outputs or cell completion.
  private val streamFlushIntervalMs = 10L
  private val streamFlushIntervalNs = streamFlushIntervalMs * 1000000L
  private val streamMaxBufferChars  = 8192

  private lazy val streamFlushScheduler: ScheduledThreadPoolExecutor = {
    val exec =
      new ScheduledThreadPoolExecutor(1, ThreadUtil.daemonThreadFactory("almond-output-flush"))
    exec.setRemoveOnCancelPolicy(true)
    exec
  }

  private final class QueueOutputHandler(
    message: Message[_],
    session: KernelSession,
    queue: Queue[IO, Either[Throwable, (Channel, RawMessage)]],
    commHandlerOpt: Option[CommHandler],
    payloads: ConcurrentLinkedQueue[RawJson],
    ioRuntime: IORuntime
  ) extends OutputHandler {

    private val fastQueueOpt: FastUnboundedQueue[Either[Throwable, (Channel, RawMessage)]] =
      queue match {
        case fast: FastUnboundedQueue[Either[Throwable, (Channel, RawMessage)]] => fast
        case _                                                                  => null
      }

    // Guards buffered stream state and ensures strict FIFO ordering between user threads and
    // scheduled flushes. Never invokes user code while held.
    private val streamLock                         = new Object
    private var closed                             = false
    private var pendingStream: String              = null
    private val pendingBuf                         = new java.lang.StringBuilder()
    private var lastFlushNs: Long                  = 0L
    private var scheduledFlush: ScheduledFuture[_] = null

    private val flushRunnable: Runnable = () => flush()

    // These are called from the thread running user code, whose interrupt flag might be set
    // if users interrupted a cell running code that doesn't check for interruptions
    private def offerRaw(channel: Channel, raw: RawMessage): Unit =
      if (fastQueueOpt != null)
        fastQueueOpt.offerSync(Right((channel, raw)))
      else
        Uninterruptible.unsafeRunSync(queue.offer(Right((channel, raw))))(ioRuntime)

    private def emitStreamLocked(on: String, text: String): Unit = {
      val raw = message
        .publish(
          session,
          Execute.streamType,
          Execute.Stream(name = on, text = text),
          ident = Some(on)
        )
        .asRawMessage
      offerRaw(Channel.Publish, raw)
    }

    private def flushLocked(now: Long): Unit = {
      if (scheduledFlush != null) {
        scheduledFlush.cancel(false)
        scheduledFlush = null
      }
      if (pendingBuf.length() > 0) {
        val name = pendingStream
        val text = pendingBuf.toString
        pendingBuf.setLength(0)
        pendingStream = null
        lastFlushNs = now
        emitStreamLocked(name, text)
      }
    }

    def flush(): Unit =
      streamLock.synchronized {
        if (pendingBuf.length() > 0 || scheduledFlush != null)
          flushLocked(System.nanoTime())
      }

    def close(): Unit =
      streamLock.synchronized {
        closed = true
        flushLocked(System.nanoTime())
      }

    private def print(on: String, s: String): Unit =
      if (s.nonEmpty)
        streamLock.synchronized {
          val now = System.nanoTime()
          if (closed)
            emitStreamLocked(on, s)
          else {
            if (pendingStream != null && pendingStream != on)
              flushLocked(now)

            if (
              pendingBuf.length() == 0 &&
              (lastFlushNs == 0L || (now - lastFlushNs) >= streamFlushIntervalNs)
            ) {
              lastFlushNs = now
              emitStreamLocked(on, s)
            }
            else {
              pendingStream = on
              pendingBuf.append(s)
              if (pendingBuf.length() >= streamMaxBufferChars)
                flushLocked(now)
              else if (scheduledFlush == null)
                scheduledFlush = streamFlushScheduler.schedule(
                  flushRunnable,
                  streamFlushIntervalMs,
                  TimeUnit.MILLISECONDS
                )
            }
          }
        }

    def stdout(s: String): Unit =
      print("stdout", s)
    def stderr(s: String): Unit =
      print("stderr", s)

    def display(data: DisplayData): Unit = {

      val content = Execute.DisplayData(
        data.jsonData,
        data.jsonMetadata,
        Execute.DisplayData.Transient(data.idOpt)
      )

      streamLock.synchronized {
        flushLocked(System.nanoTime())
        val raw = message
          .publish(session, Execute.displayDataType, content)
          .asRawMessage
        offerRaw(Channel.Publish, raw)
      }
    }

    def clearOutput(waitForNewOutput: Boolean): Unit =
      streamLock.synchronized {
        flushLocked(System.nanoTime())
        val raw = message
          .publish(session, Execute.clearOutputType, Execute.ClearOutput(waitForNewOutput))
          .asRawMessage
        offerRaw(Channel.Publish, raw)
      }

    def updateDisplay(displayData: DisplayData): Unit = {
      flush()
      // Using the commHandler rather than pushing a message through our own queue, so that
      // messages sent after the originating cell is done running, are still sent to the client.
      // TODO Warn if no commHandler is available
      commHandlerOpt.foreach(_.updateDisplay(displayData))
    }

    def canOutput(): Boolean = true

    def messageIdOpt: Option[String] = Some(message.header.msg_id)

    // Parsed right away, so that malformed payloads are reported to the code adding them, rather
    // than making us fail to send the execute_reply later on
    def addPayload(payload: String): Unit = {
      import com.github.plokhotnyuk.jsoniter_scala.core.{JsonReaderException, readFromString}
      val json =
        try readFromString(payload)(RawJson.codec)
        catch {
          case e: JsonReaderException =>
            throw new IllegalArgumentException(s"Malformed JSON payload: ${e.getMessage}", e)
        }
      payloads.add(json)
    }
  }

}
