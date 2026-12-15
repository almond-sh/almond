package almond.channels.zeromq

import java.net.URI
import java.nio.channels.{
  CancelledKeyException,
  ClosedByInterruptException,
  ClosedChannelException,
  ClosedSelectorException,
  SelectionKey,
  Selector
}
import java.nio.ByteBuffer
import java.nio.charset.{CharacterCodingException, CodingErrorAction}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

import almond.channels._
import almond.interpreter.KernelSession
import almond.logger.LoggerContext
import almond.protocol.IopubWelcome
import cats.Parallel
import cats.effect.IO
import cats.syntax.apply._
import com.github.plokhotnyuk.jsoniter_scala.core.writeToArray
import org.zeromq.{SocketType, ZMQ, ZMQException}
import zmq.ZError

import scala.concurrent.Promise
import scala.concurrent.duration.{Deadline, Duration, DurationInt, FiniteDuration}
import scala.util.control.NonFatal

final class ZeromqConnection(
  params: ConnectionParameters,
  bind: Boolean,
  identityOpt: Option[String],
  threads: ZeromqThreads,
  lingerPeriod: Option[Duration],
  logCtx: LoggerContext,
  bindToRandomPorts: Boolean,
  kernelSessionOpt: Option[KernelSession]
) extends Connection {

  import ZeromqConnection._

  def this(
    params: ConnectionParameters,
    bind: Boolean,
    identityOpt: Option[String],
    threads: ZeromqThreads,
    lingerPeriod: Option[Duration],
    logCtx: LoggerContext,
    bindToRandomPorts: Boolean
  ) = this(
    params,
    bind,
    identityOpt,
    threads,
    lingerPeriod,
    logCtx,
    bindToRandomPorts,
    kernelSessionOpt = None
  )

  private val log = logCtx(getClass)

  // CurveZMQ transport encryption (JEP 145), if the connection file has keys
  private val curveKeysOpt: Option[CurveKeys] =
    params.curveKeys match {
      case Left(err)      => throw new InvalidCurveKeysException(err)
      case Right(keysOpt) => keysOpt
    }

  if (bind && curveKeysOpt.nonEmpty)
    log.debug("Using CurveZMQ transport encryption")

  private def routerDealer =
    if (bind) SocketType.ROUTER
    else SocketType.DEALER
  // XPUB rather than PUB since protocol 5.5, so that we get notified of subscriptions
  // and can send iopub_welcome messages
  private def pubSub =
    if (bind) SocketType.XPUB
    else SocketType.SUB
  private def repReq =
    if (bind) SocketType.REP
    else SocketType.REQ

  private val requests0 = ZeromqSocket(
    threads.channelEces(Channel.Requests),
    routerDealer,
    bind,
    params.uri(Channel.Requests),
    identityOpt.map(_.getBytes(UTF_8)),
    None,
    threads.context,
    params.key,
    params.signature_scheme.getOrElse(defaultSignatureScheme),
    lingerPeriod,
    logCtx,
    bindToRandomPort = bindToRandomPorts,
    maxMessageSize = threads.maxMessageSize,
    curveKeys = curveKeysOpt
  )

  private val control0 = ZeromqSocket(
    threads.channelEces(Channel.Control),
    routerDealer,
    bind,
    params.uri(Channel.Control),
    identityOpt.map(_.getBytes(UTF_8)),
    None,
    threads.context,
    params.key,
    params.signature_scheme.getOrElse(defaultSignatureScheme),
    lingerPeriod,
    logCtx,
    bindToRandomPort = bindToRandomPorts,
    maxMessageSize = threads.maxMessageSize,
    curveKeys = curveKeysOpt
  )

  private val publish0 = ZeromqSocket(
    threads.channelEces(Channel.Publish),
    pubSub,
    bind,
    params.uri(Channel.Publish),
    None,
    Some(Array.emptyByteArray),
    threads.context,
    params.key,
    params.signature_scheme.getOrElse(defaultSignatureScheme),
    lingerPeriod,
    logCtx,
    bindToRandomPort = bindToRandomPorts,
    maxMessageSize = threads.maxMessageSize,
    curveKeys = curveKeysOpt
  )

  private val stdin0 = ZeromqSocket(
    threads.channelEces(Channel.Input),
    routerDealer,
    bind,
    params.uri(Channel.Input),
    identityOpt.map(_.getBytes(UTF_8)),
    None,
    threads.context,
    params.key,
    params.signature_scheme.getOrElse(defaultSignatureScheme),
    lingerPeriod,
    logCtx,
    bindToRandomPort = bindToRandomPorts,
    maxMessageSize = threads.maxMessageSize,
    curveKeys = curveKeysOpt
  )

  if (bind && threads.reusePort)
    for (socket <- Seq(requests0, control0, publish0, stdin0))
      socket.channel.setSelectorChooser(ReusePort.selectorChooser)

  // URI to bind the heartbeat socket to, without port, if we pick a random port for it
  private val heartBeatRandomPortUriOpt = {
    lazy val parsedUri = new URI(params.heartbeatUri)
    if (bind && bindToRandomPorts && parsedUri.getPort <= 0)
      Some(ZeromqSocketImpl.removePort(parsedUri).toASCIIString)
    else
      None
  }
  // completed by the heartbeat thread once its socket is bound (with the port it picked, if any),
  // or failed if it couldn't be bound, so that open can wait for it and report errors
  private val heartBeatBound = Promise[Option[Int]]()
  private val heartBeatThreadOpt: Option[Thread] =
    if (bind)
      Some(
        new Thread(s"ZeroMQ-HeartBeat") {
          setDaemon(true)
          override def run(): Unit = {

            val ignoreExceptions: PartialFunction[Throwable, Unit] = {
              case ex: ZMQException if ex.getErrorCode == 4                                       =>
              case ex: ZError.IOException if ex.getCause.isInstanceOf[ClosedByInterruptException] =>
              case _: ClosedByInterruptException                                                  =>
            }

            var heartbeat: ZMQ.Socket = null

            try {
              heartbeat = threads.context.socket(repReq)

              heartbeat.setLinger(1000)
              for (keys <- curveKeysOpt)
                keys.setupServer(heartbeat)
              if (threads.reusePort)
                heartbeat.setSelectorChooser(ReusePort.selectorChooser)
              for (size <- threads.maxMessageSize)
                heartbeat.setMaxMsgSize(size)
              val portOpt = heartBeatRandomPortUriOpt match {
                case Some(uri0) =>
                  Some(ZeromqSocketImpl.bindToRandomPort(heartbeat, uri0))
                case None =>
                  if (!heartbeat.bind(params.heartbeatUri))
                    throw new Exception(s"Cannot bind heartbeat channel ${params.heartbeatUri}")
                  None
              }
              heartBeatBound.success(portOpt)

              while (true) {
                val msg = heartbeat.recv()
                heartbeat.send(msg) // FIXME Ignoring return value, that indicates success or not
              }
            }
            catch {
              // errors happening before the socket is bound are reported to open
              case NonFatal(e) if heartBeatBound.tryFailure(e) =>
              case e if ignoreExceptions.isDefinedAt(e)        =>
            }
            finally {
              heartBeatBound.tryFailure(
                new Exception(s"Heartbeat thread exited before binding ${params.heartbeatUri}")
              )
              if (heartbeat != null)
                try heartbeat.close()
                catch ignoreExceptions
            }
          }
        }
      )
    else
      None

  private def channelSocket0(channel: Channel): ZeromqSocket =
    channel match {
      case Channel.Requests => requests0
      case Channel.Control  => control0
      case Channel.Publish  => publish0
      case Channel.Input    => stdin0
    }

  // session of the iopub_welcome messages we send - the kernel one if we know it, so that
  // these messages have the same session as all the other kernel messages
  private lazy val welcomeSession =
    kernelSessionOpt.getOrElse(KernelSession.create(None, Some("kernel")))

  private def welcomeMessage(subscription: Seq[Byte]): Option[Message] = {
    val decoder = UTF_8
      .newDecoder()
      .onMalformedInput(CodingErrorAction.REPORT)
      .onUnmappableCharacter(CodingErrorAction.REPORT)
    val subscriptionStrOpt =
      try Some(decoder.decode(ByteBuffer.wrap(subscription.toArray)).toString)
      catch {
        case _: CharacterCodingException =>
          None
      }
    subscriptionStrOpt.map { subscriptionStr =>
      val msgType = IopubWelcome.messageType.messageType
      val header  = welcomeSession.header(IopubWelcome.messageType)
      Message(
        // the topic must match the subscription for the subscriber to get the message
        idents = Seq(if (subscription.isEmpty) msgType.getBytes(UTF_8).toSeq else subscription),
        header = writeToArray(header),
        // no parent header for iopub_welcome
        parentHeader = "{}".getBytes(UTF_8),
        metadata = "{}".getBytes(UTF_8),
        content = writeToArray(IopubWelcome(subscriptionStr))
      )
    }
  }

  // When binding ports taken over from a launcher (with SO_REUSEPORT), clients that were
  // connected to the launcher have to re-connect to us. These get completed once a client
  // subscribed to iopub, and once one connected to shell, so that awaitClients can wait for that.
  private val iopubSubscribed = Promise[Unit]()
  private val shellConnected  = Promise[Unit]()

  private val monitorShell               = bind && threads.reusePort
  private val shellMonitorStarted        = new AtomicBoolean(false)
  @volatile private var stopShellMonitor = false

  /** Starts monitoring the shell socket, so that we know when a client connects to it
    *
    * Must be called before the shell socket is bound.
    */
  private def startShellMonitor: IO[Unit] =
    IO {
      if (monitorShell && shellMonitorStarted.compareAndSet(false, true)) {
        val addr = s"inproc://almond-shell-monitor-${UUID.randomUUID()}"
        // JeroMQ 0.5.4 doesn't emit HANDSHAKE_SUCCEEDED events, so we rely on HANDSHAKE_PROTOCOL
        // ones, sent once the ZeroMQ greetings are exchanged
        if (requests0.channel.monitor(addr, ZMQ.EVENT_HANDSHAKE_PROTOCOL)) {
          val reader = threads.context.socket(SocketType.PAIR)
          reader.setReceiveTimeOut(200)
          reader.connect(addr)
          val thread = new Thread("ZeroMQ-shell-monitor") {
            setDaemon(true)
            override def run(): Unit =
              try {
                var done = false
                while (!done && !stopShellMonitor) {
                  val event = ZMQ.Event.recv(reader)
                  if (event != null) {
                    log.debug(s"Client connected to shell on ${event.getAddress}")
                    shellConnected.trySuccess(())
                    done = true
                  }
                  else if (reader.errno() == ZMQ.Error.ETERM.getCode)
                    done = true
                }
              }
              catch {
                case e: Throwable =>
                  log.warn("Error monitoring shell socket", e)
              }
              finally {
                // JeroMQ sends monitoring events in blocking mode, so we stop monitoring before we
                // stop reading events
                try requests0.channel.monitor(null, 0)
                catch {
                  case _: Throwable =>
                }
                try reader.close()
                catch {
                  case _: Throwable =>
                }
                shellConnected.trySuccess(())
              }
          }
          thread.start()
        }
        else {
          log.warn(s"Cannot monitor shell socket (error ${requests0.channel.errno()})")
          shellConnected.trySuccess(())
        }
        ()
      }
    }.evalOn(threads.channelEces(Channel.Requests))

  /** Waits for a client to connect to the shell channel, and for one to subscribe to the iopub
    * channel
    *
    * This is meant to be used when taking over ports from a launcher (see
    * [[ZeromqThreads.reusePort]]), before sending replies to the messages it left us: clients
    * connected to the launcher have to re-connect to us first, or those replies would get lost.
    *
    * This handles subscriptions to the iopub channel itself, so it should be called before reading
    * messages from this connection.
    *
    * @return
    *   whether the clients connected before the timeout (always false when not binding with
    *   SO_REUSEPORT)
    */
  def awaitClients(timeout: FiniteDuration): IO[Boolean] =
    if (!monitorShell) IO.pure(false)
    else
      IO.defer {
        val deadline = timeout.fromNow

        def iopub: IO[Boolean] =
          IO.defer {
            if (iopubSubscribed.isCompleted) IO.pure(true)
            else if (deadline.isOverdue()) IO.pure(false)
            else
              // subscription events are handled by tryRead
              tryRead(Seq(Channel.Publish), deadline.timeLeft).flatMap {
                case Some(Left(())) => IO.pure(false) // connection closed
                case _              => iopub
              }
          }

        // Polling rather than using IO.fromFuture, as the IO of the latter can't be cancelled
        // when timing out
        def shell: IO[Boolean] =
          IO.defer {
            if (shellConnected.isCompleted) IO.pure(true)
            else if (deadline.isOverdue()) IO.pure(false)
            else IO.sleep(deadline.timeLeft.min(20.millis)).flatMap(_ => shell)
          }

        for {
          iopubOk <- iopub
          shellOk <- shell
          // The handshake event we get on shell is sent a round-trip before the shell socket
          // knows the identity of the client, which it needs to route replies to it. Giving it
          // a bit of time to get it.
          _ <- if (shellOk) IO.sleep(100.millis) else IO.unit
        } yield iopubOk && shellOk
      }

  private def handleSubscriptionEvent(eventOpt: Option[ZeromqSocket.SubscriptionEvent]): IO[Unit] =
    eventOpt match {
      case Some(event) if event.subscribe =>
        iopubSubscribed.trySuccess(())
        welcomeMessage(event.topic) match {
          case Some(msg) =>
            IO(log.debug(s"Sending iopub_welcome on $actualParams")) *> publish0.send(msg)
          case None =>
            IO(log.warn("Ignoring subscription with non-UTF-8 topic"))
        }
      case _ =>
        IO.unit
    }

  private val readAndHandleSubscriptionEvent: IO[Unit] =
    publish0.readSubscriptionEvent.flatMap(handleSubscriptionEvent)

  /** Selector for a set of channels that are polled together
    *
    * Each set of channels gets its own selector, so that polling some channels doesn't hold up
    * polling the others (see [[Connection.stream]], that polls each channel on its own).
    */
  private final class Poller(val channels: Set[Channel]) {
    val selector: Selector = Selector.open()
    try
      for (channel <- channels)
        channelSocket0(channel).fd.register(selector, SelectionKey.OP_READ)
    catch {
      case e: Throwable =>
        selector.close()
        throw e
    }
  }

  // None if the connection isn't opened, or got closed. Only updated while holding the lock of
  // this connection.
  @volatile private var pollersOpt     = Option.empty[Map[Set[Channel], Poller]]
  @volatile private var requestsPoller = null: Poller
  @volatile private var controlPoller  = null: Poller
  @volatile private var publishPoller  = null: Poller
  @volatile private var stdinPoller    = null: Poller
  private var actualParams             = params

  private def pollerFor(channels: Set[Channel]): Option[Poller] =
    synchronized {
      pollersOpt.map { pollers =>
        pollers.getOrElse(
          channels, {
            val poller = new Poller(channels)
            pollersOpt = Some(pollers + (channels -> poller))
            poller
          }
        )
      }
    }

  private def pollerForSingle(channel: Channel): Option[Poller] = {
    val cached = channel match {
      case Channel.Requests => requestsPoller
      case Channel.Control  => controlPoller
      case Channel.Publish  => publishPoller
      case Channel.Input    => stdinPoller
    }
    if (cached != null) Some(cached)
    else
      synchronized {
        val pollerOpt = pollerFor(Set(channel))
        for (poller <- pollerOpt)
          channel match {
            case Channel.Requests => requestsPoller = poller
            case Channel.Control  => controlPoller = poller
            case Channel.Publish  => publishPoller = poller
            case Channel.Input    => stdinPoller = poller
          }
        pollerOpt
      }
  }

  val open: IO[Map[Option[Channel], Int]] = {

    val log0 = IO(log.debug(s"Opening channels for $params"))

    val channels = Seq[(Channel, ZeromqSocket)](
      Channel.Requests -> requests0,
      Channel.Control  -> control0,
      Channel.Publish  -> publish0,
      Channel.Input    -> stdin0
    )

    val t = channels.foldLeft(IO.pure(Map.empty[Option[Channel], Int])) {
      case (acc, (channel, socket)) =>
        for {
          map     <- acc
          portOpt <- socket.open
        } yield map ++ portOpt.map((Some(channel), _)).toSeq
    }

    val other = IO {
      synchronized {
        for (thread <- heartBeatThreadOpt if thread.getState == Thread.State.NEW)
          thread.start()
        if (pollersOpt.isEmpty)
          pollersOpt = Some(Map.empty)
      }
    }.evalOn(threads.selectorOpenCloseEces)

    // waits for the heartbeat socket to be bound, and gets its port if it was picked randomly
    val maybeHeartBeatPort =
      if (heartBeatThreadOpt.isEmpty) IO.pure(Nil)
      else
        IO.fromFuture(IO.pure(heartBeatBound.future))
          .map(portOpt => portOpt.toSeq.map(port => None -> port))

    for {
      _          <- log0
      _          <- startShellMonitor
      ports      <- t
      _          <- other
      extraPorts <- maybeHeartBeatPort
    } yield {
      val ports0 = ports ++ extraPorts
      actualParams = actualParams.copy(
        stdin_port = ports0.getOrElse(Some(Channel.Input), actualParams.stdin_port),
        control_port = ports0.getOrElse(Some(Channel.Control), actualParams.control_port),
        hb_port = ports0.getOrElse(None, actualParams.hb_port),
        shell_port = ports0.getOrElse(Some(Channel.Requests), actualParams.shell_port),
        iopub_port = ports0.getOrElse(Some(Channel.Publish), actualParams.iopub_port)
      )
      ports0
    }
  }

  private def wakeUpPollers(channel: Channel): Unit =
    for {
      pollers <- pollersOpt
      poller  <- pollers.valuesIterator
      if poller.channels(channel)
    }
      poller.selector.wakeup()

  def send(channel: Channel, message: Message): IO[Unit] = {
    // Sending processes the commands pending for the socket, possibly consuming the one that
    // made its file descriptor readable, and that tryRead might be waiting for. So we wake
    // tryRead up if input is pending after sending.
    val sendAndMaybeWakeUpPolling = channelSocket0(channel).sendAndCheckInput(message).map {
      pendingInput =>
        if (pendingInput)
          wakeUpPollers(channel)
    }

    if (log.underlying.debugEnabled)
      IO(log.debug(s"Sending message on $actualParams from $channel")) *> sendAndMaybeWakeUpPolling
    else
      sendAndMaybeWakeUpPolling
  }

  /** Waits for the file descriptors of the sockets of poller to be readable, for at most timeout */
  private def waitForCommands(poller: Poller, timeout: Duration): Unit =
    // selected-key sets aren't thread-safe
    poller.synchronized {
      val selector = poller.selector
      timeout match {
        case d: FiniteDuration if d <= Duration.Zero => selector.selectNow()
        case d: FiniteDuration                       => selector.select(math.max(1L, d.toMillis))
        case _                                       => selector.select()
      }
      selector.selectedKeys().clear()
    }

  private val closedReadErrors
    : PartialFunction[Throwable, Option[Either[Unit, (Channel, Message)]]] = {
    case _: ClosedSelectorException                                               => Some(Left(()))
    case _: ClosedChannelException                                                => Some(Left(()))
    case e: ZError.IOException if e.getCause.isInstanceOf[ClosedChannelException] => Some(Left(()))
    // keys get cancelled when sockets get closed
    case _: CancelledKeyException => Some(Left(()))
  }

  private def tryReadSingle(
    channel: Channel,
    impl: ZeromqSocketImpl,
    pollingDelay: Duration
  ): IO[Option[Either[Unit, (Channel, Message)]]] = {
    def waitForDeadline(
      poller: Poller,
      deadlineOpt: Option[Deadline]
    )(
      retry: => IO[Option[Either[Unit, (Channel, Message)]]]
    ): IO[Option[Either[Unit, (Channel, Message)]]] = {
      val timeLeft = deadlineOpt.fold[Duration](Duration.Inf)(_.timeLeft)
      if (timeLeft <= Duration.Zero) IO.pure(None)
      else IO.blocking(waitForCommands(poller, timeLeft)) *> retry
    }

    def loopMessage(
      poller: Poller,
      deadlineOpt: Option[Deadline]
    ): IO[Option[Either[Unit, (Channel, Message)]]] =
      impl.readIfPending.flatMap {
        case Some(Some(msg)) => IO.pure(Some(Right((channel, msg))))
        case Some(None)      => IO.pure(None)
        case None => waitForDeadline(poller, deadlineOpt)(loopMessage(poller, deadlineOpt))
      }

    def loopSubscription(
      poller: Poller,
      deadlineOpt: Option[Deadline]
    ): IO[Option[Either[Unit, (Channel, Message)]]] =
      impl.readSubscriptionEventIfPending.flatMap {
        case Some(eventOpt) =>
          handleSubscriptionEvent(eventOpt).as(Option.empty[Either[Unit, (Channel, Message)]])
        case None =>
          waitForDeadline(poller, deadlineOpt)(loopSubscription(poller, deadlineOpt))
      }

    IO.defer {
      pollerForSingle(channel) match {
        case None =>
          log.debug("Connection not opened")
          IO.pure(Some(Left(())))
        case Some(poller) =>
          val deadlineOpt = pollingDelay match {
            case d: FiniteDuration => Some(d.fromNow)
            case _                 => None
          }
          if (channel == Channel.Publish && bind)
            loopSubscription(poller, deadlineOpt)
          else
            loopMessage(poller, deadlineOpt)
      }
    }.recover(closedReadErrors)
  }

  def tryRead(
    channels: Seq[Channel],
    pollingDelay: Duration
  ): IO[Option[Either[Unit, (Channel, Message)]]] = {

    // Fast path for single-channel reads (used by Connection.stream): avoids Set allocation,
    // poller map synchronization, Parallel.parTraverse fiber overhead, and merges hasPendingInput
    // + read into a single evalOn(ec) hop.
    if (channels.size == 1) {
      val channel = channels.head
      channelSocket0(channel) match {
        case impl: ZeromqSocketImpl =>
          return tryReadSingle(channel, impl, pollingDelay)
        case _ =>
      }
    }

    // log.debug(s"Trying to read on $actualParams from $channels") // un-comment if you're, like, really debugging hard

    // We don't use ZMQ.poll here, as it makes the sockets process their pending commands, while
    // JeroMQ sockets aren't thread-safe, and other threads use them to send messages (see
    // https://github.com/almond-sh/almond/issues/549). Instead, we wait for the socket file
    // descriptors to be readable on a blocking thread, and check for input on the thread of
    // each socket.

    val sockets = channels.toList.map(channel => (channel, channelSocket0(channel)))

    // checking all sockets, so that they all process their pending commands, and their file
    // descriptors don't stay readable
    val readableChannel: IO[Option[Channel]] =
      Parallel.parTraverse(sockets) {
        case (channel, socket) =>
          socket.hasPendingInput.map((channel, _))
      }.map(_.collectFirst { case (channel, true) => channel })

    // file descriptors can also become readable because of commands not related to input
    // (new peers, …), so we keep waiting until the deadline if no input is pending
    def waitForInput(poller: Poller, deadlineOpt: Option[Deadline]): IO[Option[Channel]] =
      readableChannel.flatMap {
        case None =>
          val timeLeft = deadlineOpt.fold[Duration](Duration.Inf)(_.timeLeft)
          if (timeLeft <= Duration.Zero) IO.pure(None)
          else
            IO.blocking(waitForCommands(poller, timeLeft)) *>
              waitForInput(poller, deadlineOpt)
        case readableOpt =>
          IO.pure(readableOpt)
      }

    val closed: PartialFunction[Throwable, Either[Unit, Option[Channel]]] = {
      case _: ClosedSelectorException                                               => Left(())
      case _: ClosedChannelException                                                => Left(())
      case e: ZError.IOException if e.getCause.isInstanceOf[ClosedChannelException] => Left(())
      // keys get cancelled when sockets get closed
      case _: CancelledKeyException => Left(())
    }

    IO(pollerFor(channels.toSet))
      .flatMap {
        case None =>
          IO(log.debug("Connection not opened")).as(Left(()))
        case Some(poller) =>
          val deadlineOpt = pollingDelay match {
            case d: FiniteDuration => Some(d.fromNow)
            case _                 => None
          }
          waitForInput(poller, deadlineOpt).map(Right(_))
      }
      .recover(closed)
      .flatMap {
        case Left(()) =>
          IO.pure(Some(Left(())))
        case Right(None) =>
          IO.pure(None)
        case Right(Some(Channel.Publish)) if bind =>
          // the only things we can read on our XPUB socket are subscription events
          readAndHandleSubscriptionEvent.as(Option.empty[Either[Unit, (Channel, Message)]])
        case Right(Some(channel)) =>
          channelSocket0(channel)
            .read
            .map(_.map(msg => Right((channel, msg))))
      }
  }

  def close(partial: Boolean, lingerDuration: Duration): IO[Unit] = {

    val log0 = IO(log.debug(s"Closing channels for $actualParams"))

    val channels = List(
      requests0,
      control0,
      stdin0
    ) ::: (if (partial) Nil else List(publish0))

    val t = Parallel.parTraverse(channels)(_.close(lingerDuration))

    val other = IO {
      log.debug(s"Closing things for $actualParams" + (if (partial) " (partial)" else ""))

      if (!partial)
        heartBeatThreadOpt.foreach(_.interrupt())
      stopShellMonitor = true

      synchronized {
        for (pollers <- pollersOpt; poller <- pollers.valuesIterator)
          poller.selector.close()
        pollersOpt = None
        requestsPoller = null
        controlPoller = null
        publishPoller = null
        stdinPoller = null
      }

      log.debug(s"Closed channels for $actualParams" + (if (partial) " (partial)" else ""))
    }.evalOn(threads.selectorOpenCloseEces)

    log0 *> t *> other
  }

}

object ZeromqConnection {

  /** Thrown when the CurveZMQ keys of a connection file are invalid, or when only one of them is
    * set
    */
  final class InvalidCurveKeysException(message: String)
      extends Exception(s"Invalid CurveZMQ keys: $message")

  private def defaultSignatureScheme = "hmacsha256"

  def apply(
    connection: ConnectionParameters,
    bind: Boolean,
    identityOpt: Option[String],
    threads: ZeromqThreads,
    lingerPeriod: Option[Duration],
    logCtx: LoggerContext,
    bindToRandomPorts: Boolean,
    kernelSessionOpt: Option[KernelSession]
  ): IO[ZeromqConnection] =
    IO(
      new ZeromqConnection(
        connection,
        bind,
        identityOpt,
        threads,
        lingerPeriod,
        logCtx,
        bindToRandomPorts = bindToRandomPorts,
        kernelSessionOpt = kernelSessionOpt
      )
    ).evalOn(threads.selectorOpenCloseEces)

  def apply(
    connection: ConnectionParameters,
    bind: Boolean,
    identityOpt: Option[String],
    threads: ZeromqThreads,
    lingerPeriod: Option[Duration],
    logCtx: LoggerContext,
    bindToRandomPorts: Boolean
  ): IO[ZeromqConnection] =
    apply(
      connection,
      bind,
      identityOpt,
      threads,
      lingerPeriod,
      logCtx,
      bindToRandomPorts = bindToRandomPorts,
      kernelSessionOpt = None
    )

}
