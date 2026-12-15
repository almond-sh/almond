package almond.internals

import almond.testkit.TestLogging.logCtx
import ammonite.repl.api.History
import ammonite.runtime.Storage
import ammonite.util.{ScriptOutput, StableRef, Tag}
import utest._

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

object CachingHistoryStorageTests extends TestSuite {

  private final class CountingStorage(initial: History, onWrite: () => Unit = () => ())
      extends Storage {
    val reads                     = new AtomicInteger(0)
    val writes                    = new AtomicInteger(0)
    @volatile private var history = initial

    override val fullHistory: StableRef[History] = new StableRef[History] {
      def apply(): History = {
        reads.incrementAndGet()
        history
      }
      def update(t: History): Unit = {
        onWrite()
        writes.incrementAndGet()
        history = t
      }
    }

    override def loadPredef: Option[(String, os.Path)] = None
    override val ivyCache: StableRef[Storage.IvyMap] = new StableRef[Storage.IvyMap] {
      def apply(): Storage.IvyMap         = Map.empty
      def update(t: Storage.IvyMap): Unit = ()
    }
    override def compileCacheSave(path: String, tag: Tag, data: Storage.CompileCache): Unit = ()
    override def compileCacheLoad(path: String, tag: Tag): Option[Storage.CompileCache]     = None
    override def classFilesListSave(
      filePathPrefix: os.SubPath,
      perBlockMetadata: Seq[ScriptOutput.BlockMetadata],
      tag: Tag
    ): Unit = ()
    override def classFilesListLoad(filePathPrefix: os.SubPath, tag: Tag): Option[ScriptOutput] =
      None
    override def getSessionId: Long = 0L
  }

  val tests = Tests {
    test("caches reads and persists latest snapshot on close") {
      val underlying = new CountingStorage(new History(Vector("initial")))
      val storage    = new CachingHistoryStorage(underlying, logCtx)

      assert(storage.fullHistory().toVector == Vector("initial"))
      assert(underlying.reads.get() == 1)

      for (i <- 1 to 20)
        storage.fullHistory() = storage.fullHistory() :+ s"cell-$i"

      assert(underlying.reads.get() == 1)
      assert(storage.fullHistory().toVector == ("initial" +: (1 to 20).map(i => s"cell-$i")))

      storage.close()
      assert(underlying.fullHistory().toVector == ("initial" +: (1 to 20).map(i => s"cell-$i")))
    }

    test("coalesces bursts of writes") {
      val firstWriteStarted = new CountDownLatch(1)
      val allowWriteFinish  = new CountDownLatch(1)
      val underlying = new CountingStorage(
        new History(Vector()),
        onWrite = () => {
          firstWriteStarted.countDown()
          allowWriteFinish.await()
        }
      )
      val storage = new CachingHistoryStorage(underlying, logCtx)

      storage.fullHistory() = new History(Vector("c1"))
      firstWriteStarted.await()

      for (i <- 2 to 50)
        storage.fullHistory() = storage.fullHistory() :+ s"c$i"

      allowWriteFinish.countDown()
      storage.close()

      assert(underlying.writes.get() <= 2)
      assert(underlying.fullHistory().toVector == (1 to 50).map(i => s"c$i"))
    }

    test("persists to Storage.Folder") {
      val dir = os.temp.dir(prefix = "almond-caching-history-test")
      try {
        val folder  = new Storage.Folder(dir)
        val storage = new CachingHistoryStorage(folder, logCtx)
        storage.fullHistory() = storage.fullHistory() :+ "val a = 1"
        storage.fullHistory() = storage.fullHistory() :+ "val b = 2"
        storage.close()

        val reloaded = new Storage.Folder(dir)
        assert(reloaded.fullHistory().toVector == Vector("val a = 1", "val b = 2"))
      }
      finally os.remove.all(dir)
    }
  }
}
