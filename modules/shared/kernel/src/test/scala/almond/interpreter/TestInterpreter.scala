package almond.interpreter

import java.nio.charset.StandardCharsets

import almond.interpreter.api.{CommHandler, DisplayData, ExecuteResult, OutputHandler}
import almond.interpreter.input.InputManager
import almond.interpreter.lsp.{LanguageServer, LspCommTarget}
import almond.interpreter.util.CancellableFuture
import almond.logger.LoggerContext
import almond.protocol.{Execute, History, KernelInfo, RawJson}

import scala.concurrent.{Await, Future, Promise}
import scala.concurrent.duration.Duration
import scala.util.Success

final class TestInterpreter extends Interpreter {
  import TestInterpreter._
  def execute(
    code: String,
    storeHistory: Boolean,
    inputManager: Option[InputManager],
    outputHandler: Option[OutputHandler],
    messageOpt: Option[Message[Execute.Request]]
  ): ExecuteResult =
    if (code.startsWith("input:"))
      inputManager match {
        case None =>
          ExecuteResult.Error("input not available")
        case Some(m) =>
          val s = Await.result(
            m.readInput(code.stripPrefix("input:")),
            Duration.Inf
          )
          if (storeHistory)
            count += 1
          ExecuteResult.Success(DisplayData.text("> " + s))
      }
    else if (code.startsWith("comm-open:"))
      commHandlerOpt0 match {
        case None =>
          ExecuteResult.Error("comm not available")
        case Some(h) =>
          val target = code.stripPrefix("comm-open:")
          h.commOpen(target, target, "{}".bytes, "{}".bytes)
          if (storeHistory)
            count += 1
          ExecuteResult.Success()
      }
    else if (code.startsWith("comm-message:"))
      commHandlerOpt0 match {
        case None =>
          ExecuteResult.Error("comm not available")
        case Some(h) =>
          val target = code.stripPrefix("comm-message:")
          h.commMessage(target, """{"a": "b"}""".bytes, "{}".bytes)
          if (storeHistory)
            count += 1
          ExecuteResult.Success()
      }
    else if (code.startsWith("comm-close:"))
      commHandlerOpt0 match {
        case None =>
          ExecuteResult.Error("comm not available")
        case Some(h) =>
          val target = code.stripPrefix("comm-close:")
          h.commClose(target, "{}".bytes, "{}".bytes)
          if (storeHistory)
            count += 1
          ExecuteResult.Success()
      }
    else if (code.startsWith("error-after:")) {
      // waiting a bit, so that the requests sent after this one get queued before it fails
      Thread.sleep(code.stripPrefix("error-after:").toLong)
      ExecuteResult.Error("error")
    }
    else if (code.startsWith("throw:"))
      // like an interpreter crashing while running a cell
      throw new Exception(code.stripPrefix("throw:"))
    else if (code.startsWith("echo-with-metadata:")) {
      if (storeHistory)
        count += 1
      ExecuteResult.Success(
        DisplayData.text(code.stripPrefix("echo-with-metadata:"))
          .withDetailedMetadata(
            Seq("text/plain" -> DisplayData.Value.Json("""{"a": 2}"""))
          )
      )
    }
    else if (code.startsWith("echo:")) {
      val out = code.stripPrefix("echo:")
      if (storeHistory) {
        count += 1
        historyEntries0 = historyEntries0 :+ HistoryEntry(1, count, code, code, Some(out))
      }
      ExecuteResult.Success(DisplayData.text(out))
    }
    else
      ExecuteResult.Error("not input")

  @volatile private var count           = 0
  @volatile private var historyEntries0 = Vector.empty[HistoryEntry]
  def currentLine()                     = count

  override def history(request: History.Request): History.Reply =
    HistoryEntry.reply(historyEntries0, request)

  def kernelInfo() =
    KernelInfo(
      implementation = "test",
      implementation_version = "1.0.0",
      language_info = KernelInfo.LanguageInfo(
        name = "test",
        version = "1.0.0",
        mimetype = "text/plain",
        file_extension = ".test",
        nbconvert_exporter = "script"
      ),
      banner = "Test interpreter"
    )

  override def asyncComplete(code: String, pos: Int) = {

    val res =
      if (code == "cancel") {
        val p = Promise[Completion]()
        CancellableFuture(
          p.future,
          () => p.complete(Success(Completion(0, code.length, Seq("cancelled"))))
        )
      }
      else if (code.startsWith("meta:")) {
        val c = Completion(pos, pos, Seq("sent"), None, RawJson(code.drop("meta:".length).bytes))
        CancellableFuture(Future.successful(c), () => sys.error("should not happen"))
      }
      else if (code.startsWith("word:")) {
        // completes the word before the cursor, by suffixing it with '!'
        val from = code.lastIndexOf(' ', pos - 1) + 1
        val c    = Completion(from, pos, Seq(code.substring(from, pos) + "!"))
        CancellableFuture(Future.successful(c), () => sys.error("should not happen"))
      }
      else
        CancellableFuture(
          Future.successful(Completion(pos, pos, Seq("?"))),
          () => sys.error("should not happen")
        )

    Some(res)
  }

  override def complete(code: String, pos: Int) =
    sys.error("should not be called")

  override def asyncInspect(code: String, pos: Int, detailLevel: Int) = {

    val res =
      if (code == "cancel") {
        val p = Promise[Option[Inspection]]()
        CancellableFuture(
          p.future,
          () =>
            p.complete(
              Success(
                Some(
                  Inspection(Map("cancelled" -> RawJson("true".bytes)))
                )
              )
            )
        )
      }
      else if (code.startsWith("before-cursor:"))
        CancellableFuture(
          Future.successful(
            Some(
              Inspection(Map("text/plain" -> RawJson(s""""${code.take(pos)}"""".bytes)))
            )
          ),
          () => sys.error("should not happen")
        )
      else
        CancellableFuture(
          Future.successful(
            Some(
              Inspection(Map("result" -> RawJson(s""""$code: code"""".bytes)))
            )
          ),
          () => sys.error("should not happen")
        )

    Some(res)
  }

  override def inspect(code: String, pos: Int, detailLevel: Int) =
    sys.error("should not be called")

  override def asyncIsComplete(code: String) = {

    val res =
      if (code == "cancel") {
        val p = Promise[Option[IsCompleteResult]]()
        CancellableFuture(
          p.future,
          () =>
            p.complete(
              Success(
                Some(
                  IsCompleteResult.Invalid
                )
              )
            )
        )
      }
      else
        CancellableFuture(
          Future.successful(
            Some(
              IsCompleteResult.Complete
            )
          ),
          () => sys.error("should not happen")
        )

    Some(res)
  }

  override def isComplete(code: String) =
    sys.error("should not be called")

  private var commHandlerOpt0 = Option.empty[CommHandler]
  override def supportComm    = true
  override def setCommHandler(commHandler: CommHandler): Unit = {
    commHandlerOpt0 = Some(commHandler)
    LspCommTarget.register(echoLanguageServer, commHandler, LoggerContext.nop)
  }

  private var shutdownCalled0 = false

  def shutdownCalled(): Boolean =
    shutdownCalled0
  override def shutdown(): Unit = {
    shutdownCalled0 = true
  }
}

object TestInterpreter {

  implicit class StringBOps(private val s: String) extends AnyVal {
    def bytes: Array[Byte] =
      s.getBytes(StandardCharsets.UTF_8)
  }

  /** Language server sending back the messages it receives */
  val echoLanguageServer: LanguageServer =
    new LanguageServer {
      def session(client: LanguageServer.Client): LanguageServer.Session =
        new LanguageServer.Session {
          def message(message: RawJson): Unit = client.send(message)
          def close(): Unit                   = ()
        }
    }

}
