package almond.kernel

import java.nio.file.{AtomicMoveNotSupportedException, Files, Path, Paths, StandardCopyOption}
import java.nio.file.attribute.PosixFilePermissions

import almond.channels.zeromq.{ZeromqRegistration, ZeromqThreads}
import almond.channels.{Channel, Connection, ConnectionParameters, Message => RawMessage}
import almond.interpreter.{
  IOInterpreter,
  Interpreter,
  InterpreterToIOInterpreter,
  KernelSession,
  Message
}
import almond.interpreter.comm.DefaultCommHandler
import almond.interpreter.input.InputHandler
import almond.interpreter.util.FastUnboundedQueue
import almond.interpreter.messagehandlers.{
  CloseExecutionException,
  CommMessageHandlers,
  DebugMessageHandlers,
  InterpreterMessageHandlers,
  MessageHandler
}
import almond.logger.LoggerContext
import almond.protocol.{RawJson, Registration, Status, Connection => JsonConnection}
import cats.effect.IO
import cats.effect.std.Queue
import com.github.plokhotnyuk.jsoniter_scala.core.writeToArray
import fs2.concurrent.SignallingRef
import fs2.{Pipe, Stream}

import scala.concurrent.ExecutionContext
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.Duration

final case class Kernel(
  interpreter: IOInterpreter,
  session: KernelSession,
  backgroundMessagesQueue: Queue[IO, (Channel, RawMessage)],
  executeQueue: Queue[IO, Option[(
    Option[(Channel, RawMessage)],
    Stream[IO, (Channel, RawMessage)]
  )]],
  otherQueue: Queue[IO, Option[Stream[IO, (Channel, RawMessage)]]],
  backgroundCommHandlerOpt: Option[DefaultCommHandler],
  inputHandler: InputHandler,
  kernelThreads: KernelThreads,
  logCtx: LoggerContext,
  extraHandler: IO[Boolean] => MessageHandler,
  noExecuteInputFor: Set[String]
) {

  private lazy val log = logCtx(getClass)

  def replies(requests: Stream[IO, (Channel, RawMessage)]): Stream[IO, (Channel, RawMessage)] = {

    val exitSignal = SignallingRef[IO, Boolean](false)

    // Like otherQueue, for messages on the control and stdin channels. These are processed
    // independently of the messages of otherQueue (from the shell channel), so that a slow handler
    // there (completion, comm message running user code, …) doesn't prevent interrupting or
    // shutting down the kernel, nor answering an input request of the running cell.
    val newQueue = Queue.unbounded[IO, Option[Stream[IO, (Channel, RawMessage)]]]

    val init = for {
      exitSignal0  <- exitSignal
      controlQueue <- newQueue
      inputQueue   <- newQueue
    } yield (exitSignal0, controlQueue, inputQueue)

    Stream.eval(init).flatMap { case (exitSignal0, controlQueue, inputQueue) =>

      val interpreterMessageHandler = InterpreterMessageHandlers(
        interpreter,
        session,
        backgroundCommHandlerOpt,
        Some(inputHandler),
        logCtx,
        io => executeQueue.offer(Some(None -> Stream.exec(io))),
        exitSignal0,
        noExecuteInputFor,
        kernelThreads.ioRuntime
      )

      val commMessageHandler = backgroundCommHandlerOpt match {
        case None =>
          MessageHandler.empty
        case Some(commHandler) =>
          CommMessageHandlers(
            commHandler.commTargetManager,
            session,
            logCtx,
            interpreterMessageHandler.isExecuting
          )
            .messageHandler
      }

      val debugMessageHandler = interpreter.debugger match {
        case None =>
          MessageHandler.empty
        case Some(debugger) =>
          new DebugMessageHandlers(
            debugger,
            session,
            backgroundMessagesQueue,
            logCtx,
            kernelThreads.ioRuntime
          ).handler
      }

      // handlers whose messages are processed straightaway (no queueing to enforce sequential processing)
      val immediateHandlers = inputHandler.messageHandler
        .orElse(interpreterMessageHandler.otherHandlers)
        .orElse(debugMessageHandler)
        .orElse(commMessageHandler)
        .orElse(extraHandler(interpreterMessageHandler.isExecuting))

      // for w/e reason, these seem not to be processed on time by the Jupyter classic UI
      // (don't know about lab, nteract seems fine, unless it just marks kernels as starting by itself)
      // These are likely published before any client subscribed to IOPub. Since protocol 5.5, clients
      // can wait for an iopub_welcome message (sent by ZeromqConnection) to know that their subscription
      // is effective, rather than relying on these.
      val initStream = {

        def sendStatus(status: Status) =
          Stream(
            Message.publish(session, Status.messageType, status).on(Channel.Publish)
          )

        val attemptInit = interpreter.init.attempt.flatMap { a =>

          for (e <- a.left)
            log.error("Error initializing interpreter", e)

          IO.fromEither(a)
        }

        sendStatus(Status.starting) ++
          sendStatus(Status.busy) ++
          Stream.exec(attemptInit) ++
          sendStatus(Status.idle)
      }

      val mainStream = {

        val requests0 = requests.interruptWhen(exitSignal0)

        // For each incoming message, an IO that processes it, and gives the response messages
        val scatterMessages: Stream[IO, Unit] =
          requests0.evalMap {
            case (channel, rawMessage) =>
              Message.parse[RawJson](rawMessage) match {
                case Left(e) =>
                  log.error(
                    s"Ignoring error decoding message${System.lineSeparator()}$rawMessage",
                    e
                  )
                  IO.unit
                case Right(parsedMessage) =>
                  val outputOpt = interpreterMessageHandler.executeHandler.handleOrLogError(
                    channel,
                    parsedMessage,
                    log
                  )
                  outputOpt match {
                    case None =>
                      // interpreter message handler passes, try with the other handlers

                      immediateHandlers.handleOrLogError(channel, parsedMessage, log) match {
                        case None =>
                          log.warn(
                            s"Ignoring unhandled message on $channel:${System.lineSeparator()}$rawMessage"
                          )
                          IO.unit

                        case Some(output) =>
                          // process these messages and send their responses back straightaway,
                          // in order on each channel, but independently of the other channels
                          val queue = channel match {
                            case Channel.Control => controlQueue
                            case Channel.Input   => inputQueue
                            case _               => otherQueue
                          }
                          queue.offer(Some(output))
                      }

                    case Some(output) =>
                      // enqueue stream that processes the incoming message, so that the main messages are
                      // still processed and answered in order
                      executeQueue.offer(Some(Some((channel, rawMessage)), output))
                  }
              }
          }

        // Put poison pill (null) at the end of executeQueue when all input messages have been scattered
        val scatterMessages0: Stream[IO, Nothing] = {
          val bracket = Stream.bracket(IO.unit) { _ =>
            executeQueue.offer(None) *>
              otherQueue.offer(None) *>
              controlQueue.offer(None) *>
              inputQueue.offer(None)
          }
          bracket.flatMap(_ => Stream.exec(scatterMessages.compile.drain))
        }

        // Responses for the main messages
        val executeReplies = Stream.repeatEval(executeQueue.take)
          .takeWhile(_.nonEmpty)
          .flatMap(s => s.map(_._2).getOrElse[Stream[IO, (Channel, RawMessage)]](Stream.empty))

        // Responses for the other messages, processed sequentially for each queue
        def queueReplies(queue: Queue[IO, Option[Stream[IO, (Channel, RawMessage)]]]) =
          Stream.repeatEval(queue.take)
            .takeWhile(_.nonEmpty)
            .flatMap(s => s.getOrElse[Stream[IO, (Channel, RawMessage)]](Stream.empty))
        val otherReplies   = queueReplies(otherQueue)
        val controlReplies = queueReplies(controlQueue)
        val inputReplies   = queueReplies(inputQueue)

        // Merge scatterMessages0 (messages scattered straightaway), executeReplies (responses of
        // execute messages, that are processed sequentially via executeQueue), and the responses of
        // the other messages (processed sequentially on each channel, but in parallel with
        // execute messages and with the messages of the other channels)
        scatterMessages0
          .merge(executeReplies)
          .merge(otherReplies)
          .merge(controlReplies)
          .merge(inputReplies)
      }

      // Put poison pill (null) at the end of backgroundMessagesQueue when all input messages have been processed
      // and answered.
      val mainStream0 = Stream.bracket(IO.unit)(_ => backgroundMessagesQueue.offer(null))
        .flatMap(_ => initStream ++ mainStream)

      // Merge responses to all incoming messages with background messages (comm messages sent by user code when it
      // is run)
      mainStream0.merge(Stream.repeatEval(backgroundMessagesQueue.take).takeWhile(_ != null))
    }
  }

  def run(
    stream: Stream[IO, (Channel, RawMessage)],
    sink: Pipe[IO, (Channel, RawMessage), Unit],
    leftoverMessages: Seq[(Channel, RawMessage)]
  ): IO[Unit] =
    sink(replies(Stream(leftoverMessages: _*) ++ stream)).compile.drain

  /** Runs the kernel on an already created connection, such as a
    * [[almond.channels.relay.RelayConnection]], and closes it once done
    */
  def runOnConnection(
    connection: Connection,
    leftoverMessages: Seq[(Channel, RawMessage)],
    lingerDuration: Duration
  ): IO[Unit] =
    for {
      _ <- connection.open
      _ <- run(
        connection.stream(),
        connection.autoCloseSink(partial = false, lingerDuration = lingerDuration),
        leftoverMessages
      )
    } yield ()

  /** @param connection
    * @param kernelId
    * @param zeromqThreads
    * @param leftoverMessages
    * @param lingerDuration
    * @param bindToRandomPorts
    *   if non-empty, bind to random ports for channels where no port is specified or the port is 0.
    *   Should contain the path to the connection file to overwrite.
    * @return
    */
  def runOnConnection(
    connection: ConnectionParameters,
    kernelId: String,
    zeromqThreads: ZeromqThreads,
    leftoverMessages: Seq[(Channel, RawMessage)],
    lingerDuration: Duration,
    bindToRandomPorts: Option[Path]
  ): IO[Unit] =
    for {
      t <- runOnConnectionAllowClose0(
        connection,
        kernelId,
        zeromqThreads,
        leftoverMessages,
        autoClose = true,
        lingerDuration = lingerDuration,
        bindToRandomPorts = bindToRandomPorts.nonEmpty,
        onBound = onBound(zeromqThreads, bindToRandomPorts, None)
      )
      (run, _) = t
      _ <- run
    } yield ()

  private def withPorts(
    params: ConnectionParameters,
    ports: Map[Option[Channel], Int]
  ): ConnectionParameters = {
    var p = params
    for (port <- ports.get(Some(Channel.Requests)))
      p = p.copy(shell_port = port)
    for (port <- ports.get(Some(Channel.Control)))
      p = p.copy(control_port = port)
    for (port <- ports.get(Some(Channel.Publish)))
      p = p.copy(iopub_port = port)
    for (port <- ports.get(Some(Channel.Input)))
      p = p.copy(stdin_port = port)
    for (port <- ports.get(None))
      p = p.copy(hb_port = port)
    p
  }

  /** Overwrites the connection file atomically, so that clients reading it at the same time never
    * see it truncated or partially written
    */
  private def overwriteConnectionFile(path: Path, params: ConnectionParameters): Unit = {
    val b       = writeToArray(JsonConnection.fromParams(params))(JsonConnection.codec)
    val dir     = path.toAbsolutePath.getParent
    val isPosix = dir.getFileSystem.supportedFileAttributeViews.contains("posix")
    // created readable by its owner only, as it contains the key, before getting the permissions
    // of the former file
    val tmp =
      if (isPosix)
        Files.createTempFile(
          dir,
          ".connection-",
          ".json",
          PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
        )
      else
        Files.createTempFile(dir, ".connection-", ".json")
    try {
      Files.write(tmp, b)
      if (isPosix && Files.exists(path))
        Files.setPosixFilePermissions(tmp, Files.getPosixFilePermissions(path))
      try Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      catch {
        case _: AtomicMoveNotSupportedException =>
          Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
      }
    }
    finally Files.deleteIfExists(tmp)
  }

  /** Actions to run once the kernel channels are bound
    *
    * @param overwriteConnectionFileOpt
    *   connection file to overwrite, if random ports were picked
    * @param registrationOpt
    *   registration service to send the connection info to (kernel startup handshake)
    */
  private def onBound(
    zeromqThreads: ZeromqThreads,
    overwriteConnectionFileOpt: Option[Path],
    registrationOpt: Option[Registration]
  ): (ConnectionParameters, Boolean) => IO[Unit] = {
    (params, pickedRandomPorts) =>
      val overwrite = overwriteConnectionFileOpt match {
        case Some(connectionFile) if pickedRandomPorts =>
          IO(overwriteConnectionFile(connectionFile, params))
        case _ =>
          IO.unit
      }
      val register = registrationOpt match {
        case Some(registration) =>
          ZeromqRegistration.sendConnectionInfo(
            zeromqThreads.context,
            registration,
            params,
            logCtx,
            maxMessageSize = zeromqThreads.maxMessageSize
          )
        case None =>
          IO.unit
      }
      overwrite.flatMap(_ => register)
  }

  private def runOnConnectionAllowClose0(
    connection: ConnectionParameters,
    kernelId: String,
    zeromqThreads: ZeromqThreads,
    leftoverMessages: Seq[(Channel, RawMessage)],
    autoClose: Boolean,
    lingerDuration: Duration,
    bindToRandomPorts: Boolean,
    onBound: (ConnectionParameters, Boolean) => IO[Unit]
  ): IO[(IO[Unit], Connection)] =
    for {
      _ <- IO {
        // Like ipykernel, warning users when traffic isn't encrypted (JEP 145). Not warning again
        // when taking over the ports of a launcher (it passes us messages), that warned already.
        val unencrypted = connection.curve_publickey.isEmpty && connection.curve_secretkey.isEmpty
        if (unencrypted && connection.transport == "tcp" && leftoverMessages.isEmpty)
          log.warn(
            "Kernel is running over TCP without encryption. All traffic, including code, " +
              "outputs, and any secrets they contain, is readable by other processes on this " +
              "machine. Use the IPC transport, or start the kernel through a manager that " +
              "provisions CurveZMQ keys."
          )
      }
      c <- connection.channels(
        bind = true,
        zeromqThreads,
        lingerPeriod = Some(5.minutes),
        logCtx = logCtx,
        identityOpt = Some(kernelId),
        bindToRandomPorts = bindToRandomPorts,
        kernelSessionOpt = Some(session)
      )
    } yield {
      val run0 =
        for {
          ports <- c.open
          _ <- {
            assert(bindToRandomPorts || ports.isEmpty)
            onBound(withPorts(connection, ports), ports.nonEmpty)
          }
          // When taking over ports from a launcher, clients have to re-connect to us. We wait for
          // them before replying to the messages the launcher left us, else replies could get lost.
          // This can take a while on macOS, where clients get no response to their connection
          // attempts in the meantime, and retry with exponential backoff.
          _ <- {
            if (zeromqThreads.reusePort && leftoverMessages.nonEmpty)
              IO {
                log.debug("Waiting for clients to re-connect")
                System.nanoTime()
              }.flatMap { start =>
                c.awaitClients(clientsReconnectionTimeout).flatMap { connected =>
                  IO {
                    if (connected)
                      log.debug(
                        s"Clients re-connected after ${(System.nanoTime() - start) / 1000000L} ms"
                      )
                    else
                      log.warn(
                        s"Clients didn't re-connect within $clientsReconnectionTimeout, " +
                          "replies to their pending messages may get lost"
                      )
                  }
                }
              }
            else
              IO.unit
          }
          _ <- run(
            c.stream(),
            // If not closing automatically, the caller closes the connection itself, once
            // done with it (the launcher keeps using it to relay messages to the actual kernel)
            if (autoClose) c.autoCloseSink(partial = false, lingerDuration = lingerDuration)
            else c.sink,
            leftoverMessages
          )
        } yield ()
      (run0, c)
    }

  private def clientsReconnectionTimeout = 30.seconds

  private def drainExecuteMessages: IO[Seq[(Channel, RawMessage)]] =
    Stream.repeatEval(executeQueue.take)
      .takeWhile(_.nonEmpty)
      .flatMap(s => Stream(s.flatMap(_._1).toSeq: _*))
      .compile
      .toVector

  /** @param connection
    * @param kernelId
    * @param zeromqThreads
    * @param leftoverMessages
    * @param autoClose
    *   whether to close the connection once the kernel is done, else the caller needs to close it
    * @param lingerDuration
    * @param bindToRandomPorts
    *   if non-empty, bind to random ports for channels where no port is specified or the port is 0.
    *   Should contain the path to the connection file to overwrite.
    * @return
    */
  def runOnConnectionAllowClose(
    connection: ConnectionParameters,
    kernelId: String,
    zeromqThreads: ZeromqThreads,
    leftoverMessages: Seq[(Channel, RawMessage)],
    autoClose: Boolean,
    lingerDuration: Duration,
    bindToRandomPorts: Option[Path]
  ): IO[(IO[Seq[(Channel, RawMessage)]], Connection)] =
    runOnConnectionAllowClose(
      connection,
      kernelId,
      zeromqThreads,
      leftoverMessages,
      autoClose,
      lingerDuration,
      bindToRandomPorts,
      None
    )

  /** @param registrationOpt
    *   if non-empty, send the connection info (actual ports) to that registration service once the
    *   channels are bound (kernel startup handshake)
    */
  def runOnConnectionAllowClose(
    connection: ConnectionParameters,
    kernelId: String,
    zeromqThreads: ZeromqThreads,
    leftoverMessages: Seq[(Channel, RawMessage)],
    autoClose: Boolean,
    lingerDuration: Duration,
    bindToRandomPorts: Option[Path],
    registrationOpt: Option[Registration]
  ): IO[(IO[Seq[(Channel, RawMessage)]], Connection)] =
    runOnConnectionAllowClose1(
      connection,
      kernelId,
      zeromqThreads,
      leftoverMessages,
      autoClose,
      lingerDuration,
      bindToRandomPorts = bindToRandomPorts.nonEmpty,
      onBound = onBound(zeromqThreads, bindToRandomPorts, registrationOpt)
    )

  private def runOnConnectionAllowClose1(
    connection: ConnectionParameters,
    kernelId: String,
    zeromqThreads: ZeromqThreads,
    leftoverMessages: Seq[(Channel, RawMessage)],
    autoClose: Boolean,
    lingerDuration: Duration,
    bindToRandomPorts: Boolean,
    onBound: (ConnectionParameters, Boolean) => IO[Unit]
  ): IO[(IO[Seq[(Channel, RawMessage)]], Connection)] =
    runOnConnectionAllowClose0(
      connection,
      kernelId,
      zeromqThreads,
      leftoverMessages,
      autoClose,
      lingerDuration,
      bindToRandomPorts = bindToRandomPorts,
      onBound = onBound
    ).map {
      case (run, conn) =>
        val run0 = run.attempt.flatMap {
          case Left(e: CloseExecutionException) =>
            drainExecuteMessages.map { messages =>
              e.messages ++ messages
            }
          case Left(e) =>
            IO.raiseError(e)
          case Right(()) =>
            IO.pure(Nil)
        }
        (run0, conn)
    }

  /** @param connectionPath
    * @param kernelId
    * @param zeromqThreads
    * @param leftoverMessages
    * @param autoClose
    *   whether to close the connection once the kernel is done, else the caller needs to close it
    * @param lingerDuration
    * @param bindToRandomPorts
    *   if non-empty, bind to random ports for channels where no port is specified or the port is 0.
    *   Should contain the path to the connection file to overwrite.
    * @return
    */
  def runOnConnectionFileAllowClose(
    connectionPath: Path,
    kernelId: String,
    zeromqThreads: ZeromqThreads,
    leftoverMessages: Seq[(Channel, RawMessage)],
    autoClose: Boolean,
    lingerDuration: Duration,
    bindToRandomPorts: Option[Path]
  ): IO[(IO[Seq[(Channel, RawMessage)]], Connection)] =
    runOnConnectionFileAllowClose(
      connectionPath,
      kernelId,
      zeromqThreads,
      leftoverMessages,
      autoClose,
      lingerDuration,
      bindToRandomPorts,
      None
    )

  /** @param connectionPath
    *   path to a connection file, or to a registration file (kernel startup handshake). In the
    *   latter case, channels are bound to random ports, that are then sent to the registration
    *   service, and `bindToRandomPorts` is ignored.
    * @param registrationOpt
    *   if non-empty, `connectionPath` must be a connection file, and the connection info (actual
    *   ports) is sent to that registration service once the channels are bound
    */
  def runOnConnectionFileAllowClose(
    connectionPath: Path,
    kernelId: String,
    zeromqThreads: ZeromqThreads,
    leftoverMessages: Seq[(Channel, RawMessage)],
    autoClose: Boolean,
    lingerDuration: Duration,
    bindToRandomPorts: Option[Path],
    registrationOpt: Option[Registration]
  ): IO[(IO[Seq[(Channel, RawMessage)]], Connection)] =
    for {
      _ <- {
        if (Files.exists(connectionPath))
          IO.unit
        else
          IO.raiseError(new Exception(s"Connection file $connectionPath not found"))
      }
      _ <- {
        if (Files.isRegularFile(connectionPath))
          IO.unit
        else
          IO.raiseError(new Exception(s"Connection file $connectionPath not a regular file"))
      }
      registrationFromFileOpt <-
        if (registrationOpt.isEmpty) Registration.fromPathIfRegistration(connectionPath)
        else IO.pure(None)
      value <- registrationFromFileOpt match {
        case Some(registration) =>
          // Not overwriting the registration file, the actual ports are sent to the registration
          // service instead
          runOnConnectionAllowClose1(
            registration.connectionParameters,
            kernelId,
            zeromqThreads,
            leftoverMessages,
            autoClose,
            lingerDuration,
            bindToRandomPorts = true,
            onBound = onBound(zeromqThreads, None, Some(registration))
          )
        case None =>
          JsonConnection.fromPath(connectionPath).flatMap { connection =>
            runOnConnectionAllowClose(
              connection.connectionParameters,
              kernelId,
              zeromqThreads,
              leftoverMessages,
              autoClose,
              lingerDuration,
              bindToRandomPorts = bindToRandomPorts,
              registrationOpt = registrationOpt
            )
          }
      }
    } yield value

  /** @param connectionPath
    * @param kernelId
    * @param zeromqThreads
    * @param leftoverMessages
    * @param autoClose
    *   whether to close the connection once the kernel is done, else the caller needs to close it
    * @param lingerDuration
    * @param bindToRandomPorts
    *   if non-empty, bind to random ports for channels where no port is specified or the port is 0.
    *   Should contain the path to the connection file to overwrite.
    * @return
    */
  def runOnConnectionFile(
    connectionPath: Path,
    kernelId: String,
    zeromqThreads: ZeromqThreads,
    leftoverMessages: Seq[(Channel, RawMessage)],
    autoClose: Boolean,
    lingerDuration: Duration,
    bindToRandomPorts: Option[Path]
  ): IO[Unit] =
    for {
      t <- runOnConnectionFileAllowClose(
        connectionPath,
        kernelId,
        zeromqThreads,
        leftoverMessages,
        autoClose,
        lingerDuration,
        bindToRandomPorts = bindToRandomPorts
      )
      (run, _) = t
      _ <- run
    } yield ()

  /** @param connectionPath
    * @param kernelId
    * @param zeromqThreads
    * @param leftoverMessages
    * @param autoClose
    *   whether to close the connection once the kernel is done, else the caller needs to close it
    * @param lingerDuration
    * @param bindToRandomPorts
    *   if non-empty, bind to random ports for channels where no port is specified or the port is 0.
    *   Should contain the path to the connection file to overwrite.
    * @return
    */
  def runOnConnectionFile(
    connectionPath: String,
    kernelId: String,
    zeromqThreads: ZeromqThreads,
    leftoverMessages: Seq[(Channel, RawMessage)],
    autoClose: Boolean,
    lingerDuration: Duration,
    bindToRandomPorts: Option[Path]
  ): IO[Unit] =
    for {
      t <- runOnConnectionFileAllowClose(
        connectionPath,
        kernelId,
        zeromqThreads,
        leftoverMessages,
        autoClose,
        lingerDuration,
        bindToRandomPorts = bindToRandomPorts
      )
      (run, _) = t
      _ <- run
    } yield ()

  /** @param connectionPath
    * @param kernelId
    * @param zeromqThreads
    * @param leftoverMessages
    * @param autoClose
    *   whether to close the connection once the kernel is done, else the caller needs to close it
    * @param lingerDuration
    * @param bindToRandomPorts
    *   if non-empty, bind to random ports for channels where no port is specified or the port is 0.
    *   Should contain the path to the connection file to overwrite.
    * @return
    */
  def runOnConnectionFileAllowClose(
    connectionPath: String,
    kernelId: String,
    zeromqThreads: ZeromqThreads,
    leftoverMessages: Seq[(Channel, RawMessage)],
    autoClose: Boolean,
    lingerDuration: Duration,
    bindToRandomPorts: Option[Path]
  ): IO[(IO[Seq[(Channel, RawMessage)]], Connection)] =
    runOnConnectionFileAllowClose(
      Paths.get(connectionPath),
      kernelId,
      zeromqThreads,
      leftoverMessages,
      autoClose,
      lingerDuration,
      bindToRandomPorts = bindToRandomPorts
    )

}

object Kernel {

  /** @param extraHandler
    *   handler for messages not handled by the kernel itself, given whether a cell is running.
    *   Handlers shouldn't publish busy / idle statuses while a cell is running, which would wrongly
    *   report the kernel as idle.
    */
  def create(
    interpreter: Interpreter,
    interpreterEc: ExecutionContext,
    kernelThreads: KernelThreads,
    cancellableEc: ExecutionContext,
    logCtx: LoggerContext,
    extraHandler: IO[Boolean] => MessageHandler,
    noExecuteInputFor: Set[String],
    session: KernelSession
  ): IO[Kernel] =
    create(
      new InterpreterToIOInterpreter(
        interpreter,
        interpreterEc,
        logCtx,
        kernelThreads.ioRuntime,
        cancellableEc
      ),
      kernelThreads,
      logCtx,
      extraHandler,
      noExecuteInputFor,
      session
    )

  def create(
    interpreter: Interpreter,
    interpreterEc: ExecutionContext,
    kernelThreads: KernelThreads,
    cancellableEc: ExecutionContext,
    logCtx: LoggerContext = LoggerContext.nop
  ): IO[Kernel] =
    create(
      interpreter,
      interpreterEc,
      kernelThreads,
      cancellableEc,
      logCtx,
      _ => MessageHandler.empty,
      Set.empty,
      KernelSession.create()
    )

  def create(
    interpreter: IOInterpreter,
    kernelThreads: KernelThreads,
    logCtx: LoggerContext,
    extraHandler: IO[Boolean] => MessageHandler,
    noExecuteInputFor: Set[String],
    session: KernelSession
  ): IO[Kernel] =
    for {
      backgroundMessagesQueue <- IO(new FastUnboundedQueue[(Channel, RawMessage)])
      executeQueue <- Queue.unbounded[IO, Option[(
        Option[(Channel, RawMessage)],
        Stream[IO, (Channel, RawMessage)]
      )]]
      otherQueue <- Queue.unbounded[IO, Option[Stream[IO, (Channel, RawMessage)]]]
      backgroundCommHandlerOpt <- IO {
        if (interpreter.supportComm)
          Some {
            val h = new DefaultCommHandler(
              backgroundMessagesQueue,
              session,
              kernelThreads.commEc,
              kernelThreads.ioRuntime
            )
            interpreter.setCommHandler(h)
            h
          }
        else
          None
      }
      inputHandler <- IO {
        new InputHandler(session, kernelThreads.futureEc, logCtx, kernelThreads.ioRuntime)
      }
    } yield Kernel(
      interpreter,
      session,
      backgroundMessagesQueue,
      executeQueue,
      otherQueue,
      backgroundCommHandlerOpt,
      inputHandler,
      kernelThreads,
      logCtx,
      extraHandler,
      noExecuteInputFor
    )

}
