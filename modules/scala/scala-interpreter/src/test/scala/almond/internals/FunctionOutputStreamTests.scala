package almond.internals

import java.nio.charset.StandardCharsets
import utest._

object FunctionOutputStreamTests extends TestSuite {

  val tests = Tests {
    test("invalid UTF-8") {
      val output = new StringBuilder
      val stream = new FunctionOutputStream(16, 16, StandardCharsets.UTF_8, output.append(_))

      stream.write(Array[Byte]('a', 0xff.toByte, 'b'))
      stream.flush()
      stream.write("cd".getBytes(StandardCharsets.UTF_8))
      stream.flush()
      // more than the input buffer size, to check the stream doesn't get stuck
      for (_ <- 1 to 3) {
        stream.write("0123456789".getBytes(StandardCharsets.UTF_8))
        stream.flush()
      }

      val expected = "a�bcd" + "0123456789" * 3
      assert(output.toString == expected)
    }
  }

}
