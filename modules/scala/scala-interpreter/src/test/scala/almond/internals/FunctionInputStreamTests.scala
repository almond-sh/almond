package almond.internals

import java.nio.charset.Charset
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}

import utest._

object FunctionInputStreamTests extends TestSuite {

  private def stream(chunks: String*): FunctionInputStream =
    streamWithCharset(UTF_8, chunks: _*)

  private def streamWithCharset(charset: Charset, chunks: String*): FunctionInputStream = {
    val it = chunks.iterator
    new FunctionInputStream(charset, if (it.hasNext) Some(it.next()) else None)
  }

  val tests = Tests {
    test("single byte read of non-ASCII input") {
      val input    = "a\u00e9\u20ac"
      val expected = input.getBytes(UTF_8).toSeq.map(_ & 0xff) :+ -1
      val is       = stream("", input)
      val read     = Iterator.continually(is.read()).take(expected.length).toVector
      assert(read == expected)
      assert(read.init.forall(b => b >= 0 && b <= 255))
    }
    test("encode input with the passed charset") {
      val input = "a\u00e9"
      val is    = streamWithCharset(ISO_8859_1, input)
      val buf   = new Array[Byte](16)
      val n     = is.read(buf, 0, buf.length)
      assert(n == 2)
      assert(buf.take(n).toSeq == input.getBytes(ISO_8859_1).toSeq)
      assert(is.read() == -1)
    }
  }
}
