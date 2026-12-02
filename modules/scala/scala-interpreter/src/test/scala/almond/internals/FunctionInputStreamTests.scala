package almond.internals

import java.nio.charset.StandardCharsets.UTF_8

import utest._

object FunctionInputStreamTests extends TestSuite {

  private def stream(chunks: String*): FunctionInputStream = {
    val it = chunks.iterator
    new FunctionInputStream(UTF_8, if (it.hasNext) Some(it.next()) else None)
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
  }
}
