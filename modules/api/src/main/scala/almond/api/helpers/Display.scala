package almond.api.helpers

import java.io.{BufferedInputStream, IOException}
import java.net.{HttpURLConnection, URL, URLConnection}
import java.nio.file.{Files, Paths}
import java.util.Base64

import almond.display.{HtmlUtils, UpdatableDisplay}
import almond.interpreter.api.DisplayData.ContentType
import almond.interpreter.api.{DisplayData, OutputHandler}

@deprecated("Use almond.display.Data instead", "0.4.1")
final class Display(id: String, contentType: String) {
  def update(content: String)(implicit outputHandler: OutputHandler): Unit =
    outputHandler.updateDisplay(
      DisplayData()
        .add(contentType, content)
        .withId(id)
    )

  override def toString =
    s"$contentType #$id"
}

object Display {

  @deprecated("Use almond.display.UpdatableDisplay.useRandomIds instead", "0.4.1")
  def useRandomIds(): Boolean =
    UpdatableDisplay.useRandomIds()

  @deprecated("Use almond.display.UpdatableDisplay.generateId instead", "0.4.1")
  def newId(): String =
    UpdatableDisplay.generateId()

  @deprecated("Use almond.display.UpdatableDisplay.generateDiv instead", "0.4.1")
  def newDiv(prefix: String = "data-"): String =
    UpdatableDisplay.generateDiv(prefix)

  @deprecated("Use almond.display.Markdown instead", "0.4.1")
  def markdown(content: String)(implicit outputHandler: OutputHandler): Display = {
    val id = UpdatableDisplay.generateId()
    outputHandler.display(
      DisplayData.markdown(content)
        .withId(id)
    )
    new Display(id, DisplayData.ContentType.markdown)
  }

  @deprecated("Use almond.display.Html instead", "0.4.1")
  def html(content: String)(implicit outputHandler: OutputHandler): Display = {
    val id = UpdatableDisplay.generateId()
    outputHandler.display(
      DisplayData.html(content)
        .withId(id)
    )
    new Display(id, DisplayData.ContentType.html)
  }

  @deprecated("Use almond.display.Latex instead", "0.4.1")
  def latex(content: String)(implicit outputHandler: OutputHandler): Display = {
    val id = UpdatableDisplay.generateId()
    outputHandler.display(
      DisplayData.latex(content)
        .withId(id)
    )
    new Display(id, DisplayData.ContentType.latex)
  }

  @deprecated("Use almond.display.Text instead", "0.4.1")
  def text(content: String)(implicit outputHandler: OutputHandler): Display = {
    val id = UpdatableDisplay.generateId()
    outputHandler.display(
      DisplayData.text(content)
        .withId(id)
    )
    new Display(id, DisplayData.ContentType.text)
  }

  @deprecated("Use almond.display.Javascript instead", "0.4.1")
  def js(content: String)(implicit outputHandler: OutputHandler): Unit =
    outputHandler.display(
      DisplayData.js(content)
    )

  @deprecated("Use almond.display.Svg instead", "0.4.1")
  def svg(content: String)(implicit outputHandler: OutputHandler): Display = {
    val id = UpdatableDisplay.generateId()
    outputHandler.display(
      DisplayData.svg(content)
        .withId(id)
    )
    new Display(id, DisplayData.ContentType.svg)
  }

  @deprecated("Use almond.display.Image instead", "0.4.1")
  object Image {

    sealed abstract class Format(val contentType: String) extends Product with Serializable
    case object JPG                                       extends Format(ContentType.jpg)
    case object PNG                                       extends Format(ContentType.png)
    case object GIF                                       extends Format(ContentType.gif)

    private val imageTypes = Set(JPG, PNG, GIF).map(_.contentType)

    private def dimensionMetadata(
      width: Option[String],
      height: Option[String]
    ): Map[String, DisplayData.Value] =
      Map() ++
        width.map(DisplayData.Value.String(_)).map("width" -> _) ++
        height.map(DisplayData.Value.String(_)).map("height" -> _)

    def fromArray(
      content: Array[Byte],
      format: Format,
      width: Option[String] = None,
      height: Option[String] = None,
      id: String = UpdatableDisplay.generateId()
    )(implicit outputHandler: OutputHandler): Display = {
      DisplayData()
        .add(format.contentType, Base64.getEncoder.encodeToString(content))
        .withDetailedMetadata(dimensionMetadata(width, height))
        .withId(id)
        .show()
      new Display(id, format.contentType)
    }

    def fromUrl(
      url: String,
      embed: Boolean = false,
      format: Option[Format] = None,
      width: Option[String] = None,
      height: Option[String] = None,
      id: String = UpdatableDisplay.generateId()
    )(implicit outputHandler: OutputHandler): Display = {
      val connection = new URL(url).openConnection()
      val (contentType, (mimeType, value)) =
        try {
          connection.setConnectTimeout(5000)
          connection.connect()
          val contentType = format.map(_.contentType).getOrElse(connection.getContentType)
          val mimeTypeAndValue = if (embed) {
            if (!imageTypes.contains(contentType))
              throw new IOException("Unknown or unsupported content type: " + contentType)
            val input = new BufferedInputStream(connection.getInputStream)
            val rawImage =
              try Iterator.continually(input.read).takeWhile(_ != -1).map(_.toByte).toArray
              finally input.close()
            contentType -> Base64.getEncoder.encodeToString(rawImage)
          }
          else {
            val dimensionAttrs =
              (width.map("width" -> _).toSeq ++ height.map("height" -> _).toSeq)
                .map { case (k, v) => s"""$k="${HtmlUtils.escape(v)}"""" }
                .mkString(" ")
            ContentType.html -> s"<img src='${HtmlUtils.escape(url)}' $dimensionAttrs/>"
          }
          (contentType, mimeTypeAndValue)
        }
        finally
          connection match {
            case c: HttpURLConnection => c.disconnect()
            case _                    =>
          }
      DisplayData()
        .add(mimeType, value)
        .withDetailedMetadata(dimensionMetadata(width, height))
        .withId(id)
        .show()
      new Display(id, contentType)
    }

    def fromFile(
      path: String,
      format: Option[Format] = None,
      width: Option[String] = None,
      height: Option[String] = None,
      id: String = UpdatableDisplay.generateId()
    )(implicit outputHandler: OutputHandler): Display = {
      val contentType =
        format.map(_.contentType).getOrElse(URLConnection.guessContentTypeFromName(path))
      if (!imageTypes.contains(contentType))
        throw new IOException("Unknown or unsupported content type: " + contentType)
      val imgPath = Paths.get(path)
      val content = Files.readAllBytes(imgPath)
      DisplayData()
        .add(contentType, Base64.getEncoder.encodeToString(content))
        .withDetailedMetadata(dimensionMetadata(width, height))
        .withId(id)
        .show()
      new Display(id, contentType)
    }
  }
}
