package almond.interpreter

import java.nio.charset.StandardCharsets
import java.util.UUID

import almond.channels.{Channel, Message => RawMessage}
import almond.protocol.{Header, MessageType, RawJson}
import cats.effect.IO
import cats.effect.std.Queue
import fs2.Stream

import scala.util.Try

/** Fully-decoded message, with content of type [[T]]
  */
final case class Message[T](
  header: Header,
  content: T,
  parent_header: Option[Header] = None,
  idents: List[Seq[Byte]] = Nil,
  metadata: RawJson = RawJson.emptyObj,
  buffers: Seq[Array[Byte]] = Nil
) {

  import com.github.plokhotnyuk.jsoniter_scala.core._
  import Message._

  def messageType: MessageType[T] =
    MessageType(header.msg_type)

  /** Creates a response [[Message]] to this [[Message]], to be sent on the [[Channel.Publish]]
    * channel.
    *
    * Sets the identity of the response message for the [[Channel.Publish]] channel.
    */
  def publish[U](
    session: KernelSession,
    messageType: MessageType[U],
    content: U,
    metadata: RawJson = RawJson.emptyObj,
    ident: Option[String] = None
  ): Message[U] =
    Message.publish(session, messageType, content, metadata, ident)
      .copy(parent_header = Some(header))

  /** Creates a response [[Message]] to this [[Message]], to be sent on the [[Channel.Requests]]
    * channel.
    */
  def reply[U](
    session: KernelSession,
    messageType: MessageType[U],
    content: U,
    metadata: RawJson = RawJson.emptyObj
  ): Message[U] =
    Message(
      session.header(messageType),
      content,
      Some(header),
      idents,
      metadata
    )

  /** Encodes this [[Message]] as a [[RawMessage]].
    */
  def asRawMessage(implicit encoder: JsonValueCodec[T]): RawMessage =
    RawMessage(
      idents,
      writeToArray(header),
      parent_header.fold(Message.emptyObjBytes)(h => writeToArray(h)),
      writeToArray(metadata),
      writeToArray(content),
      buffers
    )

  // helpers

  def decodeAs[U](implicit
    ev: T =:= RawJson,
    decoder: JsonValueCodec[U]
  ): Either[Throwable, Message[U]] =
    Try(readFromArray[U](ev(content).value))
      .toEither
      .map(t => copy(content = t))

  def on(channel: Channel)(implicit encoder: JsonValueCodec[T]): (Channel, RawMessage) =
    channel -> asRawMessage

  def streamOn[F[_]](channel: Channel)(implicit
    encoder: JsonValueCodec[T]
  ): Stream[F, (Channel, RawMessage)] =
    Stream(channel -> asRawMessage)

  def enqueueOn(channel: Channel, queue: Queue[IO, (Channel, RawMessage)])(implicit
    encoder: JsonValueCodec[T]
  ): IO[Unit] =
    queue.offer(channel -> asRawMessage)

  def enqueueOn0(channel: Channel, queue: Queue[IO, Either[Throwable, (Channel, RawMessage)]])(
    implicit encoder: JsonValueCodec[T]
  ): IO[Unit] =
    queue.offer(Right(channel -> asRawMessage))

  def clearParentHeader: Message[T] =
    copy(parent_header = None)
  def clearMetadata: Message[T] =
    copy(metadata = RawJson.emptyObj)

  def update[U](msgType: MessageType[U], newContent: U): Message[U] =
    copy(
      header = header
        .withMsgId(UUID.randomUUID().toString)
        .withMsgType(msgType.messageType),
      content = newContent
    )

  def clearRawHeaderContent: Message[T] =
    copy(
      header = header.clearRawContent(),
      parent_header = parent_header.map(_.clearRawContent())
    )
}

object Message {

  import com.github.plokhotnyuk.jsoniter_scala.core._

  /** Creates a [[Message]] not in response to another message, to be sent on the
    * [[Channel.Publish]] channel.
    */
  def publish[T](
    session: KernelSession,
    messageType: MessageType[T],
    content: T,
    metadata: RawJson = RawJson.emptyObj,
    ident: Option[String] = None
  ): Message[T] =
    Message(
      session.header(messageType),
      content,
      None,
      List(ident.getOrElse(messageType.messageType).getBytes(StandardCharsets.UTF_8).toSeq),
      metadata
    )

  private val emptyObjBytes: Array[Byte] =
    "{}".getBytes(StandardCharsets.UTF_8)

  private def isAsciiWhitespace(b: Byte): Boolean =
    b == ' ' || b == '\t' || b == '\n' || b == '\r'

  /** Fast check for empty or `{}` JSON objects (with optional ASCII whitespace), avoiding throwing
    * a JsonReaderException on every incoming message whose parent_header is `{}`.
    */
  private[interpreter] def isEmptyJsonObject(bytes: Array[Byte]): Boolean = {
    val len = bytes.length
    var i   = 0
    while (i < len && isAsciiWhitespace(bytes(i))) i += 1
    if (i == len) true
    else if (bytes(i) != '{') false
    else {
      i += 1
      while (i < len && isAsciiWhitespace(bytes(i))) i += 1
      if (i >= len || bytes(i) != '}') false
      else {
        i += 1
        while (i < len && isAsciiWhitespace(bytes(i))) i += 1
        i == len
      }
    }
  }

  def parse[T: JsonValueCodec](rawMessage: RawMessage): Either[Throwable, Message[T]] =
    for {
      header  <- Try(readFromArray[Header](rawMessage.header)).toEither
      content <- Try(readFromArray[T](rawMessage.content)).toEither
    } yield {
      val parentHeaderOpt =
        if (isEmptyJsonObject(rawMessage.parentHeader)) None
        else Try(readFromArray[Header](rawMessage.parentHeader)).toOption

      Message(
        header,
        content,
        parentHeaderOpt,
        rawMessage.idents.toList,
        RawJson(rawMessage.metadata),
        rawMessage.buffers
      )
    }

}
