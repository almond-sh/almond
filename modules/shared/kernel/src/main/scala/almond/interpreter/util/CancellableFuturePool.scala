package almond.interpreter.util

import java.lang.Thread.UncaughtExceptionHandler
import java.util.concurrent.{Executors, RejectedExecutionException, ThreadFactory}
import java.util.concurrent.atomic.AtomicBoolean

import almond.logger.LoggerContext

import scala.concurrent.{Future, Promise}
import scala.util.control.NonFatal
import scala.util.{Failure, Success}

final class CancellableFuturePool(
  logCtx: LoggerContext
) {

  private val log = logCtx(getClass)

  private val pool = Executors.newCachedThreadPool(
    // from scalaz.concurrent.Strategy.DefaultDaemonThreadFactory
    new ThreadFactory {
      val defaultThreadFactory = Executors.defaultThreadFactory()
      def newThread(r: Runnable) = {
        val t = defaultThreadFactory.newThread(r)
        t.setDaemon(true)
        t.setUncaughtExceptionHandler(
          new UncaughtExceptionHandler {
            def uncaughtException(t: Thread, e: Throwable) =
              log.warn(s"Uncaught exception in thread $t", e)
          }
        )
        t
      }
    }
  )

  def future[T](result: => T): Future[T] = {

    val p = Promise[T]()

    try
      pool.submit(
        new Runnable {
          def run() =
            p.complete {
              try Success(result)
              catch {
                case NonFatal(e) =>
                  Failure(e)
              }
            }
        }
      )
    catch {
      // pool shut down
      case e: RejectedExecutionException =>
        p.failure(e)
    }

    p.future
  }

  /** Wraps an already computed value in a [[CancellableFuture]]
    *
    * `result` is evaluated by the caller, before this method is even called, so the returned future
    * is pretty much already completed, and cancelling it has no effect in practice.
    */
  @deprecated(
    "Evaluates result before being called, use lazyCancellableFuture instead",
    "0.15.1"
  )
  def cancellableFuture[T](result: T): CancellableFuture[T] = {

    @volatile var completionThreadOpt = Option.empty[Thread]

    def result0(): T = {
      completionThreadOpt = Some(Thread.currentThread())
      try result
      finally
        completionThreadOpt = None
    }

    def cancel(): Unit =
      for (t <- completionThreadOpt)
        // Thread#stop throws UnsupportedOperationException from Java 20 on
        try t.stop()
        catch {
          case _: UnsupportedOperationException =>
            t.interrupt()
        }

    CancellableFuture(future(result0()), () => cancel())
  }

  /** Computes `result` on a thread of this pool.
    *
    * Unlike the other `cancellableFuture` method, `result` isn't evaluated by the caller: it's
    * evaluated later on, in the pool, so that the caller can go on while it's being computed.
    *
    * Cancelling the returned future doesn't stop a computation that already started. But if it
    * didn't start yet (if it's waiting for a lock held by a compilation, typically), `ifCancelled`
    * is returned instead of computing `result`.
    */
  def lazyCancellableFuture[T](result: => T, ifCancelled: => T): CancellableFuture[T] = {
    val cancelled = new AtomicBoolean(false)
    CancellableFuture(
      future(if (cancelled.get()) ifCancelled else result),
      () => cancelled.set(true)
    )
  }

  def shutdown(): Unit =
    pool.shutdown()

}
