---
title: Writing libraries for Almond
---

Libraries loaded in an Almond notebook can integrate tightly with Jupyter front-ends — rendering
rich outputs, updating displays in place, creating interactive widgets, or adding custom cell
languages and magics.

## Depending on the Almond API

Add `scala-kernel-api` (or `api` if you only need `JupyterApi`, `DisplayData`, `OutputHandler`,
`CommHandler`, and `almond.display.*` without Ammonite) as a compile-only / `Provided` dependency,
since Almond already provides it at runtime.

With [Mill](https://mill-build.org) (`build.mill`):
```scala
def compileMvnDeps = Seq(
  mvn"sh.almond::scala-kernel-api:@VERSION@"
)
```

With [Scala CLI](https://scala-cli.virtuslab.org):
```scala
//> using compileOnly.dep "sh.almond::scala-kernel-api:@VERSION@"
```

With [sbt](https://www.scala-sbt.org) (`build.sbt`):
```scala
libraryDependencies += "sh.almond" %% "scala-kernel-api" % "@VERSION@" % Provided
```

Your methods can ask for an implicit `almond.api.JupyterApi` (or `almond.interpreter.api.OutputHandler`
/ `almond.interpreter.api.CommHandler`), which are automatically in implicit scope inside notebook
cells. See [Accessing API instances](api-access-instances.md#from-a-library) and
[Almond Jupyter API](api-jupyter.md).

## Displaying values of library types

To render values of your library's types richly whenever they appear as cell results, register a
[jvm-repr](https://github.com/almond-sh/almond/tree/main/modules/api/src/main/java/jupyter)
displayer returning a map of MIME types to content:
```scala
case class Matrix(values: Seq[Seq[Double]])

jupyter.Displayers.register(
  classOf[Matrix],
  new jupyter.Displayer[Matrix] {
    def display(m: Matrix): java.util.Map[String, String] = {
      val rows = m.values.map(_.map(v => s"<td>$v</td>").mkString("<tr>", "", "</tr>"))
      java.util.Collections.singletonMap(
        jupyter.MIMETypes.HTML,
        rows.mkString("<table>", "", "</table>")
      )
    }
  }
)
```
Register displayers before values of that type are returned (for example in an `init()` method or
the initialization of a companion/entry-point object). Almond bundles the `jvm-repr` classes under
their original `jupyter` package inside `api` / `scala-kernel-api`, so displayers registered this
way also work in other JVM Jupyter kernels supporting `jvm-repr`.

Control whether rich display applies to bare expressions, `val` definitions, or neither via
[`almond.display.ResultDisplay`](api-access-instances.md#showing-results).

## Extending cell execution, completion, and widgets

- **Custom cell languages / magics**: register an [execute hook](api-jupyter.md#execute-hooks) on
  `kernel`, optionally paired with
  [completion and inspection hooks](api-jupyter.md#completion-and-inspection-hooks),
  [post-run hooks](api-jupyter.md#post-run-hooks),
  [after-interrupt hooks](api-jupyter.md#after-interrupt-hooks), and
  [exception handlers](api-jupyter.md#exception-handlers).
- **Interactive widgets**: depend on [`sh.almond::widgets`](usage-widgets.md) and accept an
  implicit `almond.widgets.WidgetManager` (or `almond.interpreter.api.CommHandler`) in your
  library's widget-producing methods.
- **Auto-loading integration modules**: if your library has a separate Almond integration module,
  users (or custom kernel installations) can auto-load it via
  [`--auto-dependency`](install-options.md#--auto-dependency).

## Reference implementations

These maintained libraries show how Almond's APIs are used in practice:
- [almond-widgets](https://github.com/almond-sh/almond-widgets): Jupyter widgets using
  `CommHandler` (including binary buffers), `jvm-repr`, and `ResultDisplay`.
- [almond-scalapy](https://github.com/almond-sh/almond-scalapy): `%%python` cells using
  `ExecuteHook`, `OutputHandler`, and `jvm-repr` displayers for Python objects.
- [almond-jackson](https://github.com/almond-sh/almond-jackson): JSON display and execute reply
  payload extensions on `OutputHandler` and `DisplayData`.
- [almond-spark](https://github.com/almond-sh/almond-spark): Spark integration using `InterpAPI`,
  `ReplAPI`, `JupyterApi`, updatable progress bars, and `ToreeSql` magics.
- [plotly-scala](https://github.com/alexarchambault/plotly-scala) (`plotly-almond`): interactive
  charts publishing multi-MIME `DisplayData`.
