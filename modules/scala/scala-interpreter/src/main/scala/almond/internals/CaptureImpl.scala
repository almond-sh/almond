package almond.internals

import java.io.PrintStream
import java.nio.charset.{Charset, StandardCharsets}

final class CaptureImpl(
  inputBufferSize: Int = 1024,
  outputBufferSize: Int = 1024,
  internalCharset: Charset = StandardCharsets.UTF_8,
  mirrorToConsole: Boolean
) extends Capture {

  // not thread-safe

  // Can be read from other threads (user threads, started from a cell, keep printing to out / err),
  // hence the @volatile, and the single reads below
  @volatile private var out0: String => Unit = _
  @volatile private var err0: String => Unit = _

  private val systemOut = System.out
  private val systemErr = System.err

  def originalErr: Option[PrintStream] =
    Some(systemErr)

  val out: PrintStream =
    new FunctionOutputStream(
      inputBufferSize,
      outputBufferSize,
      internalCharset,
      s => {
        val f = out0
        if (f != null) {
          f(s)
          if (mirrorToConsole) systemOut.print(s)
        }
      }
    ).printStream()

  val err: PrintStream =
    new FunctionOutputStream(
      inputBufferSize,
      outputBufferSize,
      internalCharset,
      s => {
        val f = err0
        if (f != null) {
          f(s)
          if (mirrorToConsole) systemErr.print(s)
        }
      }
    ).printStream()

  def apply[T](
    stdout: String => Unit,
    stderr: String => Unit
  )(
    block: => T
  ): T =
    try {
      out0 = stdout
      err0 = stderr

      Console.withOut(out) {
        Console.withErr(err) {
          val oldOut = System.out
          val oldErr = System.err

          try {
            System.setOut(out)
            System.setErr(err)

            block
          }
          finally {
            System.setOut(oldOut)
            System.setErr(oldErr)
          }
        }
      }
    }
    finally {
      // PrintStream auto-flushing doesn't flush bytes written one by one with write(Int)
      // (unless they're new lines), so we flush here what may remain, so that it doesn't
      // get lost or end up in the output of the next block
      out.flush()
      err.flush()
      out0 = null
      err0 = null
    }

}
