package almond.channels

import almond.util.Secret
import org.zeromq.ZMQ

/** CurveZMQ key pair, used to encrypt and authenticate the connections between kernels and clients
  *
  * Both keys are Z85-encoded, 40-character long strings, like they are in connection files (see
  * https://jupyter.org/enhancement-proposals/145-transport-encryption/transport-encryption.html).
  *
  * The same key pair is used on both sides: kernels use it as their own key pair, and clients use
  * it as their own key pair too, and use its public key as the server key.
  */
final case class CurveKeys(publicKey: String, secretKey: Secret[String]) {

  // validated when the instance is created via CurveKeys.parse
  def publicKeyBytes: Array[Byte] =
    CurveKeys.z85Decode(publicKey).fold(err => throw new IllegalArgumentException(err), identity)
  def secretKeyBytes: Array[Byte] =
    CurveKeys.z85Decode(secretKey.value)
      .fold(_ => throw new IllegalArgumentException("Malformed CurveZMQ secret key"), identity)

  /** Sets the CurveZMQ options of a socket that binds (a kernel one)
    *
    * Must be called before the socket is bound.
    */
  def setupServer(socket: ZMQ.Socket): Unit = {
    check(socket.setCurveSecretKey(secretKeyBytes), "secret key")
    check(socket.setCurvePublicKey(publicKeyBytes), "public key")
    check(socket.setCurveServer(true), "server mode")
  }

  /** Sets the CurveZMQ options of a socket that connects to a kernel
    *
    * Must be called before the socket connects.
    *
    * @param ephemeral
    *   whether to use a newly generated key pair for the socket itself, rather than this one (like
    *   jupyter_client does for its heartbeat socket) - only the public key of this key pair is then
    *   used, to authenticate the server
    */
  def setupClient(socket: ZMQ.Socket, ephemeral: Boolean = false): Unit = {
    val own = if (ephemeral) CurveKeys.generate() else this
    check(socket.setCurveSecretKey(own.secretKeyBytes), "secret key")
    check(socket.setCurvePublicKey(own.publicKeyBytes), "public key")
    check(socket.setCurveServerKey(publicKeyBytes), "server key")
  }

  private def check(res: Boolean, what: String): Unit =
    if (!res)
      throw new Exception(s"Cannot set CurveZMQ $what on socket")
}

object CurveKeys {

  /** Name of the CurveZMQ encryption scheme, as advertised in kernel specs
    * (`metadata.supported_encryption`)
    */
  def encryptionScheme: String = "curve"

  def generate(): CurveKeys = {
    val keyPair = ZMQ.Curve.generateKeyPair()
    CurveKeys(keyPair.publicKey, Secret(keyPair.secretKey))
  }

  /** Validates CurveZMQ keys, as read from a connection file
    *
    * @return
    *   an error message if only one key is passed, or if one is malformed, the keys if both are
    *   passed, or [[scala.None]] if none is passed (no transport encryption)
    */
  def parse(
    publicKeyOpt: Option[String],
    secretKeyOpt: Option[Secret[String]]
  ): Either[String, Option[CurveKeys]] =
    (publicKeyOpt, secretKeyOpt) match {
      case (None, None) =>
        Right(None)
      case (Some(_), None) =>
        Left("curve_publickey is set but curve_secretkey is missing")
      case (None, Some(_)) =>
        Left("curve_secretkey is set but curve_publickey is missing")
      case (Some(pub), Some(sec)) =>
        for {
          _ <- z85Decode(pub).left.map(err => s"Malformed curve_publickey: $err")
          // not including details about the secret key in error messages
          _ <- z85Decode(sec.value).left.map(_ => "Malformed curve_secretkey")
        } yield Some(CurveKeys(pub, sec))
    }

  private val z85Alphabet =
    "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ.-:+=^!/*?&<>()[]{}@%$#"
  private lazy val z85Values: Array[Int] = {
    val values = Array.fill(128)(-1)
    for ((c, idx) <- z85Alphabet.zipWithIndex)
      values(c.toInt) = idx
    values
  }

  /** Decodes a Z85-encoded CurveZMQ key (ZeroMQ RFC 32)
    *
    * Unlike JeroMQ's decoder, this checks that the input is a valid Z85-encoded 32-byte key.
    */
  private[almond] def z85Decode(key: String): Either[String, Array[Byte]] =
    if (key.length != ZMQ.Curve.KEY_SIZE_Z85)
      Left(s"expected ${ZMQ.Curve.KEY_SIZE_Z85} characters, got ${key.length}")
    else {
      val out = new Array[Byte](ZMQ.Curve.KEY_SIZE)
      var err = Option.empty[String]
      var i   = 0
      while (err.isEmpty && i < key.length / 5) {
        var value = 0L
        var j     = 0
        while (err.isEmpty && j < 5) {
          val c = key.charAt(5 * i + j)
          val v = if (c < 128) z85Values(c.toInt) else -1
          if (v < 0) err = Some(s"invalid character at index ${5 * i + j}")
          else value = value * 85 + v
          j += 1
        }
        if (err.isEmpty)
          if (value > 0xffffffffL)
            err = Some(s"invalid group at index ${5 * i}")
          else {
            out(4 * i) = (value >>> 24).toByte
            out(4 * i + 1) = (value >>> 16).toByte
            out(4 * i + 2) = (value >>> 8).toByte
            out(4 * i + 3) = value.toByte
          }
        i += 1
      }
      err.toLeft(out)
    }
}
