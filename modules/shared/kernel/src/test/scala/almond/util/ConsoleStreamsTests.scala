package almond.util

import almond.logger.{Level, LoggerContext}

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

import utest._

object ConsoleStreamsTests extends TestSuite {

  private def text(baos: ByteArrayOutputStream): String =
    new String(baos.toByteArray, StandardCharsets.UTF_8).replace("\r\n", "\n")

  val tests = Tests {

    test("redirect and reset") {
      val initialOut = new ByteArrayOutputStream
      val initialErr = new ByteArrayOutputStream
      val streams    = new ConsoleStreams(initialOut, initialErr, StandardCharsets.UTF_8)

      // like the kernel logger, that holds on to the System.err of when it's created
      val log = LoggerContext.printStream(Level.Warning, streams.err, colored = false)
        .apply(getClass)

      streams.out.println("out 1")
      log.warn("log 1")

      val newOut = new ByteArrayOutputStream
      val newErr = new ByteArrayOutputStream
      streams.redirect(newOut, newErr)

      streams.out.println("out 2 é")
      log.warn("log 2")

      streams.reset()

      streams.out.println("out 3")
      log.warn("log 3")

      assert(text(initialOut) == "out 1\nout 3\n")
      assert(text(newOut) == "out 2 é\n")

      val initialErr0 = text(initialErr)
      val newErr0     = text(newErr)
      assert(initialErr0.contains("log 1"))
      assert(initialErr0.contains("log 3"))
      assert(!initialErr0.contains("log 2"))
      assert(newErr0.contains("log 2"))
      assert(!newErr0.contains("log 1"))
    }

  }

}
