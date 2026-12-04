package almond.util

import java.io.{OutputStream, PrintStream}
import java.nio.charset.Charset

/** Console streams of the kernel, whose destination can be changed after they're created
  *
  * The kernel's own console output (its logs, cell output mirrored with `--quiet=false`, …) goes
  * through the streams that `System.out` and `System.err` hold when it starts. Once
  * [[ConsoleStreams.install]] replaced these by those of a `ConsoleStreams`, that output can be
  * sent elsewhere with [[redirect]]. That's useful to code that points file descriptors 1 and 2 at
  * something else, to capture the output of native code: it can keep the kernel's own output out of
  * what it captures.
  *
  * @param initialOut
  *   where `out` writes, unless redirected
  * @param initialErr
  *   where `err` writes, unless redirected
  * @param charset
  *   charset that `out` and `err` encode text with
  */
final class ConsoleStreams(
  initialOut: OutputStream,
  initialErr: OutputStream,
  charset: Charset
) {

  private val out0 = new ConsoleStreams.SwitchableOutputStream(initialOut)
  private val err0 = new ConsoleStreams.SwitchableOutputStream(initialErr)

  val out: PrintStream = new PrintStream(out0, true, charset.name())
  val err: PrintStream = new PrintStream(err0, true, charset.name())

  /** Sends what's written to `out` and `err` to new destinations, until `reset` is called */
  def redirect(newOut: OutputStream, newErr: OutputStream): Unit = {
    out.flush()
    err.flush()
    out0.target = newOut
    err0.target = newErr
  }

  /** Sends what's written to `out` and `err` to their initial destinations again */
  def reset(): Unit =
    redirect(initialOut, initialErr)
}

object ConsoleStreams {

  private final class SwitchableOutputStream(initial: OutputStream) extends OutputStream {
    @volatile var target: OutputStream = initial

    override def write(b: Int): Unit =
      target.write(b)
    override def write(b: Array[Byte], off: Int, len: Int): Unit =
      target.write(b, off, len)
    override def flush(): Unit =
      target.flush()
  }

  /** The charset of the initial `System.out` */
  private def consoleCharset(): Charset =
    Seq("stdout.encoding", "sun.stdout.encoding")
      .iterator
      .flatMap(prop => Option(System.getProperty(prop)).iterator)
      .flatMap { name =>
        try Iterator(Charset.forName(name))
        catch {
          case _: IllegalArgumentException => Iterator.empty
        }
      }
      .take(1)
      .toList
      .headOption
      .getOrElse(Charset.defaultCharset())

  @volatile private var installed0 = Option.empty[ConsoleStreams]

  /** The streams that [[install]] put in place, if it was called */
  def installed: Option[ConsoleStreams] =
    installed0

  /** Replaces `System.out` and `System.err` by redirectable streams, writing to the former ones
    *
    * Meant to be called when the kernel starts, before anything (logger, …) holds on to
    * `System.out` or `System.err`. Does nothing if it was already called.
    */
  def install(): ConsoleStreams =
    synchronized {
      installed0.getOrElse {
        val streams = new ConsoleStreams(System.out, System.err, consoleCharset())
        System.setOut(streams.out)
        System.setErr(streams.err)
        installed0 = Some(streams)
        streams
      }
    }
}
