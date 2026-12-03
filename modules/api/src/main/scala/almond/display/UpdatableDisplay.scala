package almond.display

import java.util.{Locale, UUID}
import java.util.concurrent.atomic.AtomicInteger

import almond.interpreter.api.{DisplayData, OutputHandler}

trait UpdatableDisplay extends Display {
  def displayId: String
  override def displayData(): DisplayData =
    DisplayData()
      .withDetailedData(data().map { case (k, v) => (k, DisplayData.Value.String(v)) })
      .withDetailedMetadata(metadata().map { case (k, v) => (k, DisplayData.Value.String(v)) })
      .withId(displayId)
  protected def emptyDisplayData(): DisplayData =
    UpdatableDisplay.emptied(displayData())

  def update()(implicit output: OutputHandler): Unit =
    output.updateDisplay(displayData())

  def clear()(implicit output: OutputHandler): Unit =
    output.updateDisplay(emptyDisplayData())
}

object UpdatableDisplay {

  /** `data`, with the same MIME types, but empty values */
  private[display] def emptied(data: DisplayData): DisplayData =
    data.withDetailedData(data.detailedData.mapValues(_ => DisplayData.Value.String("")).toMap)

  private lazy val useRandomIds0: Boolean =
    Option(System.getenv("ALMOND_USE_RANDOM_IDS"))
      .orElse(sys.props.get("almond.ids.random"))
      .forall(s => s == "1" || s.toLowerCase(Locale.ROOT) == "true")

  def useRandomIds(): Boolean =
    useRandomIds0

  private val idCounter  = new AtomicInteger
  private val divCounter = new AtomicInteger

  def generateId(): String =
    if (useRandomIds())
      UUID.randomUUID().toString
    else
      idCounter.incrementAndGet().toString

  def generateDiv(prefix: String = "data-"): String =
    prefix + {
      if (useRandomIds())
        UUID.randomUUID().toString
      else
        divCounter.incrementAndGet().toString
    }

}
