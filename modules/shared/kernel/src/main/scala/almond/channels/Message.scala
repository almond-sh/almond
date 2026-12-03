package almond.channels

import java.nio.charset.StandardCharsets
import java.{util => ju}

final case class Message(
  idents: Seq[Seq[Byte]],
  header: Array[Byte],
  parentHeader: Array[Byte],
  metadata: Array[Byte],
  content: Array[Byte],
  buffers: Seq[Array[Byte]] = Nil
) {
  override def toString: String = {
    val b = new StringBuilder("Message(")
    b.append(idents.toString)

    def byteArray(bytes: Array[Byte]): Unit = {
      b.append(", ")
      // doesn't throw on malformed input, that it replaces
      b.append(new String(bytes, StandardCharsets.UTF_8))
    }

    byteArray(header)
    byteArray(parentHeader)
    byteArray(metadata)
    byteArray(content)

    if (buffers.nonEmpty)
      b.append(buffers.map(_.length).mkString(", buffers(", ", ", ")"))

    b.append(')')
    b.toString
  }

  override def equals(obj: Any): Boolean =
    obj match {
      case other: Message =>
        idents == other.idents &&
        ju.Arrays.equals(header, other.header) &&
        ju.Arrays.equals(parentHeader, other.parentHeader) &&
        ju.Arrays.equals(metadata, other.metadata) &&
        ju.Arrays.equals(content, other.content) &&
        buffers.length == other.buffers.length &&
        buffers.iterator.zip(other.buffers.iterator).forall {
          case (a, b) => ju.Arrays.equals(a, b)
        }
      case _ => false
    }

  override def hashCode: Int = {
    var code = 17 + "Message".##
    code = 37 * code + idents.##
    code = 37 * code + ju.Arrays.hashCode(header)
    code = 37 * code + ju.Arrays.hashCode(parentHeader)
    code = 37 * code + ju.Arrays.hashCode(metadata)
    code = 37 * code + ju.Arrays.hashCode(content)
    for (buf <- buffers)
      code = 37 * code + ju.Arrays.hashCode(buf)
    37 * code
  }
}
