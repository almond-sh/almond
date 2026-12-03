package almond.launcher

import java.util.concurrent.ConcurrentLinkedQueue

import scala.jdk.CollectionConverters._
import scala.util.control.NonFatal

/** Temporary files the actual kernel needs (connection file, kernel launcher, …)
  *
  * These are deleted when the launcher exits, whichever way it does (exception, `sys.exit`,
  * signal), unless they were handed off to the actual kernel before. We can't rely on
  * `File#deleteOnExit` for that: when exec-ing the actual kernel, shutdown hooks run right before
  * the exec, and would delete them before the kernel reads them.
  */
private[launcher] final class TempFiles {

  private val files                = new ConcurrentLinkedQueue[os.Path]
  @volatile private var handedOff0 = false

  def add(file: os.Path): Unit =
    files.add(file)

  def all: Seq[os.Path] =
    files.asScala.toVector

  /** Marks the files as taken care of by the actual kernel: we don't delete them on exit any more
    */
  def handOff(): Unit =
    handedOff0 = true

  def deleteAll(): Unit =
    for (f <- all)
      try os.remove(f)
      catch {
        case NonFatal(e) =>
          System.err.println(s"Ignoring error while deleting $f: $e")
      }

  def deleteUnlessHandedOff(): Unit =
    if (!handedOff0)
      deleteAll()

  /** Deletes the files on exit, unless they were handed off to the actual kernel by then */
  def deleteOnExit(): this.type = {
    val hook = new Thread("delete-launcher-temp-files") {
      setDaemon(true)
      override def run(): Unit =
        deleteUnlessHandedOff()
    }
    Runtime.getRuntime.addShutdownHook(hook)
    this
  }
}
