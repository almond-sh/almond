package almond

import java.util.concurrent.Executors

import almond.channels.{Channel, Message => RawMessage}
import almond.interpreter.{KernelSession, Message}
import almond.interpreter.messagehandlers.MessageHandler
import almond.logger.{Level, LoggerContext}
import almond.protocol.{Header, RawJson}
import almond.protocol.custom.Format
import almond.util.ThreadUtil.daemonThreadFactory
import cats.effect.IO
import cats.effect.unsafe.IORuntime
import com.github.plokhotnyuk.jsoniter_scala.core.{readFromArray, writeToArray}
import utest._

import java.nio.charset.StandardCharsets

import scala.collection.immutable.ListMap
import scala.concurrent.ExecutionContext
import almond.protocol.Status

object ScalafmtTests extends TestSuite {

  val fmtPool =
    ExecutionContext.fromExecutorService(coursier.cache.internal.ThreadUtil.fixedThreadPool(1))

  val queueEc = ExecutionContext.fromExecutorService(
    Executors.newSingleThreadExecutor(daemonThreadFactory("test-queue"))
  )

  override def utestAfterAll(): Unit = {
    fmtPool.shutdown()
    queueEc.shutdown()
  }

  def logCtx = almond.testkit.TestLogging.logCtx

  private def messages(
    scalafmt: Scalafmt,
    request: Format.Request
  ): Seq[(Channel, Message[RawJson])] =
    allMessages(scalafmt.messageHandler, request).filter {
      case (Channel.Publish, m) if m.header.msg_type == Status.messageType.messageType => false
      case _                                                                           => true
    }

  private def allMessages(
    handler: MessageHandler,
    request: Format.Request
  ): Seq[(Channel, Message[RawJson])] = {
    val msg = Message(
      Header.random("jovian", Format.requestType),
      RawJson(writeToArray(request))
    )
    handler.handle(Channel.Requests, msg) match {
      case None          => sys.error("format request left untouched")
      case Some(Left(e)) => throw new Exception("Error testing format request", e)
      case Some(Right(stream)) =>
        stream
          .compile
          .toVector
          .unsafeRunSync()(IORuntime.global)
          .map {
            case (c, m) =>
              val decoded = Message.parse[RawJson](m) match {
                case Left(e)   => throw new Exception(s"Error decoding $m", e)
                case Right(m0) => m0
              }
              (c, decoded)
          }
    }
  }

  private def endsWithFormatReply(messages: Seq[(Channel, Message[RawJson])])
    : Seq[(Channel, Message[RawJson])] = {
    assert(messages.nonEmpty)
    // FIXME Could publish / request messages be out-of-order here?
    val (responseChannel, response) = messages.last
    assert(responseChannel == Channel.Requests)
    assert(response.header.msg_type == Format.replyType.messageType)
    messages.init
  }

  private def onlyFormatResponses(messages: Seq[(Channel, Message[RawJson])])
    : Map[String, Format.Response] =
    messages
      .map {
        case (Channel.Publish, m) if m.header.msg_type == Format.responseType.messageType =>
          val resp = readFromArray[Format.Response](m.content.value)
          resp.key -> resp
        case (c, m) =>
          sys.error(s"Unexpected message ${m.header.msg_type} on channel $c ($m)")
      }
      .toMap

  val snippet1 =
    """def f(  n    :Int):    String
      |          =
      |   (                                     n+           1)                   .
      |                 toString
      |""".stripMargin
  val formattedSnippet1 =
    """def f(n: Int): String =
      |  (n + 1).toString""".stripMargin

  val snippet2 =
    """def g (n :Int) :String=
      |    ( n  +  2 ). toString
      |""".stripMargin
  val formattedSnippet2 =
    """def g(n: Int): String =
      |  (n + 2).toString""".stripMargin

  val scalafmt = new Scalafmt(
    fmtPool,
    queueEc,
    logCtx,
    KernelSession.create(),
    "scala3"
  )

  private def formatOne(code: String, conf: String = "{}"): Format.Response = {
    val request = Format.Request(
      ListMap("cmd1" -> code),
      RawJson(conf.getBytes(StandardCharsets.UTF_8))
    )
    val processMessages = endsWithFormatReply(messages(scalafmt, request))
    assert(processMessages.length == 1)
    val resp = onlyFormatResponses(processMessages).getOrElse(
      "cmd1",
      sys.error("No data for key 'cmd1' in response")
    )
    assert(resp.initial_code == code)
    resp
  }

  val longLine = "val list = List(1, 2, 3, 4, 5, 6)"

  val tests = Tests {

    test("empty") {
      val request         = Format.Request(ListMap())
      val messages0       = messages(scalafmt, request)
      val processMessages = endsWithFormatReply(messages0)
      assert(processMessages.isEmpty)
    }

    test("simple") {
      val initialCode  = snippet1
      val expectedCode = formattedSnippet1

      val request = Format.Request(ListMap(
        "cmd1" -> initialCode
      ))
      val messages0       = messages(scalafmt, request)
      val processMessages = endsWithFormatReply(messages0)
      assert(processMessages.length == 1)
      val formattedCodeMap = onlyFormatResponses(processMessages)
      println(formattedCodeMap)

      val resp = formattedCodeMap.getOrElse(
        "cmd1",
        sys.error("No data for key 'cmd1' in response")
      )
      assert(resp.initial_code == initialCode)
      val formattedCode = resp.code.getOrElse {
        sys.error(s"Formatting failed (no formatted code in response for input '$snippet1')")
      }
      assert(formattedCode == expectedCode)
    }

    test("multiple cells") {
      val request = Format.Request(ListMap(
        "cmd1" -> snippet1,
        "cmd2" -> snippet2
      ))
      val messages0       = messages(scalafmt, request)
      val processMessages = endsWithFormatReply(messages0)
      assert(processMessages.length == 2)
      val formattedCodeMap = onlyFormatResponses(processMessages)
      println(formattedCodeMap)

      val resp1 = formattedCodeMap.getOrElse(
        "cmd1",
        sys.error("No data for key 'cmd1' in response")
      )
      assert(resp1.initial_code == snippet1)
      val formattedCode1 = resp1.code.getOrElse {
        sys.error(s"Formatting failed (no formatted code in response for input '$snippet1')")
      }
      if (formattedCode1 != formattedSnippet1) {
        def explicitCrLf(input: String): String =
          input
            .replace("\r", "\\r\r")
            .replace("\n", "\\n\n")
            .replace("\\r\r\\n\n", "\\r\\n\r\n")
        pprint.err.log(explicitCrLf(snippet1))
        pprint.err.log(explicitCrLf(formattedCode1))
        pprint.err.log(explicitCrLf(formattedSnippet1))
      }
      assert(formattedCode1 == formattedSnippet1)

      val resp2 = formattedCodeMap.getOrElse(
        "cmd2",
        sys.error("No data for key 'cmd2' in response")
      )
      assert(resp2.initial_code == snippet2)
      val formattedCode2 = resp2.code.getOrElse {
        sys.error(s"Formatting failed (no formatted code in response for input '$snippet2')")
      }
      assert(formattedCode2 == formattedSnippet2)
    }

    test("configuration") {
      val default = formatOne(longLine)
      assert(default.code == Some(longLine))
      assert(default.error.isEmpty)

      val narrow = formatOne(longLine, """{"maxColumn": 20}""")
      assert(narrow.error.isEmpty)
      val narrowCode = narrow.code.getOrElse(sys.error("Formatting failed"))
      assert(narrowCode != longLine)
      assert(narrowCode.linesIterator.forall(_.length <= 20))
    }

    test("configuration with dotted keys") {
      val code    = "def f(a: Int) = { a + 1 }"
      val default = formatOne(code)
      val nested  = formatOne(code, """{"rewrite": {"rules": ["RedundantBraces"]}}""")
      val dotted  = formatOne(code, """{"rewrite.rules": ["RedundantBraces"]}""")
      assert(default.code == Some(code))
      assert(nested.code == Some("def f(a: Int) = a + 1"))
      assert(dotted.code == nested.code)
    }

    test("invalid code") {
      val resp = formatOne("val broken = (")
      assert(resp.code.isEmpty)
      assert(resp.error.exists(_.nonEmpty))
    }

    test("statuses") {
      def statuses(isExecuting: Boolean): Seq[String] =
        allMessages(
          scalafmt.messageHandler(IO.pure(isExecuting)),
          Format.Request(ListMap("cmd1" -> snippet1))
        ).collect {
          case (Channel.Publish, m) if m.header.msg_type == Status.messageType.messageType =>
            readFromArray(m.content.value)(Status.codec).execution_state
        }
      assert(statuses(isExecuting = false) == Seq("busy", "idle"))
      // publishing an idle status while a cell is running would wrongly report the kernel as idle
      assert(statuses(isExecuting = true).isEmpty)
    }

    test("invalid configuration") {
      val resp = formatOne(longLine, """{"maxColumn": "nope"}""")
      assert(resp.code.isEmpty)
      assert(resp.error.exists(_.contains("maxColumn")))
    }

  }

}
