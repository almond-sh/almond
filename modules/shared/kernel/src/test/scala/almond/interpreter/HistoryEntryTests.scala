package almond.interpreter

import almond.protocol.History
import utest._

object HistoryEntryTests extends TestSuite {

  private val entries = Vector(
    HistoryEntry(1, 1, raw = "val a = 1", transformed = "val a = 1", output = Some("a: Int = 1")),
    HistoryEntry(1, 2, raw = "val b = 2", transformed = "val b = 2", output = Some("b: Int = 2")),
    HistoryEntry(
      1,
      3,
      raw = "%magic foo",
      transformed = "magic(\"foo\")",
      output = None
    ),
    HistoryEntry(1, 4, raw = "val a = 1", transformed = "val a = 1", output = Some("a: Int = 1")),
    HistoryEntry(
      1,
      5,
      raw = "val multi =\n  List(1, 2).map(_ + 1)",
      transformed = "val multi =\n  List(1, 2).map(_ + 1)",
      output = Some("multi: List[Int] = List(2, 3)")
    )
  )

  val tests = Tests {

    test("tail") {
      test("last n entries in chronological order") {
        val req = History.Request(
          output = false,
          raw = true,
          hist_access_type = History.AccessType.Tail,
          n = Some(2)
        )
        val res = HistoryEntry.reply(entries, req)
        assert(
          res == History.Reply.Simple(
            List(
              (1, 4, "val a = 1"),
              (1, 5, "val multi =\n  List(1, 2).map(_ + 1)")
            )
          )
        )
      }

      test("n larger than history returns all entries") {
        val req = History.Request(
          output = false,
          raw = true,
          hist_access_type = History.AccessType.Tail,
          n = Some(500)
        )
        val res = HistoryEntry.reply(entries, req)
        assert(res == History.Reply.Simple(entries.map(e => (e.session, e.line, e.raw)).toList))
      }

      test("n <= 0 returns empty") {
        val req = History.Request(
          output = false,
          raw = true,
          hist_access_type = History.AccessType.Tail,
          n = Some(0)
        )
        assert(HistoryEntry.reply(entries, req) == History.Reply.Simple(Nil))
        assert(
          HistoryEntry.reply(entries, req.copy(n = Some(-1))) == History.Reply.Simple(Nil)
        )
      }

      test("default n is 10") {
        val many = (1 to 15).map(i => HistoryEntry(1, i, s"val x$i = $i"))
        val req = History.Request(
          output = false,
          raw = true,
          hist_access_type = History.AccessType.Tail,
          n = None
        )
        val res = HistoryEntry.reply(many, req)
        assert(
          res == History.Reply.Simple((6 to 15).map(i => (1, i, s"val x$i = $i")).toList)
        )
      }

      test("raw = false returns transformed input") {
        val req = History.Request(
          output = false,
          raw = false,
          hist_access_type = History.AccessType.Tail,
          n = Some(3)
        )
        val res = HistoryEntry.reply(entries, req)
        assert(
          res == History.Reply.Simple(
            List(
              (1, 3, "magic(\"foo\")"),
              (1, 4, "val a = 1"),
              (1, 5, "val multi =\n  List(1, 2).map(_ + 1)")
            )
          )
        )
      }

      test("output = true returns WithOutput") {
        val req = History.Request(
          output = true,
          raw = true,
          hist_access_type = History.AccessType.Tail,
          n = Some(3)
        )
        val res = HistoryEntry.reply(entries, req)
        assert(
          res == History.Reply.WithOutput(
            List(
              (1, 3, ("%magic foo", "")),
              (1, 4, ("val a = 1", "a: Int = 1")),
              (1, 5, ("val multi =\n  List(1, 2).map(_ + 1)", "multi: List[Int] = List(2, 3)"))
            )
          )
        )
      }
    }

    test("range") {
      test("default session, start, and stop") {
        val req = History.Request(
          output = false,
          raw = true,
          hist_access_type = History.AccessType.Range
        )
        val res = HistoryEntry.reply(entries, req)
        assert(res == History.Reply.Simple(entries.map(e => (e.session, e.line, e.raw)).toList))
      }

      test("start inclusive, stop exclusive") {
        val req = History.Request(
          output = false,
          raw = true,
          hist_access_type = History.AccessType.Range,
          session = Some(0),
          start = Some(2),
          stop = Some(4)
        )
        val res = HistoryEntry.reply(entries, req)
        assert(
          res == History.Reply.Simple(
            List(
              (1, 2, "val b = 2"),
              (1, 3, "%magic foo")
            )
          )
        )
      }

      test("explicit current session and out-of-range sessions") {
        val base = History.Request(
          output = false,
          raw = true,
          hist_access_type = History.AccessType.Range,
          start = Some(1),
          stop = Some(2)
        )
        assert(
          HistoryEntry.reply(entries, base.copy(session = Some(1))) ==
            History.Reply.Simple(List((1, 1, "val a = 1")))
        )
        assert(
          HistoryEntry.reply(entries, base.copy(session = Some(2))) ==
            History.Reply.Simple(Nil)
        )
        assert(
          HistoryEntry.reply(entries, base.copy(session = Some(-1))) ==
            History.Reply.Simple(Nil)
        )
      }
    }

    test("search") {
      test("glob wildcards and multiline matching") {
        val req1 = History.Request(
          output = false,
          raw = true,
          hist_access_type = History.AccessType.Search,
          pattern = Some("val ? = *")
        )
        assert(
          HistoryEntry.reply(entries, req1) == History.Reply.Simple(
            List(
              (1, 1, "val a = 1"),
              (1, 2, "val b = 2"),
              (1, 4, "val a = 1")
            )
          )
        )

        val req2 = History.Request(
          output = false,
          raw = true,
          hist_access_type = History.AccessType.Search,
          pattern = Some("*List(1, 2).map(_ + 1)*")
        )
        assert(
          HistoryEntry.reply(entries, req2) == History.Reply.Simple(
            List((1, 5, "val multi =\n  List(1, 2).map(_ + 1)"))
          )
        )
      }

      test("unique keeps most recent occurrence in chronological order") {
        val req = History.Request(
          output = false,
          raw = true,
          hist_access_type = History.AccessType.Search,
          pattern = Some("val ? = *"),
          unique = true
        )
        assert(
          HistoryEntry.reply(entries, req) == History.Reply.Simple(
            List(
              (1, 2, "val b = 2"),
              (1, 4, "val a = 1")
            )
          )
        )
      }

      test("unique with n limit") {
        val req = History.Request(
          output = false,
          raw = true,
          hist_access_type = History.AccessType.Search,
          pattern = Some("val ? = *"),
          n = Some(1),
          unique = true
        )
        assert(
          HistoryEntry.reply(entries, req) == History.Reply.Simple(
            List((1, 4, "val a = 1"))
          )
        )
      }
    }

  }

}
