package almond

import almond.protocol.Header
import com.github.plokhotnyuk.jsoniter_scala.core._
import utest._

import java.nio.charset.StandardCharsets

object JupyterApiImplTests extends TestSuite {

  val tests = Tests {

    test("header entries with non-string values") {
      val json =
        """{"msg_id": "id", "username": "user", "session": "s", "msg_type": "execute_request",
          |"version": "5.4", "date": "2026-12-02T00:00:00Z", "subshell_id": null,
          |"n": 2, "obj": {"a": "b"}}""".stripMargin
      val header  = readFromArray(json.getBytes(StandardCharsets.UTF_8))(Header.codec)
      val entries = JupyterApiImpl.messageHeader(header).entries
      val expected = Map(
        "msg_id"      -> "id",
        "username"    -> "user",
        "session"     -> "s",
        "msg_type"    -> "execute_request",
        "version"     -> "5.4",
        "date"        -> "2026-12-02T00:00:00Z",
        "subshell_id" -> "null",
        "n"           -> "2",
        "obj"         -> """{"a": "b"}"""
      )
      assert(entries == expected)
    }

  }

}
