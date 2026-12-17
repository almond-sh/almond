package almond.channels.zeromq

import java.nio.charset.StandardCharsets.UTF_8

import almond.channels.{CurveKeys, Message}
import almond.logger.LoggerContext
import almond.util.Secret
import cats.effect.IO
import cats.syntax.apply._
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.zeromq.{SocketType, ZMQ}

import java.net.URI
import java.nio.channels.{ClosedChannelException, SelectableChannel}
import java.security.MessageDigest

import scala.concurrent.ExecutionContext
import scala.concurrent.duration.{Duration, FiniteDuration}
import scala.util.Try

final class ZeromqSocketImpl(
  ec: ExecutionContext,
  socketType: SocketType,
  bind: Boolean,
  uri: String,
  identityOpt: Option[Array[Byte]],
  subscribeOpt: Option[Array[Byte]],
  context: ZMQ.Context,
  key: Secret[String],
  algorithm: String,
  lingerPeriod: Option[Duration],
  logCtx: LoggerContext,
  bindToRandomPort: Boolean,
  maxMessageSize: Option[Long],
  curveKeys: Option[CurveKeys]
) extends ZeromqSocket {

  @deprecated("Use the override accepting curveKeys", "0.15.1")
  def this(
    ec: ExecutionContext,
    socketType: SocketType,
    bind: Boolean,
    uri: String,
    identityOpt: Option[Array[Byte]],
    subscribeOpt: Option[Array[Byte]],
    context: ZMQ.Context,
    key: Secret[String],
    algorithm: String,
    lingerPeriod: Option[Duration],
    logCtx: LoggerContext,
    bindToRandomPort: Boolean,
    maxMessageSize: Option[Long]
  ) = this(
    ec = ec,
    socketType = socketType,
    bind = bind,
    uri = uri,
    identityOpt = identityOpt,
    subscribeOpt = subscribeOpt,
    context = context,
    key = key,
    algorithm = algorithm,
    lingerPeriod = lingerPeriod,
    logCtx = logCtx,
    bindToRandomPort = bindToRandomPort,
    maxMessageSize = maxMessageSize,
    curveKeys = None
  )

  @deprecated("Use the override accepting maxMessageSize", "0.15.1")
  def this(
    ec: ExecutionContext,
    socketType: SocketType,
    bind: Boolean,
    uri: String,
    identityOpt: Option[Array[Byte]],
    subscribeOpt: Option[Array[Byte]],
    context: ZMQ.Context,
    key: Secret[String],
    algorithm: String,
    lingerPeriod: Option[Duration],
    logCtx: LoggerContext,
    bindToRandomPort: Boolean
  ) = this(
    ec = ec,
    socketType = socketType,
    bind = bind,
    uri = uri,
    identityOpt = identityOpt,
    subscribeOpt = subscribeOpt,
    context = context,
    key = key,
    algorithm = algorithm,
    lingerPeriod = lingerPeriod,
    logCtx = logCtx,
    bindToRandomPort = bindToRandomPort,
    maxMessageSize = Some(ZeromqThreads.defaultMaxMessageSize),
    curveKeys = None
  )

  import ZeromqSocketImpl._

  private val log = logCtx(getClass)

  // No MAC instance when authentication is disabled (empty key), in which case the signature
  // scheme may be empty too
  private val macInstanceOpt = Some(key.value).filter(_.nonEmpty).map { key0 =>
    val algorithm0 = algorithm.filter(_ != '-')
    val mac        = Mac.getInstance(algorithm0)
    mac.init(new SecretKeySpec(key0.getBytes(UTF_8), algorithm0))
    mac
  }

  private def hmacBytes(
    header: Array[Byte],
    parentHeader: Array[Byte],
    metadata: Array[Byte],
    content: Array[Byte]
  ): Array[Byte] =
    macInstanceOpt match {
      case Some(macInstance) =>
        macInstance.update(header)
        macInstance.update(parentHeader)
        macInstance.update(metadata)
        macInstance.update(content)
        ZeromqSocketImpl.toHexBytes(macInstance.doFinal())
      case None =>
        Array.emptyByteArray
    }

  val channel = context.socket(socketType)
  for (b <- identityOpt)
    channel.setIdentity(b)
  lingerPeriod.foreach {
    case f: FiniteDuration =>
      log.debug(s"Setting linger period of $channel to $f")
      channel.setLinger(f.toMillis.toInt)
    case _ =>
      log.debug(s"Setting linger period of $channel to infinite")
      channel.setLinger(-1)
  }
  if (socketType == SocketType.ROUTER)
    channel.setRouterHandover(true)
  // Rejects incoming messages larger than that before allocating memory for them. JeroMQ allocates
  // the full size announced in a frame header upfront, so a single frame could otherwise make us
  // allocate up to 2 GB.
  for (size <- maxMessageSize)
    channel.setMaxMsgSize(size)
  // CurveZMQ transport encryption (JEP 145): sockets that bind act as CurveZMQ servers, and only
  // accept connections from clients that know their public key
  for (keys <- curveKeys)
    if (bind) keys.setupServer(channel)
    else keys.setupClient(channel)
  // We keep the default high water mark (1000 messages) of publisher sockets, like ipykernel
  // and xeus do: if a subscriber doesn't read its messages, new messages for it get dropped
  // rather than queued indefinitely in memory. And we don't enable XPUB verbose mode, so that
  // we only get notified of (and send iopub_welcome messages for) a topic the first time it's
  // subscribed to, like ipykernel.

  // JeroMQ sockets aren't thread-safe, so channel is only used from ec (that should be
  // single-threaded) from here on. Having the publish socket accessed concurrently by
  // several threads could corrupt its internal state, see
  // https://github.com/almond-sh/almond/issues/549.

  // Only reads a field of the socket, that doesn't change after its creation
  val fd: SelectableChannel = channel.getFD

  @volatile private var opened = false
  @volatile private var closed = false

  private var pickedRandomPort = Option.empty[Int]

  val open: IO[Option[Int]] = {

    def connectOrBind = IO {
      if (bind) {
        lazy val parsedUri = new URI(uri)
        if (bindToRandomPort && parsedUri.getPort <= 0) {
          val uri0 = ZeromqSocketImpl.removePort(parsedUri).toASCIIString
          val port = ZeromqSocketImpl.bindToRandomPort(channel, uri0)
          (true, Some(port))
        }
        else
          (channel.bind(uri), None)
      }
      else
        (channel.connect(uri), None)
    }.flatMap {
      case (true, portOpt) =>
        IO {
          log.debug {
            if (bind)
              s"Listening on $uri"
            else
              s"Connected to $uri"
          }
          opened = true
          pickedRandomPort = portOpt
          portOpt
        }
      case (false, _) =>
        IO.raiseError(new Exception(s"Cannot bind / connect channel $uri"))
    }

    def maybeSubscribe = subscribeOpt.filter(_ => !bind) match {
      case Some(b) =>
        def asStr = Try(new String(b, "UTF-8")).getOrElse(b.toString)
        IO {
          channel.subscribe(b)
        }.flatMap {
          case true =>
            IO {
              log.debug(s"Subscribed to $asStr on $uri")
            }
          case false =>
            IO.raiseError(
              new Exception(s"Cannot subscribe to $asStr on channel $uri")
            )
        }
      case None =>
        IO.unit
    }

    // IO.defer rather than IO, so that connecting / binding and subscribing run on ec too
    // (evalOn only applies to the IO it's called on, not to the ones it returns)
    val t = IO.defer {
      if (opened)
        IO.pure(pickedRandomPort)
      else
        for {
          portOpt <- connectOrBind
          _       <- maybeSubscribe
        } yield portOpt
    }

    delayedCondition(!closed, "Channel is closed")(
      t.evalOn(ec)
    )
  }

  private def identsAsStrings(idents: Seq[Seq[Byte]]) =
    idents.map { b =>
      Try(new String(b.toArray, UTF_8))
        .toOption
        .getOrElse("???")
    }

  def send(message: Message): IO[Unit] =
    send0(message, checkInput = false).void

  def sendAndCheckInput(message: Message): IO[Boolean] =
    send0(message, checkInput = true)

  private def send0(message: Message, checkInput: Boolean): IO[Boolean] =
    delayedCondition(!closed && opened, "Channel is not opened in send")(
      IO {

        ensureOpened()

        log.debug {
          val nl = System.lineSeparator()
          "Sending:" + nl +
            "  header: " +
            Try(new String(message.header, "UTF-8"))
              .toOption
              .getOrElse(message.header.toString) +
            nl +
            "  content: " +
            Try(new String(message.content, "UTF-8"))
              .toOption
              .getOrElse(message.content.toString) +
            nl +
            "  idents: " + identsAsStrings(message.idents)
        }

        for (c <- message.idents)
          channel.send(c.toArray, ZMQ.SNDMORE)

        channel.send(delimiterBytes, ZMQ.SNDMORE)
        channel.send(
          hmacBytes(message.header, message.parentHeader, message.metadata, message.content),
          ZMQ.SNDMORE
        )
        channel.send(message.header, ZMQ.SNDMORE)
        channel.send(message.parentHeader, ZMQ.SNDMORE)
        channel.send(message.metadata, ZMQ.SNDMORE)
        channel.send(message.content, if (message.buffers.isEmpty) 0 else ZMQ.SNDMORE)
        val lastBufferIdx = message.buffers.length - 1
        for ((buf, idx) <- message.buffers.iterator.zipWithIndex)
          channel.send(buf, if (idx == lastBufferIdx) 0 else ZMQ.SNDMORE)

        checkInput && hasPendingInput0()
      }.evalOn(ec)
    )

  private def readFrames(): Vector[Array[Byte]] = {
    val b = Vector.newBuilder[Array[Byte]]
    b += channel.recv()
    while (channel.hasReceiveMore)
      b += channel.recv()
    b.result()
  }

  private def read0(): Option[Message] =
    // Reading exactly the frames of one ZeroMQ message. ZeroMQ delivers multipart messages
    // atomically, so once its first frame is there, the following ones can be read without
    // blocking. We mustn't read past the last frame (when hasReceiveMore is false), as that
    // would block until another message arrives, and take its frames, that may come from
    // another peer, as part of this message.
    parseFramesRaw(readFrames()) match {
      case Left(err) =>
        log.warn(s"Ignoring malformed message on $uri: $err")
        None
      case Right((message, signature)) =>
        checkSignature(message, signature)
    }

  val read: IO[Option[Message]] = delayedCondition(
    !closed && opened,
    "Channel is not opened in read"
  )(
    IO(read0()).evalOn(ec)
  )

  private[zeromq] val readIfPending: IO[Option[Option[Message]]] =
    IO {
      if (hasPendingInput0()) Some(read0())
      else None
    }.evalOn(ec)

  private def checkSignature(message: Message, signature: Array[Byte]): Option[Message] = {

    // Constant-time comparison, so that response times don't leak how much of the
    // signature is correct
    def validSignature = signature != null && MessageDigest.isEqual(
      hmacBytes(message.header, message.parentHeader, message.metadata, message.content),
      signature
    )

    if (macInstanceOpt.isEmpty || validSignature) {
      log.debug {
        val nl = System.lineSeparator()
        val headerStr = Try(new String(message.header, UTF_8))
          .getOrElse(message.header.toString)
        s"Received on $uri:" + nl +
          "  header: " +
          headerStr +
          nl +
          "  content: " +
          Try(new String(message.content, "UTF-8"))
            .toOption
            .getOrElse(message.content.toString) +
          nl +
          "  idents: " + identsAsStrings(message.idents) +
          (if (message.buffers.isEmpty) ""
           else nl + "  buffers: " + message.buffers.map(_.length).mkString(", ") + " bytes")
      }
      Some(message)
    }
    else {
      // Never log the expected signature: anyone reading the logs could use it to get the
      // message they sent accepted
      val sigStr = if (signature == null) null else new String(signature, UTF_8)
      log.error(s"Invalid HMAC signature, got ${signatureForLog(sigStr)}")
      None
    }
  }

  private def readSubscriptionEvent0(): Option[ZeromqSocket.SubscriptionEvent] =
    // subscription events are single frames: 1 (subscribe) or 0 (unsubscribe), then the topic
    readFrames() match {
      case Vector(frame) if frame != null && frame.nonEmpty && (frame(0) == 0 || frame(0) == 1) =>
        val event = ZeromqSocket.SubscriptionEvent(
          subscribe = frame(0) == 1,
          topic = frame.toSeq.drop(1)
        )
        log.debug {
          val topic = Try(new String(event.topic.toArray, UTF_8)).getOrElse(event.topic.toString)
          "Received " +
            (if (event.subscribe) "subscription" else "unsubscription") +
            s" for '$topic' on $uri"
        }
        Some(event)
      case other =>
        log.warn(s"Ignoring unrecognized subscription event (${other.length} frame(s)) on $uri")
        None
    }

  val readSubscriptionEvent: IO[Option[ZeromqSocket.SubscriptionEvent]] = delayedCondition(
    !closed && opened,
    "Channel is not opened in readSubscriptionEvent"
  )(
    IO(readSubscriptionEvent0()).evalOn(ec)
  )

  private[zeromq] val readSubscriptionEventIfPending
    : IO[Option[Option[ZeromqSocket.SubscriptionEvent]]] =
    IO {
      if (hasPendingInput0()) Some(readSubscriptionEvent0())
      else None
    }.evalOn(ec)

  private def hasPendingInput0(): Boolean = {
    if (closed)
      throw new ClosedChannelException
    // getEvents returns -1 if the context is being terminated
    val events = channel.getEvents
    events >= 0 && (events & ZMQ.Poller.POLLIN) != 0
  }

  val hasPendingInput: IO[Boolean] =
    IO(hasPendingInput0()).evalOn(ec)

  def close(lingerDuration: Duration): IO[Unit] = {

    val t = IO {
      if (!closed) {
        val linger = lingerDuration match {
          case d: FiniteDuration => d.toMillis.toInt
          case _                 => -1
        }
        if (channel.getLinger != linger)
          channel.setLinger(linger)
        channel.close()
        closed = true
      }
    }

    // Not requiring the socket to be opened, so that a socket that failed to open can be closed
    t.evalOn(ec)
  }

  private def ensureOnlyOpened(): Unit = {
    if (!opened)
      throw new java.io.IOException("Channel is not opened")
  }

  private def ensureNotClosed(): Unit = {
    if (closed)
      throw new java.io.IOException("Channel is closed")
  }

  private def ensureOpened(): Unit = {
    ensureNotClosed()
    ensureOnlyOpened()
  }

}

object ZeromqSocketImpl {

  private val delimiterBytes: Array[Byte] =
    "<IDS|MSG>".getBytes(UTF_8)

  private val hexBytes: Array[Byte] =
    "0123456789abcdef".getBytes(UTF_8)

  private[zeromq] def toHexBytes(bytes: Array[Byte]): Array[Byte] = {
    val out = new Array[Byte](bytes.length * 2)
    var i   = 0
    while (i < bytes.length) {
      val b = bytes(i) & 0xff
      out(i * 2) = hexBytes(b >>> 4)
      out(i * 2 + 1) = hexBytes(b & 0x0f)
      i += 1
    }
    out
  }

  /** Parses the frames of a single ZeroMQ message
    *
    * @return
    *   the message and its signature, or an error message if the frames don't form a valid Jupyter
    *   message (idents, then "<IDS|MSG>", signature, header, parent header, metadata, content, and
    *   optional buffers)
    */
  private[zeromq] def parseFrames(
    frames: Seq[Array[Byte]]
  ): Either[String, (Message, String)] =
    parseFramesRaw(frames).map {
      case (message, signature) =>
        (message, new String(signature, UTF_8))
    }

  private[zeromq] def parseFramesRaw(
    frames: Seq[Array[Byte]]
  ): Either[String, (Message, Array[Byte])] = {
    val delimiterIdx =
      frames.indexWhere(f => f != null && java.util.Arrays.equals(f, delimiterBytes))
    if (frames.contains(null))
      Left(s"got null frame among ${frames.length} frame(s)")
    else if (delimiterIdx < 0)
      Left(s"no delimiter among ${frames.length} frame(s)")
    else {
      val afterDelimiter = frames.drop(delimiterIdx + 1)
      afterDelimiter match {
        case Seq(signature, header, parentHeader, metadata, content, buffers @ _*) =>
          val message = Message(
            frames.take(delimiterIdx).map(_.toSeq),
            header,
            parentHeader,
            metadata,
            content,
            // Extra frames after content are binary buffers (not covered by the signature)
            buffers
          )
          Right((message, signature))
        case _ =>
          Left(s"expected at least 5 frames after delimiter, got ${afterDelimiter.length}")
      }
    }
  }

  private def delayedCondition[T](cond: => Boolean, msg: String)(t: IO[T]): IO[T] =
    IO(assert(cond, msg)) *> t

  private val maxLoggedSignatureLength = 8

  // The received signature is attacker-controlled: only log a short prefix of it, with
  // anything but printable ASCII escaped, so that it can't inject newlines or terminal
  // escape sequences in the logs
  private[zeromq] def signatureForLog(signature: String): String =
    if (signature == null) "no signature"
    else {
      val prefix = signature.iterator.take(maxLoggedSignatureLength).map {
        case c @ ('\\' | '\'')         => "\\" + c
        case c if c >= ' ' && c <= '~' => c.toString
        case c                         => f"\\u${c.toInt}%04x"
      }.mkString
      val suffix = if (signature.length > maxLoggedSignatureLength) "..." else ""
      s"'$prefix$suffix' (${signature.length} chars)"
    }

  /** Binds `socket` to a random port, and returns that port
    *
    * When binding with SO_REUSEPORT, we let the OS pick a free port, rather than letting JeroMQ try
    * random ones. The latter could bind a port that another process of the same user already bound
    * with SO_REUSEPORT, and share it with that process.
    */
  private[zeromq] def bindToRandomPort(socket: ZMQ.Socket, uri: String): Int =
    if (socket.getSelectorProviderChooser eq ReusePort.selectorChooser) {
      if (!socket.bind(s"$uri:*"))
        throw new Exception(s"Cannot bind $uri to a random port")
      new URI(socket.getLastEndpoint).getPort
    }
    else
      socket.bindToRandomPort(uri)

  private[zeromq] def removePort(uri: URI): URI =
    new URI(
      uri.getScheme,
      uri.getUserInfo,
      uri.getHost,
      -1, // clear port
      uri.getPath,
      uri.getQuery,
      uri.getFragment
    )
}
