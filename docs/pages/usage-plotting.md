---
title: Plotting
---

Several Scala, Java, and Python plotting libraries work in Almond notebooks. They either send
interactive specifications rendered in the browser ([plotly-scala](#plotly-scala),
[Vega and Vega-Lite](#vega-and-vega-lite)), or produce static vector/bitmap images
([nspl, XChart, …](#image-based-libraries)).

The [Almond examples repository](https://github.com/almond-sh/examples) includes
[visualization example notebooks](https://github.com/almond-sh/examples/tree/main/notebooks/visualization)
for most of the libraries below.

## plotly-scala

[plotly-scala](https://github.com/alexarchambault/plotly-scala) provides typed Scala bindings for
[plotly.js](https://plotly.com/javascript), with a dedicated Almond integration module
(`plotly-almond`).

### Front-end setup in JupyterLab

In **JupyterLab** (and Jupyter Notebook 7), install the `plotly` Python package in Jupyter's
environment so the `jupyterlab-plotly` MIME renderer extension is available:
```bash
pip install plotly
```

### Quick start

```scala
//> using dep "org.plotly-scala::plotly-almond:0.9.0"

import plotly._
import plotly.element._
import plotly.layout._
import plotly.Almond._

val trace1 = Scatter(Seq(1, 2, 3, 4), Seq(10, 15, 13, 17)).updated(name = "Series A")
val trace2 = Scatter(Seq(1, 2, 3, 4), Seq(16, 5, 11, 9)).updated(name = "Series B")

Seq(trace1, trace2).plot(
  Layout().updated(title = "Two series", width = 600, height = 400)
)
```

`plotly-scala` is published for Scala 2.12, 2.13 and 3 since `0.9.0`. Its values are customized
with `updated(…)`, that works on Scala 2 and Scala 3 (the older `with…` setters, like
`withName`, are deprecated, and only exist on Scala 2).

### More chart types (bar charts, 3D surfaces, …)

`plotly-scala` supports scatter/line plots, bar charts, histograms, pie/sunburst/treemap charts,
contour plots, polar charts, 3D scatter/surface plots, and more:

```scala
// Interactive 3D surface (rotate, zoom, and hover in the notebook)
Surface()
  .updated(
    z = Seq.tabulate(61, 61) { (i, j) =>
      val r = math.hypot(i - 30, j - 30) / 3
      math.cos(r) * math.exp(-r / 5)
    },
    showscale = false
  )
  .plot(Layout().updated(height = 400, margin = Margin.from(l = 0, r = 0, t = 0, b = 0)))
```

You can also pass a `Config` alongside `Layout`, such as
`.plot(layout, Config().updated(responsive = true))`.
When rendering via HTML without `jupyterlab-plotly`, plotly.js is loaded from a CDN by default;
call `init(offline = true)` before plotting to embed plotly.js directly in the notebook instead.

See the
[plotly-scala example notebook](https://github.com/almond-sh/examples/blob/main/notebooks/visualization/plotly_examples.ipynb)
and the [plotly-scala repository](https://github.com/alexarchambault/plotly-scala) for more
examples.

## Vega and Vega-Lite

JupyterLab and Jupyter Notebook render [Vega](https://vega.github.io/vega) and
[Vega-Lite](https://vega.github.io/vega-lite) specifications out of the box via the
`application/vnd.vega.v5+json` and `application/vnd.vegalite.v5+json` MIME types. Pass a JSON
specification to `Data`:
```scala
val values = Seq("A" -> 28, "B" -> 55, "C" -> 43, "D" -> 91)
val valuesJson = values
  .map { case (k, v) => "{\"category\": \"" + k + "\", \"amount\": " + v + "}" }
  .mkString("[", ", ", "]")

val spec =
  s"""{
     |  "$$schema": "https://vega.github.io/schema/vega-lite/v5.json",
     |  "data": {"values": $valuesJson},
     |  "mark": "bar",
     |  "encoding": {
     |    "x": {"field": "category", "type": "nominal"},
     |    "y": {"field": "amount", "type": "quantitative"}
     |  }
     |}""".stripMargin

Data("application/vnd.vegalite.v5+json" -> spec)
```

A convenient workflow is to design the chart in the [Vega editor](https://vega.github.io/editor)
with sample data, then inject your Scala data using any JSON library.

### dedav4s

[dedav4s](https://github.com/Quafadas/dedav4s) (Scala 3) parses a Vega-Lite specification at
compile time and lets you update its fields with type safety. Its `dedav4s_notebook` module renders
plots interactively in Almond and attaches a static SVG fallback for viewers that do not execute
JavaScript (such as GitHub):
```scala
//> using dep "io.github.quafadas::dedav4s_notebook:0.10.9"

import io.github.quafadas.plots.SetupVegaNotebook.{*, given}

val barChart = VegaPlot.fromString("""{
  "$schema": "https://vega.github.io/schema/vega-lite/v5.json",
  "data": {"values": [{"category": "A", "amount": 28}]},
  "mark": "bar",
  "encoding": {
    "x": {"field": "category", "type": "nominal"},
    "y": {"field": "amount", "type": "quantitative"}
  }
}""")

barChart.plot(
  _.data.values := Seq(
    (category = "A", amount = 28),
    (category = "B", amount = 55),
    (category = "C", amount = 43)
  )
)
```

See the
[dedav4s example notebook](https://github.com/almond-sh/examples/blob/main/notebooks/visualization/dedav4s.ipynb).

### Smile

The machine learning library [Smile](https://haifengl.github.io) can also emit Vega-Lite
specifications via `smile.plot.vegalite`. Note that Smile is GPL-licensed and its recent releases
require Java 25.

## Image-based libraries

Libraries that render to Java 2D `BufferedImage`s can display them via `Image.fromRenderedImage`,
while libraries producing SVG or PNG bytes can use `Svg` and `Image` from
[`almond.display`](api-jupyter.md#display).

### nspl

[nspl](https://github.com/pityka/nspl) is a Scala 2.13 and Scala 3 plotting library supporting
bitmap (PNG) and vector (SVG) output:
```scala
//> using dep "io.github.pityka::nspl-awt:0.20.0"

import org.nspl._
import org.nspl.awtrenderer._

val points = Seq.tabulate(100)(i => i.toDouble -> math.sin(i / 10.0))
val plot   = xyplot(points -> line())(par.withMain("A sine wave"))

Image(renderToByteArray(plot.build, width = 800)).withFormat(Image.PNG)
```

See the
[nspl example notebook](https://github.com/almond-sh/examples/blob/main/notebooks/visualization/nspl.ipynb).

### XChart and JFreeChart

[XChart](https://github.com/knowm/XChart) is a lightweight Java charting library:
```scala
//> using dep "org.knowm.xchart:xchart:4.0.4"

import org.knowm.xchart._

val xs    = (0 to 100).map(_ / 10.0).toArray
val chart = new XYChartBuilder().width(800).height(450).title("A sine wave").build()
chart.addSeries("sin", xs, xs.map(math.sin))

Image.fromRenderedImage(BitmapEncoder.getBufferedImage(chart), Image.PNG)
```

See the
[XChart example notebook](https://github.com/almond-sh/examples/blob/main/notebooks/visualization/xchart.ipynb).
Other Java 2D libraries such as [JFreeChart](https://www.jfree.org/jfreechart) work the same way
via `JFreeChart#createBufferedImage`.

### EvilPlot

[EvilPlot](https://github.com/cibotech/evilplot) is a Scala 2.12 and 2.13 plotting library. It is
no longer actively developed (its last release was in 2024), though it still works in Almond; see
its [example notebook](https://github.com/almond-sh/examples/blob/main/notebooks/visualization/evilplot.ipynb).

## Matplotlib (via Python cells or ScalaPy)

With [Python & ScalaPy](usage-python.md), you can plot directly with
[Matplotlib](https://matplotlib.org) (or Seaborn, Altair, …) in `%%python` cells — figures are
displayed automatically when the cell finishes:
```scala
//> using python
```
```python
%%python
import matplotlib.pyplot as plt
plt.plot([1, 2, 3], [1, 4, 9])
plt.title("Squares");
```

You can also drive Matplotlib directly from Scala via [ScalaPy](usage-python.md#calling-python-directly-from-scala).

## Custom HTML, SVG, and image outputs

Any library producing images, SVG, HTML, or custom MIME types can display its output via
[`almond.display`](api-jupyter.md#display):
```scala
Image(pngBytes).withFormat(Image.PNG)
Svg(svgContent)
Html(htmlContent)
```
