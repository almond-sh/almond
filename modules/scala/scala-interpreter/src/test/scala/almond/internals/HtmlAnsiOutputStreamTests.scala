package almond.internals

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

import utest._

object HtmlAnsiOutputStreamTests extends TestSuite {

  private def toHtml(text: String): String = {
    val baos = new ByteArrayOutputStream
    val haos = new HtmlAnsiOutputStream(baos)
    haos.write(text.getBytes(StandardCharsets.UTF_8))
    haos.close()
    baos.toString("UTF-8")
  }

  val tests = Tests {
    test("escape") {
      assert(toHtml("a < b & \"c\" > d") == "a &lt; b &amp; &quot;c&quot; &gt; d")
    }
    test("colors") {
      val res = toHtml("a \u001b[31mred\u001b[0m b")
      val expected =
        "a <span style=\"color: red\"><span class=\"ansi-red-fg\">red</span></span> b"
      assert(res == expected)
    }
    test("non-ASCII") {
      val res = toHtml("\u00e9t\u00e9 \u001b[31m\u65e5\u672c\u001b[0m \ud83d\ude00")
      val expected =
        "\u00e9t\u00e9 <span style=\"color: red\"><span class=\"ansi-red-fg\">\u65e5\u672c</span></span> \ud83d\ude00"
      assert(res == expected)
    }
    test("conceal") {
      val res = toHtml("a \u001b[8msecret\u001b[0m b \u001b[8mother\u001b[28m c")
      val expected =
        "a <span style=\"visibility: hidden\">secret</span> b " +
          "<span style=\"visibility: hidden\">other</span> c"
      assert(res == expected)
    }
    test("independent streams") {
      // each stream must get its own processor, writing to its own output
      val baos1 = new ByteArrayOutputStream
      val baos2 = new ByteArrayOutputStream
      val haos1 = new HtmlAnsiOutputStream(baos1)
      val haos2 = new HtmlAnsiOutputStream(baos2)
      haos1.write("\u001b[31mone".getBytes(StandardCharsets.UTF_8))
      haos2.write("\u001b[32mtwo".getBytes(StandardCharsets.UTF_8))
      haos1.close()
      haos2.close()
      val res1 = baos1.toString("UTF-8")
      val res2 = baos2.toString("UTF-8")
      assert(res1 == "<span style=\"color: red\"><span class=\"ansi-red-fg\">one</span></span>")
      assert(
        res2 == "<span style=\"color: rgb(0, 187, 0)\"><span class=\"ansi-green-fg\">two</span></span>"
      )
    }
  }

}
