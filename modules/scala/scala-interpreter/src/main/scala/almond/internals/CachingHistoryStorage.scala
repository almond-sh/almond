package almond.internals

import almond.logger.LoggerContext
import almond.util.ThreadUtil
import ammonite.repl.api.History
import ammonite.runtime.Storage
import ammonite.util.{ScriptOutput, StableRef, Tag}

import java.util.concurrent.{ExecutorService, Executors, RejectedExecutionException, TimeUnit}

import scala.annotation.tailrec
import scala.util.control.NonFatal

/** Wraps a persistent [[Storage]] to cache [[fullHistory]] in memory and write updates
  * asynchronously.
  *
  * Ammonite's [[Storage.Folder]] reads, parses, serializes, and atomically rewrites the entire
  * history file on every access/update, which makes every cell execution pay O(total history size)
  * disk I/O synchronously. This wrapper loads history once, serves reads from memory, and coalesces
  * background writes so only the latest snapshot is flushed to disk.
  */
private[almond] final class CachingHistoryStorage(
  underlying: Storage,
  logCtx: LoggerContext
) extends Storage {

  private val log = logCtx(getClass)

  private val lock           = new Object
  private var cached         = Option.empty[History]
  private var pendingWrite   = Option.empty[History]
  private var writeScheduled = false
  private var closed         = false

  @volatile private var executorInitialized = false
  private lazy val executor: ExecutorService = {
    executorInitialized = true
    Executors.newSingleThreadExecutor(ThreadUtil.daemonThreadFactory("almond-history-writer"))
  }

  private val flushRunnable: Runnable = new Runnable {
    def run(): Unit = flushLoop()
  }

  @tailrec
  private def flushLoop(): Unit = {
    val nextOpt = lock.synchronized {
      pendingWrite match {
        case some @ Some(_) =>
          pendingWrite = None
          some
        case None =>
          writeScheduled = false
          None
      }
    }
    nextOpt match {
      case Some(history) =>
        writeToUnderlying(history)
        flushLoop()
      case None =>
    }
  }

  private def writeToUnderlying(history: History): Unit =
    try underlying.fullHistory() = history
    catch {
      case NonFatal(e) =>
        log.warn("Error persisting history", e)
    }

  override val fullHistory: StableRef[History] = new StableRef[History] {
    def apply(): History = {
      val cachedOpt = lock.synchronized(cached)
      cachedOpt.getOrElse {
        val loaded = underlying.fullHistory()
        lock.synchronized {
          cached match {
            case Some(existing) => existing
            case None =>
              cached = Some(loaded)
              loaded
          }
        }
      }
    }

    def update(t: History): Unit = {
      val shouldSchedule = lock.synchronized {
        cached = Some(t)
        if (closed) false
        else {
          pendingWrite = Some(t)
          if (writeScheduled) false
          else {
            writeScheduled = true
            true
          }
        }
      }
      if (shouldSchedule)
        try executor.execute(flushRunnable)
        catch {
          case _: RejectedExecutionException =>
            lock.synchronized {
              writeScheduled = false
            }
        }
    }
  }

  /** Flushes any pending history write and stops the background writer thread. */
  def close(): Unit = {
    lock.synchronized {
      closed = true
    }
    if (executorInitialized) {
      executor.shutdown()
      try
        if (!executor.awaitTermination(5L, TimeUnit.SECONDS))
          executor.shutdownNow()
      catch {
        case _: InterruptedException =>
          Thread.currentThread().interrupt()
          executor.shutdownNow()
      }
    }
    val remainingOpt = lock.synchronized {
      val rem = pendingWrite
      pendingWrite = None
      writeScheduled = false
      rem
    }
    remainingOpt.foreach(writeToUnderlying)
  }

  override def loadPredef: Option[(String, os.Path)] =
    underlying.loadPredef

  override val ivyCache: StableRef[Storage.IvyMap] =
    underlying.ivyCache

  override def compileCacheSave(path: String, tag: Tag, data: Storage.CompileCache): Unit =
    underlying.compileCacheSave(path, tag, data)

  override def compileCacheLoad(path: String, tag: Tag): Option[Storage.CompileCache] =
    underlying.compileCacheLoad(path, tag)

  override def classFilesListSave(
    filePathPrefix: os.SubPath,
    perBlockMetadata: Seq[ScriptOutput.BlockMetadata],
    tag: Tag
  ): Unit =
    underlying.classFilesListSave(filePathPrefix, perBlockMetadata, tag)

  override def classFilesListLoad(filePathPrefix: os.SubPath, tag: Tag): Option[ScriptOutput] =
    underlying.classFilesListLoad(filePathPrefix, tag)

  override def getSessionId: Long =
    underlying.getSessionId

  override def dirOpt: Option[os.Path] =
    underlying.dirOpt
}
