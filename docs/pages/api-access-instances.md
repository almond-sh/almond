---
title: Accessing API instances
---

## From Jupyter cells

The API instances are available directly by name in every cell:
```scala
interp // ammonite.interp.api.InterpAPI
repl   // ammonite.repl.api.ReplAPI
kernel // almond.api.JupyterApi
```
or implicitly:
```scala
implicitly[ammonite.interp.api.InterpAPI]
implicitly[ammonite.repl.api.ReplAPI]
implicitly[almond.api.JupyterApi]
```

## From a library

To interact with Almond from a library, add compile-time-only ("provided") dependencies on:
- `sh.almond::scala-kernel-api:@VERSION@` for [`almond.api.JupyterApi`](api-jupyter.md#jupyterapi),
- `sh.almond.ammonite::ammonite-repl-api:@AMMONITE_VERSION@` for
  [`ammonite.interp.api.InterpAPI`](api-ammonite.md#interpapi) and
  [`ammonite.repl.api.ReplAPI`](api-ammonite.md#replapi).

Both artifacts are already present on the kernel's user-facing classpath at runtime, and since
Almond `0.15.0` they are published once per **binary** Scala version (`_2.12`, `_2.13`, `_3`), so
use `::` / `%%` rather than full Scala cross-versioning.

With [Mill](https://mill-build.org) (`build.mill`):
```scala
def compileMvnDeps = Seq(
  mvn"sh.almond::scala-kernel-api:@VERSION@",
  mvn"sh.almond.ammonite::ammonite-repl-api:@AMMONITE_VERSION@"
)
```

With [Scala CLI](https://scala-cli.virtuslab.org):
```scala
//> using compileOnly.dep "sh.almond::scala-kernel-api:@VERSION@"
//> using compileOnly.dep "sh.almond.ammonite::ammonite-repl-api:@AMMONITE_VERSION@"
```

With [sbt](https://www.scala-sbt.org) (`build.sbt`):
```scala
libraryDependencies ++= Seq(
  "sh.almond" %% "scala-kernel-api" % "@VERSION@" % Provided,
  "sh.almond.ammonite" %% "ammonite-repl-api" % "@AMMONITE_VERSION@" % Provided
)
```

Your library methods can then accept an implicit `JupyterApi` (or `OutputHandler` / `CommHandler`
from `sh.almond::api:@VERSION@`) so notebook users do not have to pass it manually:
```scala
def displayCountdown(seconds: Int)(implicit kernel: almond.api.JupyterApi): Unit = {
  val id = java.util.UUID.randomUUID().toString
  kernel.publish.html(s"<b>$seconds</b>", id)
  for (i <- (0 until seconds).reverse) {
    Thread.sleep(1000L)
    kernel.publish.updateHtml(s"<b>$i</b>", id)
  }
}
```

See [Writing libraries for Almond](dev-libraries.md) for more patterns and real-world library
examples.

## Showing results

By default, Almond shows both bare expression results (`res0: Int = 2` for `1 + 1`) and named
definitions (`n: Int = 2` for `val n = 1 + 1`). Values with a rich representation
([`almond.display.Display`](api-jupyter.md#display) or a registered
[jvm-repr](https://github.com/almond-sh/almond/tree/main/modules/api/src/main/java/jupyter)
displayer) are rendered richly rather than printed as text.

Libraries can customize this per type with `almond.display.ResultDisplay`:
```scala
import almond.display.ResultDisplay

// Handles: hidden when evaluated as bare expressions, printed when assigned to a val
ResultDisplay.register(classOf[Handle], expressions = ResultDisplay.Mode.Hidden)

// Widgets: rendered richly as bare expressions, printed as text when assigned to a val
ResultDisplay.register(classOf[Widget], definitions = ResultDisplay.Mode.Text)
```
Like jvm-repr displayers, `ResultDisplay` registrations apply to subclasses and are resolved from
the static type of the expression or definition. Unregister with `ResultDisplay.unregister(cls)`.
