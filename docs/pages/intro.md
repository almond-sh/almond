---
title: Overview
hide_title: true
---

# Almond

*Almond* is a [Scala](https://scala-lang.org) kernel for [Jupyter](https://jupyter.org). It lets you run Scala code interactively in [JupyterLab](https://jupyterlab.readthedocs.io), [Jupyter Notebook](https://jupyter-notebook.readthedocs.io), [VS Code](https://code.visualstudio.com/docs/datascience/jupyter-notebooks), and any other Jupyter front-end.

It supports Scala 3, Scala 2.13, and Scala 2.12 (see [Supported versions](install-versions.md)), and builds on [Almond's fork of Ammonite](https://github.com/almond-sh/Ammonite).

## Key features

- **Interactive Scala notebooks** — load Maven dependencies, add repositories, control cell output styles, render rich outputs (HTML, Markdown, LaTeX, SVG, images, progress bars), and import and live-reload Ammonite scripts or other `.ipynb` notebooks ([Notebook basics](usage-notebooks.md), [Using directives](usage-directives.md)).
- **Code completion & inspections** — compiler-backed completions (including `//> using dep` coordinates and versions) and Shift+Tab signature/documentation tooltips, computed in parallel while cells run ([Code completion](usage-completion.md)).
- **Interactive widgets** — sliders, buttons, dropdowns, layouts, `interact`, file uploads, and custom `anywidget` components synced with the kernel via [almond-widgets](https://github.com/almond-sh/almond-widgets) ([Interactive widgets](usage-widgets.md)).
- **Plotting & visualization** — interactive charts with [plotly-scala](https://github.com/alexarchambault/plotly-scala), Vega and Vega-Lite (including [dedav4s](https://github.com/Quafadas/dedav4s)), image-based libraries such as [nspl](https://github.com/pityka/nspl) and [XChart](https://github.com/knowm/XChart), and Matplotlib via Python cells ([Plotting](usage-plotting.md)).
- **Python & ScalaPy** — run `%%python` cells alongside Scala in the same notebook, share values between Python and Scala, and display rich Python objects (Matplotlib, pandas, …) via [almond-scalapy](https://github.com/almond-sh/almond-scalapy) ([Python & ScalaPy](usage-python.md)).
- **Apache Spark** — load Spark 3.x or 4.x directly in a notebook or reuse a `SPARK_HOME` distribution, with stage progress bars, HTML DataFrame rendering, `%%sql` magics, Standalone/YARN/Hive/Kubernetes support, and experimental Spark Connect support via [almond-spark](https://github.com/almond-sh/almond-spark) ([Apache Spark](usage-spark.md)).
- **Debugger & JupyterLab extensions** — experimental [JupyterLab debugger](usage-debugger.md) support (breakpoints, stepping, call stack, variables, library sources), cell formatting with [almond-scalafmt](https://github.com/almond-sh/almond-scalafmt), and the [variable inspector](usage-extensions.md#variable-inspector).
- **Apache Toree compatibility** — optional support for Toree line/cell magics, custom magics, and Toree API calls ([Toree compatibility](usage-toree.md)).
- **Extensible API & custom kernels** — [Ammonite](api-ammonite.md) and [Almond Jupyter](api-jupyter.md) APIs for notebooks and [libraries](dev-libraries.md), plus a reusable kernel library to [write custom Jupyter kernels in Scala](dev-custom-kernel.md).

## Getting started

- **Try without installing**: launch the examples on [Binder or Deepnote](try-online.md), or run the official [Docker image](try-docker.md).
- **Install locally**: follow the [Installation](quick-start-install.md) guide, or install [multiple Scala versions / the dynamic launcher](install-multiple.md).
- **Explore examples**: browse the [almond-sh/examples](https://github.com/almond-sh/examples) repository of notebooks.

*This is the documentation for version @VERSION@.*
