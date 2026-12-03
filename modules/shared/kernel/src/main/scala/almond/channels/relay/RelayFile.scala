package almond.channels.relay

import almond.util.Secret
import com.github.plokhotnyuk.jsoniter_scala.core._
import com.github.plokhotnyuk.jsoniter_scala.macros.JsonCodecMaker

import java.nio.file.{Files, Path}

/** Tells a kernel started by the launcher where to connect to the launcher, and how to authenticate
  * itself
  *
  * @param port
  *   port the launcher listens on, on the loopback interface
  * @param key
  *   secret to send upon connection, hex-encoded
  */
final case class RelayFile(
  port: Int,
  key: Secret[String]
) {
  def keyBytes: Array[Byte] =
    key.value.grouped(2).map(Integer.parseInt(_, 16).toByte).toArray
  def asJson: Array[Byte] =
    writeToArray(this)(RelayFile.codec)
}

object RelayFile {
  def apply(port: Int, key: Array[Byte]): RelayFile =
    RelayFile(port, Secret(key.map(b => f"$b%02x").mkString))

  def read(path: Path): RelayFile =
    readFromArray(Files.readAllBytes(path))(codec)

  private final case class Raw(port: Int, key: String)

  implicit val codec: JsonValueCodec[RelayFile] =
    new JsonValueCodec[RelayFile] {
      private val rawCodec: JsonValueCodec[Raw] = JsonCodecMaker.make
      def nullValue: RelayFile                  = null
      def decodeValue(in: JsonReader, default: RelayFile): RelayFile = {
        val raw = rawCodec.decodeValue(in, rawCodec.nullValue)
        RelayFile(raw.port, Secret(raw.key))
      }
      def encodeValue(x: RelayFile, out: JsonWriter): Unit =
        rawCodec.encodeValue(Raw(x.port, x.key.value), out)
    }
}
