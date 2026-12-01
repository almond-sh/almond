package almond.display

import java.io.{ByteArrayOutputStream, InputStream}
import java.net.{HttpURLConnection, URL, URLConnection}
import java.nio.charset.{Charset, StandardCharsets}
import java.util.Locale

import almond.interpreter.api.DisplayData

import scala.util.Try

abstract class TextDisplay extends UpdatableDisplay {

  def contentOrUrl: Either[URL, String]

  def content: Option[String] = contentOrUrl.toOption
  def url: Option[URL]        = contentOrUrl.left.toOption

  def finalContent: String =
    contentOrUrl match {
      case Left(url) =>
        TextDisplay.urlContent(url)
      case Right(c) => c
    }

  def withContent(code: String): UpdatableDisplay
  def withUrl(url: String): UpdatableDisplay

  // Not fetching the content of URLs, only to replace it with empty strings
  override protected def emptyDisplayData(): DisplayData =
    contentOrUrl match {
      case Left(_) =>
        UpdatableDisplay.emptied(withContent("").displayData().withId(displayId))
      case Right(_) =>
        super.emptyDisplayData()
    }

  // like the code creating this display, e.g. Html("<b>foo</b>") or Html.from("https://…"),
  // so that variables holding displays print nicely (variable inspector, …)
  override def toString: String = {
    val name = getClass.getSimpleName
    contentOrUrl match {
      case Left(url) => s"$name.from(${Display.literal(url.toString)})"
      case Right(c)  => s"$name(${Display.literal(c)})"
    }
  }

}

object TextDisplay {

  type Builder[T] = Display.Builder[String, T]

  private[almond] def readFully(is: InputStream): Array[Byte] = {

    val buffer = new ByteArrayOutputStream
    val data   = Array.ofDim[Byte](16384)

    var nRead = 0
    while ({
      nRead = is.read(data, 0, data.length)
      nRead != -1
    })
      buffer.write(data, 0, nRead)

    buffer.flush()
    buffer.toByteArray
  }

  // Content-Type header values look like "text/html; charset=utf-8", and may lack a charset
  // parameter, quote its value, or have a charset name that's invalid or unsupported here
  private[almond] def charsetFromContentType(contentType: String): Option[Charset] =
    contentType
      .split(';')
      .iterator
      .drop(1)
      .map(_.trim)
      .find(_.toLowerCase(Locale.ROOT).startsWith("charset="))
      .map(_.drop("charset=".length).trim.stripPrefix("\"").stripSuffix("\""))
      .flatMap(name => Try(Charset.forName(name)).toOption)

  def urlContent(url: URL): String = {

    var conn: URLConnection = null
    val (rawContent, charsetOpt) =
      try {
        conn = url.openConnection()
        conn.setConnectTimeout(5000) // allow users to tweak that?
        // timeout of individual reads, so that a stalled server doesn't hang the cell forever
        conn.setReadTimeout(30000)
        val b = readFully(conn.getInputStream)
        val charsetOpt0 = conn match {
          case conn0: HttpURLConnection =>
            Option(conn0.getContentType).flatMap(charsetFromContentType)
          case _ =>
            None
        }
        (b, charsetOpt0)
      }
      finally
        if (conn != null) {
          Try(conn.getInputStream.close())
          conn match {
            case conn0: HttpURLConnection =>
              Try(conn0.getErrorStream.close())
              Try(conn0.disconnect())
            case _ =>
          }
        }

    new String(rawContent, charsetOpt.getOrElse(StandardCharsets.UTF_8))
  }
}
