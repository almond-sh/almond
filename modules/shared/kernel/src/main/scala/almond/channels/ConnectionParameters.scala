package almond.channels

import java.net.ServerSocket

import almond.channels.zeromq.{ZeromqConnection, ZeromqThreads}
import almond.interpreter.KernelSession
import almond.logger.LoggerContext
import almond.util.Secret
import cats.effect.IO

import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.Duration

final case class ConnectionParameters(
  ip: String,
  transport: String,
  stdin_port: Int,
  control_port: Int,
  hb_port: Int,
  shell_port: Int,
  iopub_port: Int,
  key: Secret[String],
  signature_scheme: Option[String],
  kernel_name: Option[String] = None, // jupyter seems to add this
  // CurveZMQ keys (Z85-encoded), if transport encryption is enabled (JEP 145)
  curve_publickey: Option[String] = None,
  curve_secretkey: Option[Secret[String]] = None
) {

  /** CurveZMQ keys, if transport encryption is enabled
    *
    * @return
    *   an error message if only one of the keys is set, or if one of them is malformed
    */
  def curveKeys: Either[String, Option[CurveKeys]] =
    CurveKeys.parse(curve_publickey, curve_secretkey)

  def withCurveKeys(keysOpt: Option[CurveKeys]): ConnectionParameters =
    copy(
      curve_publickey = keysOpt.map(_.publicKey),
      curve_secretkey = keysOpt.map(_.secretKey)
    )

  def uri(channel: Channel): String = {

    val port = channel match {
      case Channel.Requests => shell_port
      case Channel.Control  => control_port
      case Channel.Publish  => iopub_port
      case Channel.Input    => stdin_port
    }

    s"$transport://$ip:$port"
  }

  def heartbeatUri: String =
    s"$transport://$ip:$hb_port"

  def channels(
    bind: Boolean,
    threads: ZeromqThreads,
    lingerPeriod: Option[Duration],
    logCtx: LoggerContext,
    bindToRandomPorts: Boolean,
    identityOpt: Option[String],
    kernelSessionOpt: Option[KernelSession]
  ): IO[ZeromqConnection] =
    ZeromqConnection(
      this,
      bind,
      identityOpt,
      threads,
      lingerPeriod,
      logCtx,
      bindToRandomPorts = bindToRandomPorts,
      kernelSessionOpt = kernelSessionOpt
    )

  def channels(
    bind: Boolean,
    threads: ZeromqThreads,
    lingerPeriod: Option[Duration],
    logCtx: LoggerContext,
    bindToRandomPorts: Boolean,
    identityOpt: Option[String]
  ): IO[ZeromqConnection] =
    channels(
      bind,
      threads,
      lingerPeriod,
      logCtx,
      bindToRandomPorts = bindToRandomPorts,
      identityOpt = identityOpt,
      kernelSessionOpt = None
    )

  // bin-compat stub
  def channels(
    bind: Boolean,
    threads: ZeromqThreads,
    lingerPeriod: Option[Duration],
    logCtx: LoggerContext,
    // keeping the default value here to make MiMA happy
    identityOpt: Option[String] = None
  ): IO[ZeromqConnection] =
    channels(
      bind,
      threads,
      lingerPeriod,
      logCtx,
      bindToRandomPorts = true,
      identityOpt = identityOpt
    )

}

object ConnectionParameters {

  def randomPorts(): (Int, Int, Int, Int, Int) = {
    // all sockets kept open until we got the 5 ports, so that these are distinct
    val sockets = new ListBuffer[ServerSocket]
    try {
      for (_ <- 1 to 5)
        sockets += new ServerSocket(0)
      val ports = sockets.map(_.getLocalPort)
      (ports(0), ports(1), ports(2), ports(3), ports(4))
    }
    finally
      for (s <- sockets)
        s.close()
  }

  def randomLocal(): ConnectionParameters = {
    val (stdin, control, hb, shell, iopub) = randomPorts()
    ConnectionParameters(
      "localhost",
      "tcp",
      stdin,
      control,
      hb,
      shell,
      iopub,
      Secret.randomUuid(),
      Some("hmac-sha256")
    )
  }

  /** Creates fresh connection parameters with a random key and zero-d ports
    *
    * Ports to zero are meant to be picked randomly by the kernel when it starts (see
    * --bind-to-random-ports option)
    *
    * @return
    */
  def randomZeroPorts(): ConnectionParameters =
    ConnectionParameters(
      ip = "localhost",
      transport = "tcp",
      stdin_port = 0,
      control_port = 0,
      hb_port = 0,
      shell_port = 0,
      iopub_port = 0,
      key = Secret.randomUuid(),
      signature_scheme = Some("hmac-sha256")
    )

}
