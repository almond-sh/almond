package almond.channels.zeromq

import java.util.concurrent.Executors

import almond.channels.Channel
import almond.channels.zeromq.internal.ZeromqThreadsCompat
import almond.util.ThreadUtil.daemonThreadFactory
import org.zeromq.ZMQ

import scala.concurrent.{ExecutionContext, ExecutionContextExecutorService}
import scala.util.hashing.MurmurHash3

final class ZeromqThreads private (
  val channelEces: Channel => ExecutionContextExecutorService,
  val selectorOpenCloseEces: ExecutionContextExecutorService,
  private val pollingEcesOpt: Option[ExecutionContextExecutorService],
  val context: ZMQ.Context,
  val maxMessageSize: Option[Long],
  val reusePort: Boolean
) extends Product with Serializable with ZeromqThreadsCompat with AutoCloseable {

  private def this(
    channelEces: Channel => ExecutionContextExecutorService,
    selectorOpenCloseEces: ExecutionContextExecutorService,
    pollingEcesOpt: Option[ExecutionContextExecutorService],
    context: ZMQ.Context
  ) =
    this(
      channelEces,
      selectorOpenCloseEces,
      pollingEcesOpt,
      context,
      Some(ZeromqThreads.defaultMaxMessageSize),
      reusePort = false
    )

  def this(
    channelEces: Channel => ExecutionContextExecutorService,
    selectorOpenCloseEces: ExecutionContextExecutorService,
    context: ZMQ.Context
  ) =
    this(channelEces, selectorOpenCloseEces, None, context)

  @deprecated("pollingEces isn't used anymore, use the constructor not accepting it", "0.15.1")
  def this(
    channelEces: Channel => ExecutionContextExecutorService,
    selectorOpenCloseEces: ExecutionContextExecutorService,
    pollingEces: ExecutionContextExecutorService,
    context: ZMQ.Context
  ) =
    this(channelEces, selectorOpenCloseEces, Some(pollingEces), context)

  /** Not used by almond anymore
    *
    * If none was passed when creating this [[ZeromqThreads]], this is [[selectorOpenCloseEces]].
    */
  @deprecated("Not used anymore", "0.15.1")
  def pollingEces: ExecutionContextExecutorService =
    pollingEces0

  private def pollingEces0: ExecutionContextExecutorService =
    pollingEcesOpt.getOrElse(selectorOpenCloseEces)

  /** Maximum size of the messages accepted by the sockets using this, [[scala.None]] for no limit
    *
    * Peers sending larger messages get disconnected.
    */
  def withMaxMessageSize(maxMessageSize: Option[Long]): ZeromqThreads =
    new ZeromqThreads(
      channelEces,
      selectorOpenCloseEces,
      pollingEcesOpt,
      context,
      maxMessageSize,
      reusePort
    )

  /** Whether the sockets using this bind their ports with SO_REUSEPORT (see [[ReusePort]]) */
  def withReusePort(reusePort: Boolean): ZeromqThreads =
    new ZeromqThreads(
      channelEces,
      selectorOpenCloseEces,
      pollingEcesOpt,
      context,
      maxMessageSize,
      reusePort
    )

  override def canEqual(that: Any): Boolean =
    that.isInstanceOf[ZeromqThreads]
  override def productArity: Int = 4
  override def productElement(n: Int): Any =
    n match {
      case 0 => channelEces
      case 1 => selectorOpenCloseEces
      case 2 => pollingEces0
      case 3 => context
      case _ => throw new NoSuchElementException
    }
  override def equals(that: Any): Boolean =
    canEqual(that) && {
      val other = that.asInstanceOf[ZeromqThreads]
      channelEces == other.channelEces &&
      selectorOpenCloseEces == other.selectorOpenCloseEces &&
      pollingEcesOpt == other.pollingEcesOpt &&
      context == other.context &&
      maxMessageSize == other.maxMessageSize &&
      reusePort == other.reusePort
    }
  override def hashCode(): Int =
    MurmurHash3.productHash(this)
  override def toString(): String =
    s"ZeromqThreads($channelEces, $selectorOpenCloseEces, $pollingEces0, $context, $maxMessageSize, $reusePort)"

  def close(): Unit = {
    closePools()
    context.close()
  }

  private[almond] def closePools(): Unit = {
    for (c <- Channel.channels)
      channelEces(c).shutdown()
    selectorOpenCloseEces.shutdown()
    pollingEcesOpt.foreach(_.shutdown())
  }
}

object ZeromqThreads {

  /** Default maximum size of incoming messages (500 MiB) */
  def defaultMaxMessageSize: Long = 500L * 1024L * 1024L

  /** Parses a size, like "500m", "2g", "1048576", or "none" for no limit
    *
    * Suffixes (k, m, g, optionally followed by b or ib) are powers of 1024.
    */
  def parseMaxMessageSize(input: String): Either[String, Option[Long]] = {
    val input0 = input.trim.toLowerCase(java.util.Locale.ROOT)
    if (input0 == "none" || input0 == "unlimited" || input0 == "-1") Right(None)
    else {
      val (num, factor) = input0.stripSuffix("ib").stripSuffix("b") match {
        case s if s.endsWith("k") => (s.dropRight(1), 1024L)
        case s if s.endsWith("m") => (s.dropRight(1), 1024L * 1024L)
        case s if s.endsWith("g") => (s.dropRight(1), 1024L * 1024L * 1024L)
        case s                    => (s, 1L)
      }
      val sizeOpt =
        if (num.nonEmpty && num.forall(_.isDigit))
          scala.util.Try(Math.multiplyExact(num.toLong, factor)).toOption
        else
          None
      sizeOpt.filter(_ > 0L).map(Some(_)).toRight(
        s"Malformed size '$input' (expected something like 500m, 2g, 1048576, or none)"
      )
    }
  }

  @deprecated("pollingEc isn't used anymore, use the override not accepting it", "0.15.1")
  def apply(
    ecs: Channel => ExecutionContextExecutorService,
    selectorOpenCloseEc: ExecutionContextExecutorService,
    pollingEc: ExecutionContextExecutorService,
    context: ZMQ.Context
  ): ZeromqThreads =
    new ZeromqThreads(
      ecs,
      selectorOpenCloseEc,
      Some(pollingEc),
      context
    )

  def apply(
    ecs: Channel => ExecutionContextExecutorService,
    selectorOpenCloseEc: ExecutionContextExecutorService,
    context: ZMQ.Context
  ): ZeromqThreads =
    new ZeromqThreads(
      ecs,
      selectorOpenCloseEc,
      context
    )

  def create(name: String, zmqIOThreads: Int = 4): ZeromqThreads = {

    val ctx = ZMQ.context(zmqIOThreads)
    val zeromqOpenCloseEc = ExecutionContext.fromExecutorService(Executors.newFixedThreadPool(
      2,
      daemonThreadFactory(s"$name-zeromq-open-close")
    ))
    val zeromqChannelEcs = Channel.channels.map(c =>
      c -> ExecutionContext.fromExecutorService(
        Executors.newSingleThreadExecutor(daemonThreadFactory(s"$name-zeromq-$c"))
      )
    ).toMap

    ZeromqThreads(
      zeromqChannelEcs,
      zeromqOpenCloseEc,
      ctx
    )
  }

}
