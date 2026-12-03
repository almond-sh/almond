package almond.display

final class ProgressBar private (
  val label: Option[String],
  val total: Int,
  val progress: Option[Int],
  val htmlWidth: String,
  val textWidth: Int,
  val displayId: String
) extends UpdatableDisplay {

  private def copy(
    label: Option[String] = label,
    total: Int = total,
    progress: Option[Int] = progress,
    htmlWidth: String = htmlWidth,
    textWidth: Int = textWidth
  ): ProgressBar =
    new ProgressBar(label, total, progress, htmlWidth, textWidth, displayId)

  def withLabel(label: String): ProgressBar =
    copy(label = Some(label))
  def withLabel(labelOpt: Option[String]): ProgressBar =
    copy(label = labelOpt)
  def withTotal(total: Int): ProgressBar =
    copy(total = total)
  def withProgress(progress: Int): ProgressBar =
    copy(progress = Some(progress))
  def withProgress(progressOpt: Option[Int]): ProgressBar =
    copy(progress = progressOpt)
  def withHtmlWidth(width: String): ProgressBar =
    copy(htmlWidth = width)
  def withTextWidth(textWidth: Int): ProgressBar =
    copy(textWidth = textWidth)

  private def finalLabelOpt: Option[String] =
    label
      .filter(lab => !lab.contains("{progress}") || progress.nonEmpty)
      .map { lab =>
        lab
          .replace("{progress}", progress.fold("")(_.toString))
          .replace("{total}", total.toString)
      }

  private def html: String = {
    val widthPart    = s"style='width:${HtmlUtils.escape(htmlWidth)}'"
    val progressPart = progress.fold("")(v => s"value='$v'")
    val idPart       = finalLabelOpt.fold("")(_ => s"id='progress-$displayId'")

    val labelPart = finalLabelOpt.fold("") { l =>
      s"<label for='progress-$displayId'>${HtmlUtils.escape(l)}</label><br>"
    }
    val bar = s"""<progress $idPart $widthPart max='$total' $progressPart></progress>"""

    labelPart + bar
  }

  private def text: String = {

    val bar = progress match {
      case None =>
        val ellipsis       = (textWidth - 2).min(3).max(0)
        val remaining      = (textWidth - 2 - ellipsis).max(0)
        val remainingLeft  = remaining / 2
        val remainingRight = remaining - remainingLeft
        "[" + (" " * remainingLeft) + ("." * ellipsis) + (" " * remainingRight) + "]"
      case Some(p) =>
        val remaining = (textWidth - 2).max(0)
        // like the HTML <progress> element, treat a non-positive total as 1,
        // and clamp progress between 0 and total
        val total0 = total.max(1).toLong
        val filled = ((p.toLong.max(0L).min(total0) * remaining) / total0).toInt
        val empty  = remaining - filled
        "[" + ("#" * filled) + (" " * empty) + "]"
    }

    finalLabelOpt.fold("")(_ + System.lineSeparator()) +
      bar
  }

  def data(): Map[String, String] =
    Map(
      Text.mimeType -> text,
      Html.mimeType -> html
    )

  override def toString: String =
    "ProgressBar(" + progress.fold("")(p => s"$p, ") + total + ")" +
      label.fold("")(l => s".withLabel(${Display.literal(l)})")

}

object ProgressBar {
  def apply(total: Int): ProgressBar =
    new ProgressBar(None, total, None, "60ex", 60, UpdatableDisplay.generateId())
  def apply(progress: Int, total: Int): ProgressBar =
    new ProgressBar(None, total, Some(progress), "60ex", 60, UpdatableDisplay.generateId())
}
