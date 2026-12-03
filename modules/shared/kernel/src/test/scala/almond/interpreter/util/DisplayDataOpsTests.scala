package almond.interpreter.util

import java.nio.charset.StandardCharsets

import almond.interpreter.api.DisplayData
import almond.interpreter.util.DisplayDataOps._
import utest._

object DisplayDataOpsTests extends TestSuite {

  private def jsonData(mimeType: String, content: String): String =
    new String(
      DisplayData().add(mimeType, content).jsonData(mimeType).value,
      StandardCharsets.UTF_8
    )

  val tests = Tests {
    test("JSON strings passed as is") {
      val values = Seq(
        """{"a": 1}""",
        "[1, 2, 3]",
        "2",
        "\"foo\"",
        "true",
        "null"
      )
      for (value <- values) {
        val res = jsonData("application/json", value)
        assert(res == value)
        val res0 = jsonData("application/vnd.foo+json", value)
        assert(res0 == value)
      }
    }
    test("invalid JSON wrapped in a JSON string") {
      val values = Seq("[1, 2", "foo", "{} {}", "")
      for (value <- values) {
        val res      = jsonData("application/json", value)
        val expected = "\"" + value.replace("\"", "\\\"") + "\""
        assert(res == expected)
      }
    }
    test("non-JSON MIME types wrapped in a JSON string") {
      val res = jsonData("text/plain", "[1, 2, 3]")
      assert(res == "\"[1, 2, 3]\"")
    }
  }

}
