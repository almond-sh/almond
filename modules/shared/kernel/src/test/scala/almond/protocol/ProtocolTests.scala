package almond.protocol

import com.github.plokhotnyuk.jsoniter_scala.core._
import utest._

object ProtocolTests extends TestSuite {

  val tests = Tests {
    test("kernel_spec") {
      test("env serialized as JSON object not array") {
        // Regression test for https://github.com/almond-sh/almond/issues/1499:
        // env must be a JSON object (dict) not a JSON array, because Jupyter's
        // KernelSpec requires env to be a dict.
        val spec = KernelSpec(
          argv = List("java", "--connection-file", "{connection_file}"),
          display_name = "Scala",
          language = "scala",
          env = ActualMap(Map("COURSIER_REPOSITORIES" -> "repo-dummy"))
        )
        val json = writeToString(spec)
        assert(json.contains(""""env":{"COURSIER_REPOSITORIES":"repo-dummy"}"""))
        val decoded = readFromString(json)(KernelSpec.codec)
        assert(decoded == spec)
      }
      test("kernel_protocol_version") {
        val spec = KernelSpec(
          argv = List("java", "--connection-file", "{connection_file}"),
          display_name = "Scala",
          language = "scala"
        )
        assert(!writeToString(spec).contains("kernel_protocol_version"))
        val spec0 = spec.copy(kernel_protocol_version = Some("5.5"))
        val json  = writeToString(spec0)
        assert(json.contains(""""kernel_protocol_version":"5.5""""))
        assert(readFromString(json)(KernelSpec.codec) == spec0)
      }
    }
    test("history_request") {
      test("simple") {
        val input  = """{"raw":true,"output":false,"hist_access_type":"tail","n":1000}"""
        val result = readFromString(input)(History.requestCodec)
        val expected = History.Request(
          output = false,
          raw = true,
          hist_access_type = History.AccessType.Tail,
          n = Some(1000)
        )
        assert(result == expected)
      }
    }

    test("comm_msg") {
      test("no leading whitespace in data") {
        // like what Python's json module writes
        val input  = """{"comm_id": "a", "data":  {"n": 1}}"""
        val result = readFromString(input)(Comm.messageCodec)
        assert(result.data.toString == """{"n": 1}""")
      }
    }

    test("is_complete_reply") {
      test("indent for incomplete code") {
        val json = writeToString(IsComplete.Reply("incomplete", Some("  ")))
        assert(json == """{"status":"incomplete","indent":"  "}""")
      }
      test("no indent otherwise") {
        val json = writeToString(IsComplete.Reply("complete"))
        assert(json == """{"status":"complete"}""")
      }
    }

    test("complete_reply") {
      test("preserve matches field in json reply even if no match found") {
        val reply = Complete.Reply(
          matches = Nil,
          cursor_start = 0,
          cursor_end = 7,
          metadata = RawJson.emptyObj
        )
        val json = writeToString(reply)
        assert(json.contains(""""matches":[]"""))
      }
    }

    test("replies have a status") {
      val okStatus = """"status":"ok""""
      test("shutdown_reply") {
        val json = writeToString(Shutdown.Reply(restart = false))(Shutdown.replyCodec)
        assert(json == """{"restart":false,"status":"ok"}""")
      }
      test("interrupt_reply") {
        val json = writeToString(Interrupt.Reply())(Interrupt.replyCodec)
        assert(json == """{"status":"ok"}""")
      }
      test("history_reply") {
        val simple = writeToString[History.Reply](History.Reply.Simple(Nil))(History.replyCodec)
        assert(simple == """{"history":[],"status":"ok"}""")
        assert(readFromString(simple)(History.replyCodec) == History.Reply.Simple(Nil))

        val nonEmptySimple = History.Reply.Simple(List((1, 1, "val a = 1"), (1, 2, "val b = 2")))
        val simpleJson     = writeToString[History.Reply](nonEmptySimple)(History.replyCodec)
        assert(readFromString(simpleJson)(History.replyCodec) == nonEmptySimple)

        val withOutputReply = History.Reply.WithOutput(List((1, 2, ("in", "out"))))
        val withOutput      = writeToString[History.Reply](withOutputReply)(History.replyCodec)
        assert(withOutput.contains(okStatus))
        assert(readFromString(withOutput)(History.replyCodec) == withOutputReply)
      }
      test("comm_info_reply") {
        val json = writeToString(CommInfo.Reply(Map.empty[String, CommInfo.Info]))(
          CommInfo.replyCodec
        )
        assert(json == """{"comms":{},"status":"ok"}""")
      }
      test("connect_reply") {
        val json = writeToString(Connect.Reply(1, 2, 3, 4, 5))(Connect.replyCodec)
        assert(
          json ==
            """{"shell_port":1,"iopub_port":2,"stdin_port":3,"hb_port":4,"control_port":5,"status":"ok"}"""
        )
      }
    }

    test("execute_reply") {
      test("preserve empty user_expressions field in json reply") {
        val reply: Execute.Reply = Execute.Reply.Success(1, Map.empty, Nil)
        val json                 = writeToString(reply)(Execute.replyCodec)
        assert(json.contains(""""user_expressions":{}"""))
        val decoded = readFromString(json)(Execute.replyCodec)
        assert(decoded == reply)
      }
      test("preserve empty traceback field in errored json reply") {
        val reply: Execute.Reply = Execute.Reply.Error("Error", "oops", Nil, 1)
        val json                 = writeToString(reply)(Execute.replyCodec)
        assert(json.contains(""""traceback":[]"""))
        val decoded = readFromString(json)(Execute.replyCodec)
        assert(decoded == reply)
      }
    }

    test("error") {
      test("preserve empty traceback field") {
        val error = Execute.Error("Error", "oops", Nil)
        val json  = writeToString(error)(Execute.errorCodec)
        assert(json == """{"ename":"Error","evalue":"oops","traceback":[]}""")
        val decoded = readFromString(json)(Execute.errorCodec)
        assert(decoded == error)
      }
      test("read error without traceback") {
        val decoded = readFromString("""{"ename":"Error","evalue":"oops"}""")(Execute.errorCodec)
        assert(decoded == Execute.Error("Error", "oops", Nil))
      }
    }

    test("kernel_info_reply") {
      val info = KernelInfo(
        implementation = "test",
        implementation_version = "0.1",
        language_info = KernelInfo.LanguageInfo(
          name = "test",
          version = "0.1",
          mimetype = "text/x-test",
          file_extension = ".test",
          nbconvert_exporter = "script"
        ),
        banner = "Test kernel"
      )
      val json = writeToString(info)
      test("protocol version") {
        assert(json.contains(""""protocol_version":"5.5""""))
      }
      test("empty supported_features") {
        assert(json.contains(""""supported_features":[]"""))
      }
      test("no help_links if empty") {
        assert(!json.contains("help_links"))
        assert(!json.contains("pygments_lexer"))
      }
      test("read reply without supported_features") {
        val json0   = json.replace(""","supported_features":[]""", "")
        val decoded = readFromString(json0)(KernelInfo.codec)
        assert(decoded == info)
      }
      test("lsp") {
        assert(!json.contains("lsp"))
        val info0 = info.copy(
          supported_features = List("lsp"),
          lsp = Some(KernelInfo.Lsp(
            cell_separator_prefix = Some("//!!"),
            document_roots = List("/tmp/session"),
            document_languages = List("scala", "java")
          ))
        )
        val json0 = writeToString(info0)
        assert(
          json0.contains(
            """"lsp":{"cell_separator_prefix":"//!!","document_roots":["/tmp/session"],""" +
              """"document_languages":["scala","java"]}"""
          )
        )
        assert(readFromString(json0)(KernelInfo.codec) == info0)
      }
    }
  }

}
