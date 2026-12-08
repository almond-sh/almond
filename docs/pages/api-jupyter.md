---
title: Almond Jupyter API
---

The Almond Jupyter API can be accessed via an instance of [`almond.api.JupyterApi`](#jupyterapi). Such an
instance is created by Almond upon start-up. This instance accessible via the `kernel` variable and in the
implicit scope via e.g. `implicitly[almond.api.JupyterApi]`.

A number of higher level helpers rely on it, and provide [a more convenient API to display objects](#display).

## High level API

### Display

A number of classes under [`almond.display`](https://github.com/almond-sh/almond/tree/main/modules/api/src/main/scala/almond/display)
provide an API similar to the
[IPython display module](https://ipython.readthedocs.io/en/stable/api/generated/IPython.display.html).
They're imported by default in notebooks:
- `Html`, `Markdown`, `Latex`, `Math`, `Javascript`, `Svg`, `Json`, `Text`: text-based content,
  passed as a string, or loaded from a URL or a file, like `Svg.fromFile("plot.svg")`,
- `Image`: images, passed as bytes (`Image(bytes)`), as a `java.awt.image.RenderedImage`
  (`Image.fromRenderedImage(img)`), or loaded from a URL or a file,
- `IFrame`: an iframe pointing at a URL,
- `FileLink`: a link to a local file,
- `ProgressBar`: a progress bar, that can be updated (see below),
- `Data`: content with arbitrary MIME types, like `Data("application/vnd.vegalite.v5+json" -> spec)`.

Examples:
```scala
// These can be used to display things straightaway
Html("<b>Bold</b>")
```

```scala
// A handle can also be retained, to later update or clear things
val handle = Markdown("""
# title
## section
text
""")

// can be updated in later cells
// (this updates the previous display)
handle.withContent("""
# updated title
## new section
_content_
""").update()

// can be later cleared
handle.clear()
```

```scala
// Progress bars
val bar = ProgressBar(0, 100)
  .withLabel("Step {progress} / {total}")
bar.display()

for (i <- 1 to 100) {
  Thread.sleep(50L)
  bar.withProgress(i).update()
}
```

### Input

```scala
// Request input from user
val result = Input().request()
```

```scala
val result = Input().withPrompt(">>> ").request()
```

```scala
// Request input via password field
val result = Input().withPassword().request()
```

### Auto-updated variables

The output of some cells gets updated later on, while or after other cells run:
- the output of a `Future` is updated when it completes,
- when using Scala 2, the output of a top-level `var` is updated when the `var` is modified,
- when using Scala 2, the output of a top-level `lazy val` is updated when it gets computed.

```scala
import scala.concurrent.Future
import scala.concurrent.ExecutionContext.Implicits.global

val f = Future { Thread.sleep(2000L); 2 } // output: "f: Future[Int] = [running]"
// two seconds later, the output above becomes "f: Future[Int] = Success(value = 2)"
```

With Scala 2:
```scala
var n = 0 // output: "n: Int = 0"
```
```scala
n += 1 // the output of the cell above becomes "n: Int = 1"
```

Updates are coalesced: when a variable changes many times in a short amount of time (like when
it's modified in a loop), only its latest value is sent to the front-end, at most every
100 milliseconds or so, and when the cell modifying it completes.

Keeping track of changes has a small cost upon each modification of a top-level `var`.
For performance-sensitive code (tight loops modifying a counter from another cell, for example),
prefer keeping the state in a class or an object, whose fields aren't tracked:
```scala
object Counter {
  var count = 0L
}
```

The automatic updates of `var`s and `lazy val`s can be disabled with the
[`--auto-update-vars=false`](install-options.md#--auto-update-vars) and
[`--auto-update-lazy-vals=false`](install-options.md#--auto-update-lazy-vals) kernel options.

## `JupyterApi`

`almond.api.JupyterApi` allows to
- [request input](#request-input) (password input in particular),
- [exchange comm messages](#comm-messages) with the front-end,
- [display data](#display-data) (HTML, text, images, …) in the front-end while a cell is running,
- [update a previous display](#updatable-display-data) in the background (while the initial cell is running or not),
- [run code after a cell is interrupted](#after-interrupt-hooks),
- [pre-process the code of cells](#hooks).

Note that most of its capabilities have more convenient alternatives, see [High level API](#high-level-api).

### Request input

Call `stdin` on `JupyterApi` to request user input, e.g.
```scala
kernel.stdin() // clear text input
kernel.stdin(prompt = ">> ", password = true) // password input, with custom prompt
```

![](/demo/stdin.gif)

### Comm messages

[Comm messages](https://jupyter-client.readthedocs.io/en/stable/messaging.html#custom-messages) are part of the
[Jupyter messaging protocol](https://jupyter-client.readthedocs.io/en/stable/messaging.html). They
allow the exchange of arbitrary messages between code running in the front-end (typically JavaScript code)
and kernels.

The comm API can be used to receive messages, or send them.

`kernel.comm.receiver` allows to register a target to receive messages from the front-end, like
```scala
val id = java.util.UUID.randomUUID().toString
kernel.publish.html("Waiting", id)

kernel.comm.receiver("A") { data =>
  // received message `data` from front-end
  val content = new String(data, java.nio.charset.StandardCharsets.UTF_8)
  kernel.publish.updateHtml(s"<code>$content</code>", id)
}
```

![](/demo/comm-receive.gif)

`kernel.comm.sender` opens a comm with a target registered in the front-end, and allows to send
it messages, like
```scala
import java.nio.charset.StandardCharsets.UTF_8

val comm = kernel.comm.sender(
  "B",
  onMessage = (_, data) => println(s"Got ${new String(data, UTF_8)}") // messages sent back by the front-end
)

comm.message("""{"count": 1}""".getBytes(UTF_8), "{}".getBytes(UTF_8))

comm.close("{}".getBytes(UTF_8), "{}".getBytes(UTF_8))
```
Messages are JSON objects, passed as UTF-8 encoded bytes. The front-end side needs to
register the target first, like `kernel.registerCommTarget("B", (comm, msg) => …)` with
the JavaScript API of JupyterLab.

### Display data

The `publish` field, of type [`almond.interpreter.api.OutputHandler`](https://github.com/almond-sh/almond/blob/main/modules/api/src/main/scala/almond/interpreter/api/OutputHandler.scala), has numerous methods to push display data to the front-end.

The most generic is `display`, accepting an `almond.interpreter.api.DisplayData`.

```scala
kernel.publish.display(
  almond.interpreter.api.DisplayData()
    // if the front-end has an extension for application/myapp+json, it should display that
    .addStringifiedJson("application/myapp+json", """{"a": "A"}""")
    // else, it should fall back to text/html
    .add("text/html", "<b>A</b>")
)
```

`add` adds textual content (HTML, Markdown, plain text, …), and `addStringifiedJson` adds JSON
content, passed as a string.

![](/demo/display-alternative.gif)

`OutputHandler` also has helper methods to push HTML straightaway.

```scala
for (i <- 1 to 10) {
  kernel.publish.html(s"Got item <b>#$i</b>")
  Thread.sleep((200.0 + 200.0 * scala.util.Random.nextGaussian).toLong max 0L)
}
```

![](/demo/display.gif)

### Updatable display data

If passed an id, when pushing some display data, `OutputHandler` allows to update
that data later.

```scala
val id = java.util.UUID.randomUUID().toString
kernel.publish.html("Starting", id)

for (i <- 1 to 10) {
  Thread.sleep((200.0 + 200.0 * scala.util.Random.nextGaussian).toLong max 0L)
  kernel.publish.updateHtml(s"Got item <b>#$i</b>", id)
}

kernel.publish.updateHtml("Got all items", id)
```

![](/demo/updatable.gif)

### Clearing output

`clearOutput` clears the output of the current cell. Passing `waitForNewOutput = true` makes
the front-end wait for new output before clearing the former one, which avoids flickering.

```scala
for (i <- 1 to 10) {
  kernel.publish.clearOutput(waitForNewOutput = true)
  kernel.publish.html(s"Got item <b>#$i</b>")
  Thread.sleep(200L)
}
```

### Interrupting cells

Interrupting the kernel (the ■ button or <kbd>I</kbd>, <kbd>I</kbd> in JupyterLab) stops the
cell being run, then runs the [after interrupt hooks](#after-interrupt-hooks).

On JDK 20 and later, Almond stops cells with `Thread.interrupt`, as `Thread.stop`
isn't supported any more. That stops code waiting in `Thread.sleep`, `Object.wait`,
blocking I/O calls or the like, which then throws an `InterruptedException` or a
`ClosedByInterruptException`. But it can't stop code that doesn't check for interruptions,
like busy loops: such code runs until its end. Long-running loops can check for
interruptions themselves:
```scala
while (!Thread.currentThread().isInterrupted()) {
  // do some work
}
```

Before JDK 20, Almond stops cells with `Thread.stop`, unless
[`--use-thread-interrupt`](install-options.md#--use-thread-interrupt) is passed.
`Thread.stop` stops busy loops too.

### After Interrupt Hooks

After Interrupt Hooks allow clean-up code to be run after cell
execution is interrupted. For example, with a [Spark](usage-spark.md) session:
```scala
val spark = NotebookSparkSession.builder()
  .master("local[*]")
  .getOrCreate()
def sc = spark.sparkContext

// Add new hook with name "CancelAllSparkJobs"
kernel.addPostInterruptHook(
  "CancelAllSparkJobs",
  () => sc.cancelAllJobs()
)

// Return a list with all registered hooks
kernel.postInterruptHooks()

// Remove hook by name
kernel.removePostInterruptHook("CancelAllSparkJobs")

// Run after-interrupt hooks (called internally after a cell interrupt)
kernel.runPostInterruptHooks()
```
Since Scala anonymous functions don't print well after being compiled to bytecode
each hook is registered with a name.

These hooks are the same as those of the Ammonite API (`interp.addPostInterruptHook`,
`interp.removePostInterruptHook`, `interp.postInterruptHooks()`), that libraries can rely on
to work both in Almond and in the Ammonite REPL, where hooks run upon Ctrl-C. Hooks run in
the order they were added, and an exception thrown by one of them doesn't prevent the next
ones from running.


### Hooks

Hooks allow to pre-process code right before it's executed. Use like
```scala
private def runSql(sql: String): String = {
  println("Running query...")
  val fakeResult =
    """<table>
      |<tr>
      |<th>Id</th>
      |<th>Name</th>
      |</tr>
      |<tr>
      |<td>1</td>
      |<td>Tree</td>
      |</tr>
      |<tr>
      |<td>2</td>
      |<td>Apple</td>
      |</tr>
      |</table>
      |""".stripMargin
  fakeResult
}

kernel.addExecuteHook { code =>
  import almond.api.JupyterApi
  import almond.interpreter.api.DisplayData

  if (code.linesIterator.take(1).toList == List("%sql")) {
    val sql = code.linesWithSeparators.drop(1).mkString // drop first line with "%sql"
    val result = runSql(sql)
    Left(JupyterApi.ExecuteHookResult.Success(DisplayData.html(result)))
  }
  else
    Right(code) // just pass on code
}
```

Such code can be run either in a cell or in a predef file.

Later on, users can run things like
```text
%sql
SELECT id, name FROM my_table
```

#### Completion and inspection hooks

Cells handled by an execute hook, like the `%sql` ones above, still get Scala completions and
inspections (the details shown with Shift+Tab, say) by default. Completion and inspection hooks
can provide their own, for the cells they handle:
```scala
kernel.addCompletionHook { (code: String, pos: Int) =>
  import almond.api.JupyterApi

  if (code.linesIterator.take(1).toList == List("%sql")) {
    // start of the word before the cursor
    val start    = code.lastIndexWhere(c => !c.isLetter, pos - 1) + 1
    val prefix   = code.substring(start, pos).toUpperCase
    val keywords = Seq("SELECT", "FROM", "WHERE", "GROUP", "ORDER")
    val matches  = keywords.filter(_.startsWith(prefix))
    Some(JupyterApi.CompletionHookResult(start, pos, matches, matches.map(_ => "keyword")))
  }
  else
    None // let the next hooks, or the Scala compiler, complete the code
}

kernel.addInspectionHook { (code: String, pos: Int, detailLevel: Int) =>
  import almond.api.JupyterApi
  import almond.interpreter.api.DisplayData

  if (code.linesIterator.take(1).toList == List("%sql"))
    Some(JupyterApi.InspectionHookResult(Some(DisplayData.text("An SQL query"))))
  else
    None
}
```

Hooks get the whole cell code, and the cursor position as a `String` index in it. The first hook
returning a result wins: returning an empty result keeps Scala completions or inspections out of
the cells a hook handles. These hooks are called from threads other than the one running cells,
possibly while a cell is running, so they must be thread-safe.

#### Kernel console output

Code that points the file descriptors 1 and 2 of the kernel at something else, to capture the
output of native code, can send the kernel's own console output (its logs, mainly) elsewhere, so
that it doesn't end up in what it captures:
```scala
kernel.redirectConsole(savedStdout, savedStderr) // java.io.OutputStream-s
// later on
kernel.resetConsole()
```
