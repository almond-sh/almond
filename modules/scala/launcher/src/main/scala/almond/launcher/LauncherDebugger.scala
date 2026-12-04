package almond.launcher

import almond.interpreter.Debugger
import almond.protocol.RawJson
import com.github.plokhotnyuk.jsoniter_scala.core._
import com.github.plokhotnyuk.jsoniter_scala.macros._

import java.io.File

import scala.concurrent.Future
import scala.util.Try

/** Answers the requests of the Jupyter debugger protocol until the actual kernel starts
  *
  * Front-ends send a `debugInfo` request as soon as they connect to a kernel whose spec says it
  * supports debugging, and only enable their debugger once they get a reply. We reply that
  * debugging isn't started, and fail other requests, as there's nothing to debug until a cell runs
  * in the actual kernel, which answers all debug requests from then on.
  */
object LauncherDebugger extends Debugger {

  def setEventHandler(handler: RawJson => Unit): Unit = ()

  def request(request: RawJson): Future[RawJson] =
    Future.fromTry(Try(process(request)))

  private def process(request: RawJson): RawJson = {
    val req = readFromArray(request.value)(requestCodec)
    val (success, message, body) = req.command match {
      case "debugInfo" =>
        (true, None, RawJson(writeToArray(debugInfo)(debugInfoCodec)))
      case _ =>
        (
          false,
          Some("The debugger can be enabled once the kernel has started, after running a cell"),
          RawJson.emptyObj
        )
    }
    val resp = Response(req.seq, "response", req.seq, success, req.command, message, body)
    RawJson(writeToArray(resp)(responseCodec))
  }

  private final case class Request(seq: Int = 0, command: String = "")
  private val requestCodec: JsonValueCodec[Request] = JsonCodecMaker.make

  private final case class Response(
    seq: Int,
    `type`: String,
    request_seq: Int,
    success: Boolean,
    command: String,
    message: Option[String],
    body: RawJson
  )
  private val responseCodec: JsonValueCodec[Response] = JsonCodecMaker.make

  private final case class DebugInfo(
    isStarted: Boolean,
    hashMethod: String,
    hashSeed: Long,
    tmpFilePrefix: String,
    tmpFileSuffix: String,
    breakpoints: List[RawJson],
    stoppedThreads: List[Long],
    richRendering: Boolean,
    exceptionPaths: List[String],
    copyToGlobals: Boolean
  )
  private val debugInfoCodec: JsonValueCodec[DebugInfo] =
    JsonCodecMaker.makeWithRequiredCollectionFields

  // Front-ends get the actual values of the actual kernel (where the files of cells are, …) from
  // its own debugInfo response, when they start debugging
  private def debugInfo = DebugInfo(
    isStarted = false,
    hashMethod = "Murmur2",
    hashSeed = 0xc70f6907L,
    tmpFilePrefix = sys.props.getOrElse("java.io.tmpdir", ".").stripSuffix(File.separator) +
      File.separator,
    tmpFileSuffix = ".sc",
    breakpoints = Nil,
    stoppedThreads = Nil,
    richRendering = false,
    exceptionPaths = List("Java Exceptions"),
    copyToGlobals = false
  )
}
