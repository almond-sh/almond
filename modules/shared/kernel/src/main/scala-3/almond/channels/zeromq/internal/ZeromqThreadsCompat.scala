package almond.channels.zeromq.internal

import almond.channels.Channel
import scala.concurrent.ExecutionContext
import scala.concurrent.ExecutionContextExecutorService
import org.zeromq.ZMQ

trait ZeromqThreadsCompat {

  def channelEces: Channel => ExecutionContextExecutorService
  def selectorOpenCloseEces: ExecutionContextExecutorService
  def pollingEces: ExecutionContextExecutorService
  def context: ZMQ.Context

  def _1: Channel => ExecutionContext = channelEces
  def _2: ExecutionContext            = selectorOpenCloseEces
  def _3: ExecutionContext            = pollingEces
  def _4: ZMQ.Context                 = context
}
