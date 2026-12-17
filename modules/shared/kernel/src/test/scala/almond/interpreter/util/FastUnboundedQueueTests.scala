package almond.interpreter.util

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import utest._

import scala.concurrent.duration.DurationInt

object FastUnboundedQueueTests extends TestSuite {

  val tests = Tests {
    test("FIFO ordering and null elements") {
      val q = new FastUnboundedQueue[String]
      q.offerSync("a")
      q.offerSync(null)
      q.offerSync("b")

      val res = (for {
        s0 <- q.size
        v1 <- q.take
        v2 <- q.take
        v3 <- q.tryTake
        v4 <- q.tryTake
      } yield (s0, v1, v2, v3, v4)).unsafeRunSync()

      assert(res == (3, "a", null, Some("b"), None))
    }

    test("wakes suspended takers") {
      val q = new FastUnboundedQueue[Int]
      val res = (for {
        f1 <- q.take.start
        f2 <- q.take.start
        _  <- IO.sleep(20.millis)
        _  <- IO { q.offerSync(10); q.offerSync(20) }
        v1 <- f1.joinWithNever
        v2 <- f2.joinWithNever
      } yield (v1, v2)).unsafeRunSync()

      assert(res == (10, 20))
    }

    test("cancelled taker does not drop items") {
      val q = new FastUnboundedQueue[Int]
      val res = (for {
        f1 <- q.take.start
        _  <- IO.sleep(20.millis)
        _  <- f1.cancel
        _  <- IO(q.offerSync(42))
        v  <- q.take
      } yield v).unsafeRunSync()

      assert(res == 42)
    }

    test("concurrent offerSync and take preserve all elements") {
      val q     = new FastUnboundedQueue[Int]
      val count = 10000
      val producer = new Thread(() => {
        var i = 0
        while (i < count) {
          q.offerSync(i)
          i += 1
        }
      })
      producer.start()

      val consumed = (for {
        buf <- IO(scala.collection.mutable.ArrayBuffer.empty[Int])
        _ <- IO.defer {
          def loop(remaining: Int): IO[Unit] =
            if (remaining <= 0) IO.unit
            else q.take.flatMap { v =>
              buf += v; loop(remaining - 1)
            }
          loop(count)
        }
      } yield buf.toVector).unsafeRunSync()

      producer.join()
      assert(consumed == (0 until count).toVector)
    }

    test("offerSync works when thread interrupt flag is set") {
      val q = new FastUnboundedQueue[String]
      Thread.currentThread().interrupt()
      try {
        q.offerSync("interrupted-thread")
        assert(Thread.interrupted())
      }
      finally
        Thread.interrupted()
      assert(q.tryTake.unsafeRunSync() == Some("interrupted-thread"))
    }
  }
}
