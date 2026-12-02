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
  }
}
