---
title: Notebook basics
---

This page covers the core features you use every day when writing Scala notebooks in Almond.

## Adding dependencies and repositories

Add Maven dependencies directly at the top of any cell with `//> using dep` directives (like in
[Scala CLI](https://scala-cli.virtuslab.org)):
```scala
//> using dep "com.lihaoyi::os-lib:0.11.4"

os.list(os.pwd)
```
Use `::` for Scala dependencies (Almond appends the kernel's Scala binary suffix automatically) and
`:` for Java dependencies:
```scala
//> using dep "org.apache.commons:commons-math3:3.6.1"
```

Common dependency options:
- **Custom repositories**: add a Maven repository before resolving dependencies with
  `//> using repository`:
  ```scala
  //> using repository "sonatype:snapshots"
  //> using repository "https://artifacts.company.com/maven"
  ```
  Predefined shortcuts such as `m2Local`, `ivy2Local`, `jitpack`, and `sonatype:snapshots` are
  supported alongside full repository URLs.
- **Classifiers**: append `,classifier=…` to a coordinate:
  ```scala
  //> using dep "org.bytedeco:javacpp:1.5.10,classifier=linux-x86_64"
  ```
- **Using Scala 2.13 libraries on Scala 3**: for libraries not published for Scala 3, specify a
  single `:` and the explicit `_2.13` suffix:
  ```scala
  //> using dep "org.apache.kafka:kafka_2.13:4.4.0"
  ```
- **Local JARs and compiler plugins**: load local JARs with ``import $cp.`path/to/lib.jar` `` (or
  `interp.load.cp(...)`), and Scala 2 compiler plugins with ``import $plugin.$ivy.`…` `` (see
  [Ammonite API](api-ammonite.md#load-dependencies)).
- **Version pinning**: loading a dependency in an earlier cell pins its version for the rest of the
  session — later cells will not upgrade it transitively. Restart the kernel to switch to a
  different version.

Download progress can be displayed inline in cells by installing the kernel with
[`--use-notebook-coursier-logger`](install-options.md#--use-notebook-coursier-logger).
See [Using directives](usage-directives.md) for all supported directives, and
[Code completion](usage-completion.md) for autocompleting dependency coordinates and versions.

## Controlling cell output

By default, Almond displays every value defined or computed in a cell, along with its name and type
(`x: Int = 42`). You can switch output styles at any point in a session with
`//> using outputStyle`:

| Style | Behavior |
|-------|----------|
| `default` | Displays every `val`, `var`, and expression result with its name and type. |
| `last` | Displays only the last value defined or computed in a cell (with name and type), plus bare rich display expressions. |
| `python` | Displays only the value of the last expression in a cell (without name or type), like the Python kernel. Ending the cell with `;` suppresses it. |

```scala
//> using outputStyle python

val xs = (1 to 10).map(n => n * n) // produces no output
xs.take(4)                         // displays Vector(1, 4, 9, 16)
```

Output style can also be configured as a kernel default at install time with
[`--output-style`](install-options.md#--output-style). To keep the default style while hiding
echoed `import` lines, install with [`--silent-imports`](install-options.md#--silent-imports).

## Rich outputs and displays

Almond imports a set of display classes from `almond.display` into every notebook:

- **Text & markup**: `Html`, `Markdown`, `Latex`, `Math`, `Svg`, `Json`, `Javascript`, `Text`
  (accepting a `String`, or `.from(url)` / `.fromFile(path)`),
- **Images**: `Image(bytes)`, `Image.fromFile("chart.png")`, `Image.from("https://…")`, and
  `Image.fromRenderedImage(bufferedImage, Image.PNG)`,
- **Embedded content & links**: `IFrame(url, width, height)` and `FileLink(path)`,
- **Progress bars & pretty-printing**: `ProgressBar` and `PrettyPrint`,
- **Arbitrary MIME types**: `Data("application/vnd.vegalite.v5+json" -> spec)`.

```scala
Markdown("## Results\n- Computed **42** items")
```

```scala
val status = Html("Running…")
status.display()
// later, update in place (even from another cell):
status.withContent("<b>Done!</b>").update()
```

```scala
val bar = ProgressBar(0, 100).withLabel("Step {progress} / {total}")
bar.display()
for (i <- 1 to 100) {
  Thread.sleep(20L)
  bar.withProgress(i).update()
}
```

See [Almond Jupyter API](api-jupyter.md#display) for the full display API, including low-level
`DisplayData` and `kernel.publish`.

## Auto-updated values

Cell outputs update automatically in place when:
- a `Future` completes (Scala 2 and Scala 3),
- a top-level `var` is reassigned (Scala 2 only),
- a top-level `lazy val` is evaluated (Scala 2 only).

```scala
import scala.concurrent.Future
import scala.concurrent.ExecutionContext.Implicits.global

val f = Future { Thread.sleep(1000L); 42 }
// initially displays: f: Future[Int] = [running]
// 1 second later updates to: f: Future[Int] = Success(value = 42)
```

Updates are coalesced (~100 ms intervals) so tight loops do not flood the front-end. On Scala 2,
auto-updates can be turned off with
[`--auto-update-vars=false`](install-options.md#--auto-update-vars) and
[`--auto-update-lazy-vals=false`](install-options.md#--auto-update-lazy-vals).

## Requesting user input

Use `Input` to prompt the user interactively while a cell runs:
```scala
val name   = Input().withPrompt("Name: ").request()
val secret = Input().withPrompt("Token: ").withPassword().request()
```

## Reusing code from scripts and other notebooks

You can organize reusable code in Ammonite scripts (`.sc`) or in other Jupyter notebooks (`.ipynb`)
and load them from any cell:
```scala
//> using script helpers.sc
//> using script analysis/common.ipynb
```
Ammonite's `import $file` syntax works too (for paths relative to the notebook directory, using `^`
for the parent directory):
```scala
import $file.helpers
import $file.^.shared.common
```
Each loaded script or notebook brings its definitions into scope under a wrapper object matching
its file name (`helpers.foo()`, `import common._`).

**Automatic reloading**: a script or notebook is compiled and executed once per session, unless its
file changes on disk. Re-running the cell that loads it automatically recompiles and reloads it,
and subsequent cells see the updated definitions — including names previously imported from it —
without restarting the kernel.

When loading another `.ipynb` notebook, its code cells run in order (saved outputs are ignored),
its `//> using` directives are respected, and if multiple cells redefine the same `val`, the latest
definition is exposed on the wrapper object.

## Defining packages in cells

A cell whose very first characters are `package ` is compiled as a standalone Scala source file
rather than wrapped in an Ammonite cell object:
```scala
package myproject.models

case class Point(x: Double, y: Double) {
  def distanceFromOrigin: Double = math.hypot(x, y)
}
```
Subsequent cells can then import and use `myproject.models.Point` directly. This is handy when you
need real top-level package members, avoiding REPL wrapper class names or serialization issues.
Because standalone package cells start directly with `package `, they cannot contain leading
`//> using` directives.

## Interrupting cells

Interrupting the kernel (the stop button or pressing <kbd>I</kbd>, <kbd>I</kbd> in JupyterLab)
stops the running cell and invokes any registered
[after-interrupt hooks](api-jupyter.md#after-interrupt-hooks).

On Java 20 and later (or when installed with
[`--use-thread-interrupt`](install-options.md#--use-thread-interrupt)), Almond interrupts cells via
`Thread.interrupt()`, which stops blocking calls (`Thread.sleep`, `Object.wait`, blocking I/O) but
cannot stop tight CPU loops that never check for interruption. Long-running loops can check
`Thread.currentThread().isInterrupted()` cooperatively:
```scala
while (!Thread.currentThread().isInterrupted()) {
  // work
}
```
