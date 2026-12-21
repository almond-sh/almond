package almond.interpreter.util

import cats.effect.IO
import cats.effect.std.Queue

import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

/** Unbounded `cats.effect.std.Queue[IO, A]` that also supports synchronous, non-blocking,
  * interrupt-safe offers via [[offerSync]].
  *
  * Offering from user-code threads (e.g. `println`, `display`, `comm` messages) avoids creating an
  * `IOFiber` and blocking on `unsafeToFuture` + `Await.ready` for every message.
  */
private[almond] final class FastUnboundedQueue[A] extends Queue[IO, A] {
  import FastUnboundedQueue._

  private val lock   = new Object
  private val items  = new ArrayDeque[AnyRef]()
  private val takers = new ArrayDeque[Taker[A]]()

  private def box(a: A): AnyRef =
    if (a == null) NullSentinel else a.asInstanceOf[AnyRef]

  private def unbox(o: AnyRef): A =
    if (o eq NullSentinel) null.asInstanceOf[A] else o.asInstanceOf[A]

  def offerSync(a: A): Unit = {
    val boxed            = box(a)
    var target: Taker[A] = null
    lock.synchronized {
      while (target == null && !takers.isEmpty) {
        val candidate = takers.pollFirst()
        if (candidate.compareAndSet(false, true)) {
          candidate.delivered = boxed
          target = candidate
        }
      }
      if (target == null)
        items.addLast(boxed)
    }
    if (target != null)
      target.cb(Right(a))
  }

  def offer(a: A): IO[Unit] =
    IO(offerSync(a))

  def tryOffer(a: A): IO[Boolean] =
    IO {
      offerSync(a)
      true
    }

  private val takeSlow: IO[A] =
    IO.async[A] { cb =>
      IO {
        var immediate: AnyRef = null
        var taker: Taker[A]   = null
        lock.synchronized {
          immediate = items.pollFirst()
          if (immediate == null) {
            taker = new Taker[A](cb)
            takers.addLast(taker)
          }
        }
        if (immediate != null) {
          cb(Right(unbox(immediate)))
          None
        }
        else
          Some(IO {
            var redeliverTarget: Taker[A] = null
            var redeliverItem: AnyRef     = null
            lock.synchronized {
              if (taker.compareAndSet(false, true))
                takers.remove(taker)
              else if (taker.delivered != null) {
                val boxed = taker.delivered
                taker.delivered = null
                while (redeliverTarget == null && !takers.isEmpty) {
                  val candidate = takers.pollFirst()
                  if (candidate.compareAndSet(false, true)) {
                    candidate.delivered = boxed
                    redeliverTarget = candidate
                  }
                }
                if (redeliverTarget == null)
                  items.addFirst(boxed)
                else
                  redeliverItem = boxed
              }
            }
            if (redeliverTarget != null)
              redeliverTarget.cb(Right(unbox(redeliverItem)))
          })
      }
    }

  def take: IO[A] =
    IO.defer {
      val item = lock.synchronized(items.pollFirst())
      if (item != null)
        IO.pure(unbox(item))
      else
        takeSlow
    }

  def tryTake: IO[Option[A]] =
    IO {
      val item = lock.synchronized(items.pollFirst())
      if (item == null) None
      else Some(unbox(item))
    }

  def size: IO[Int] =
    IO(lock.synchronized(items.size()))

  /** Number of suspended takers currently waiting for an element (for tests) */
  private[util] def waitingTakers: Int =
    lock.synchronized(takers.size())
}

private[almond] object FastUnboundedQueue {
  private val NullSentinel = new AnyRef

  private final class Taker[A](val cb: Either[Throwable, A] => Unit) extends AtomicBoolean(false) {
    var delivered: AnyRef = null
  }
}
