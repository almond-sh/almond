package almond.display

import utest._

object ProgressBarTests extends TestSuite {

  private def text(bar: ProgressBar): String =
    bar.data()(Text.mimeType)

  val tests = Tests {

    test("text width") {
      assert(text(ProgressBar(5, 10).withTextWidth(12)) == "[#####     ]")
      assert(text(ProgressBar(10).withTextWidth(12)) == "[   ...    ]")
      assert(text(ProgressBar(1, 3)).length == 60)
      assert(text(ProgressBar(1, 3)) == "[" + "#" * 19 + " " * 39 + "]")
      assert(text(ProgressBar(100000000)).length == 60)
      assert(text(ProgressBar(5, 10).withTextWidth(0)) == "[]")
    }

    test("large values") {
      val total = 2000000000
      assert(text(ProgressBar(total / 2, total).withTextWidth(12)) == "[#####     ]")
      assert(text(ProgressBar(total, total).withTextWidth(12)) == "[##########]")
    }

    test("out of range progress") {
      assert(text(ProgressBar(20, 10).withTextWidth(12)) == "[##########]")
      assert(text(ProgressBar(-5, 10).withTextWidth(12)) == "[          ]")
    }

    test("non-positive total") {
      assert(text(ProgressBar(0, 0).withTextWidth(12)) == "[          ]")
      assert(text(ProgressBar(1, 0).withTextWidth(12)) == "[##########]")
      assert(text(ProgressBar(1, -3).withTextWidth(12)) == "[##########]")
    }
  }
}
