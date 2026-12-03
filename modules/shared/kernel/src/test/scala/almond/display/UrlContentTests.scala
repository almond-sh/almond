package almond.display

import java.net.{InetAddress, InetSocketAddress, URL}
import java.nio.charset.StandardCharsets

import com.sun.net.httpserver.HttpServer
import utest._

object UrlContentTests extends TestSuite {

  // Serves body at /, with the passed Content-Type header (none if contentType is None)
  private def withServer[T](contentType: Option[String], body: Array[Byte])(f: URL => T): T = {
    val server =
      HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress, 0), 0)
    server.createContext(
      "/",
      exchange => {
        for (value <- contentType)
          exchange.getResponseHeaders.add("Content-Type", value)
        exchange.sendResponseHeaders(200, body.length.toLong)
        val os = exchange.getResponseBody
        try os.write(body)
        finally os.close()
      }
    )
    server.start()
    try f(new URL(s"http://127.0.0.1:${server.getAddress.getPort}/"))
    finally server.stop(0)
  }

  val tests = Tests {

    test("TextDisplay") {
      val text = "café"

      def content(contentType: Option[String], charset: java.nio.charset.Charset): String =
        withServer(contentType, text.getBytes(charset))(TextDisplay.urlContent)

      test("no content type") {
        assert(content(None, StandardCharsets.UTF_8) == text)
      }
      test("no charset") {
        assert(content(Some("text/plain"), StandardCharsets.UTF_8) == text)
      }
      test("charset") {
        val res = content(Some("text/plain; charset=ISO-8859-1"), StandardCharsets.ISO_8859_1)
        assert(res == text)
      }
      test("quoted charset") {
        val res = content(Some("text/plain; Charset=\"ISO-8859-1\""), StandardCharsets.ISO_8859_1)
        assert(res == text)
      }
      test("invalid charset") {
        val res = content(Some("text/plain; charset=a/b"), StandardCharsets.UTF_8)
        assert(res == text)
      }
      test("unknown charset") {
        val res = content(Some("text/plain; charset=foo-unknown"), StandardCharsets.UTF_8)
        assert(res == text)
      }
    }

    test("Image") {
      // 1x1 GIF
      val gif = java.util.Base64.getDecoder.decode(
        "R0lGODlhAQABAIAAAP///wAAACH5BAEAAAAALAAAAAABAAEAAAICRAEAOw=="
      )

      def data(contentType: Option[String]): Map[String, String] =
        withServer(contentType, gif)(url => Image.from(url).withEmbed().data())

      val expected = Map("image/gif" -> java.util.Base64.getEncoder.encodeToString(gif))

      test("content type") {
        assert(data(Some("image/gif")) == expected)
      }
      test("content type with parameters") {
        assert(data(Some("Image/GIF; charset=binary")) == expected)
      }
      test("no content type") {
        assert(data(None) == expected)
      }
      test("unsupported content type") {
        val ex = assertThrows[java.io.IOException](data(Some("image/svg+xml")))
        assert(ex.getMessage.contains("image/svg+xml"))
      }
    }
  }
}
