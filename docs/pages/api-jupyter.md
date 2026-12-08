---
title: Almond Jupyter API
---

The Almond Jupyter API is exposed via an instance of
[`almond.api.JupyterApi`](https://github.com/almond-sh/almond/blob/main/modules/api/src/main/scala/almond/api/JupyterApi.scala),
created automatically when the kernel starts. In notebook cells, it is available as `kernel` and
implicitly as `implicitly[almond.api.JupyterApi]`.

For everyday notebook use, a [high-level API](#high-level-api) wraps the most common operations.

## High-level API

### Display

Classes under
[`almond.display`](https://github.com/almond-sh/almond/tree/main/modules/api/src/main/scala/almond/display)
provide an API similar to
[`IPython.display`](https://ipython.readthedocs.io/en/stable/api/generated/IPython.display.html) and
are imported automatically in every notebook:

- `Html`, `Markdown`, `Latex`, `Math`, `Javascript`, `Svg`, `Json`, `Text`: text-based displays,
  created from a string, URL (`.from(url)`), or file (`.fromFile(path)`),
- `Image`: images from bytes (`Image(bytes)`), a `java.awt.image.RenderedImage`
  (`Image.fromRenderedImage(img, Image.PNG)`), a URL, or a file,
- `IFrame`: embeds a URL in an `<iframe>`,
- `FileLink`: renders a clickable link to a local file,
- `ProgressBar`: an updatable progress bar (rendering HTML `<progress>` with a plain-text fallback),
- `PrettyPrint`: pretty-prints a Scala value using Ammonite's `pprinter`, optionally updating it in
  place with `.withValue(...)`,
- `Data`: arbitrary MIME-type bundles, such as `Data("application/vnd.vegalite.v5+json" -> spec)`.

Shorthand helper functions `Display.html`, `Display.markdown`, `Display.latex`, `Display.svg`,
`Display.js`, and `Display.text` (imported directly as `html(...)`, `markdown(...)`, …) publish
immediately, and `DisplayDataSyntax` adds `.asHtml`, `.asMarkdown`, `.asLatex`, `.asJs`,
`.asText`, and `.as(mimeType)` extension methods to `String`.

Display a value directly:
```scala
Html("<b>Bold</b>")
```

Keep a handle to update or clear an `UpdatableDisplay` in place (even from later cells or
background threads):
```scala
val handle = Markdown("""
# Title
Initial content
""")
handle.display()

// Update the display above in place
handle.withContent("""
# Updated title
_New content_
""").update()

// Clear it later
handle.clear()
```

Progress bars:
```scala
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
val name   = Input().withPrompt("Name: ").request()
val secret = Input().withPrompt("Password: ").withPassword().request()
```

### Auto-updated variables

The output of certain values updates automatically in place while or after other cells run:
- `Future` values update when they complete (Scala 2 and Scala 3),
- top-level `var`s update when reassigned (Scala 2 only),
- top-level `lazy val`s update when evaluated (Scala 2 only).

```scala
import scala.concurrent.Future
import scala.concurrent.ExecutionContext.Implicits.global

val f = Future { Thread.sleep(2000L); 2 } // output: "f: Future[Int] = [running]"
// two seconds later, the output updates to: "f: Future[Int] = Success(value = 2)"
```

With Scala 2:
```scala
var n = 0 // output: "n: Int = 0"
```
```scala
n += 1 // the output of the cell above updates to: "n: Int = 1"
```

Updates are coalesced (sent at most every ~100 ms and flushed when the modifying cell finishes).
Tracking top-level `var`s adds small overhead on each write; in tight loops, keep mutable fields
inside an `object` or `class`:
```scala
object Counter {
  var count = 0L
}
```

Auto-updates of `var`s and `lazy val`s can be disabled with
[`--auto-update-vars=false`](install-options.md#--auto-update-vars) and
[`--auto-update-lazy-vals=false`](install-options.md#--auto-update-lazy-vals).

## `JupyterApi`

`almond.api.JupyterApi` (`kernel`) exposes lower-level capabilities used by notebooks and
[libraries](dev-libraries.md):

- [Requesting user input](#request-input) (`stdin`, `stdinOpt`),
- [Publishing, updating, and clearing display data](#display-data) (`publish`),
- [Execute reply payloads](#execute-reply-payloads) and [JSON serialization with `almond-jackson`](#json-serialization-with-almond-jackson),
- [Comm messages & binary buffers](#comm-messages) (`comm`),
- [Registering custom displayers](#custom-displayers) (`register`),
- [Interrupting cells & after-interrupt hooks](#interrupting-cells),
- [Execute hooks](#execute-hooks), [post-run hooks](#post-run-hooks), [completion and inspection hooks](#completion-and-inspection-hooks), and [exception handlers](#exception-handlers),
- [Inspecting the current execute request](#execute-request-metadata-and-headers), [silencing output](#silencing-output), and [redirecting kernel console output](#kernel-console-output).

### Request input

```scala
val line   = kernel.stdin()
val secret = kernel.stdin(prompt = ">> ", password = true)
val opt    = kernel.stdinOpt(prompt = "Optional: ") // None if stdin is unavailable
```

### Display data

`kernel.publish` (also imported as `publish`), of type
[`almond.interpreter.api.OutputHandler`](https://github.com/almond-sh/almond/blob/main/modules/api/src/main/scala/almond/interpreter/api/OutputHandler.scala),
pushes output to the front-end while a cell is executing (`stdout`, `stderr`, `display`,
`updateDisplay`, `clearOutput`, `addPayload`).

Build multi-MIME bundles with `DisplayData()` using `.add` (for plain strings: HTML, Markdown,
text, …) and `.addStringifiedJson` (for JSON payloads serialized as raw JSON rather than escaped
strings):
```scala
import almond.interpreter.api.DisplayData

kernel.publish.display(
  DisplayData()
    // if the front-end has a renderer for application/myapp+json, it uses this
    .addStringifiedJson("application/myapp+json", """{"a": "A"}""")
    // otherwise it falls back to text/html
    .add("text/html", "<b>A</b>")
)
```

Convenience helpers push HTML or JavaScript directly:
```scala
for (i <- 1 to 10) {
  kernel.publish.html(s"Got item <b>#$i</b>")
  Thread.sleep(200L)
}
```

### Updatable display data

Attach an id to a display to update it later with `updateHtml` or `updateDisplay`:
```scala
val id = java.util.UUID.randomUUID().toString
kernel.publish.html("Starting", id)

for (i <- 1 to 10) {
  Thread.sleep(200L)
  kernel.publish.updateHtml(s"Got item <b>#$i</b>", id)
}

kernel.publish.updateHtml("Got all items", id)
```

### Clearing output

`clearOutput` clears the current cell's output. Pass `waitForNewOutput = true` so the front-end
waits for the next output before clearing, avoiding flicker:
```scala
for (i <- 1 to 10) {
  kernel.publish.clearOutput(waitForNewOutput = true)
  kernel.publish.html(s"Got item <b>#$i</b>")
  Thread.sleep(200L)
}
```

### Execute reply payloads

`kernel.publish.addPayload` attaches a stringified JSON object to the `payload` list of the
Jupyter `execute_reply` message (for example, `set_next_input` or `page` payloads). Payloads are
only sent when the cell succeeds, per the Jupyter messaging specification:
```scala
kernel.publish.addPayload("""{"source": "page", "data": {"text/plain": "Details..."}}""")
```

### JSON serialization with `almond-jackson`

The optional [almond-jackson](https://github.com/almond-sh/almond-jackson) module
(`sh.almond::json-api-jackson:_`, where `_` picks the version matching your kernel) adds extension
methods to `OutputHandler` and `DisplayData` that serialize arbitrary Scala/Java values to JSON
with [Jackson](https://github.com/FasterXML/jackson):
```scala
//> using dep "sh.almond::json-api-jackson:_"

import almond.api.AlmondJackson.Extensions._
import almond.interpreter.api.DisplayData

case class Record(foo: String, ok: Boolean)
val records = Seq(Record("thing", true), Record("other", false))

publish.displayData("application/json", records)
publish.display(DisplayData().addJson("application/json", records))
publish.addPayloadObject(records)
```

### Comm messages

[Comm messages](https://jupyter-client.readthedocs.io/en/stable/messaging.html#custom-messages)
enable bidirectional custom messaging between JavaScript extensions in the front-end and the
kernel. Higher-level interactive UI controls built on comms are provided by
[almond-widgets](usage-widgets.md).

Register a target to receive messages from the front-end with `kernel.comm.receiver`:
```scala
import java.nio.charset.StandardCharsets.UTF_8

val id = java.util.UUID.randomUUID().toString
kernel.publish.html("Waiting", id)

kernel.comm.receiver("my-target") { data =>
  val content = new String(data, UTF_8)
  kernel.publish.updateHtml(s"<code>$content</code>", id)
}
```

Open a comm to a target registered in the front-end (for example via
`kernel.registerCommTarget("my-front-end-target", …)` in a JupyterLab extension) with
`kernel.comm.sender`:
```scala
import java.nio.charset.StandardCharsets.UTF_8

val comm = kernel.comm.sender(
  "my-front-end-target",
  onMessage = (_, data) => println(s"Got ${new String(data, UTF_8)}")
)

comm.message("""{"count": 1}""".getBytes(UTF_8), "{}".getBytes(UTF_8))
comm.close("{}".getBytes(UTF_8), "{}".getBytes(UTF_8))
```

#### Binary buffers

The low-level `CommHandler` (`kernel.comm`) and `CommTarget` APIs also support Jupyter binary
buffers (`buffers: Seq[Array[Byte]]`) for sending and receiving binary payloads without base64
overhead:
- `kernel.comm.commOpen(targetName, id, data, metadata, buffers)` and
  `kernel.comm.commMessage(id, data, metadata, buffers)` send binary frames alongside JSON data.
- Subclass `almond.interpreter.api.CommTarget` and override
  `open(id, data, buffers)` / `message(id, data, buffers)`, then register it via
  `kernel.comm.registerCommTarget(name, target)` or `registerCommId(id, target)`.

### Custom displayers

Register a rich displayer for a custom Scala type with `kernel.register`:
```scala
case class Badge(label: String, color: String)

kernel.register[Badge] { b =>
  Map("text/html" -> s"""<span style="padding:2px 6px;border-radius:4px;background:${b.color};color:#fff">${b.label}</span>""")
}

Badge("OK", "#2e7d32")
```
This is a Scala convenience wrapper around `jupyter.Displayers.register` (jvm-repr). To control
whether values are rendered richly for bare expressions, `val` definitions, or hidden altogether,
see [`almond.display.ResultDisplay`](api-access-instances.md#showing-results).

### Interrupting cells

Interrupting the kernel (the stop button or <kbd>I</kbd>, <kbd>I</kbd> in JupyterLab) stops the
currently running cell and runs any registered [after-interrupt hooks](#after-interrupt-hooks).

On JDK 20 and later, Almond stops cells with `Thread.interrupt` (`Thread.stop` is no longer
supported). Blocking calls (`Thread.sleep`, `Object.wait`, blocking I/O) wake up with
`InterruptedException` or `ClosedByInterruptException`, while busy loops run to completion unless
they check for interruption explicitly:
```scala
while (!Thread.currentThread().isInterrupted()) {
  // work
}
```
Before JDK 20, Almond uses `Thread.stop` unless
[`--use-thread-interrupt`](install-options.md#--use-thread-interrupt) is enabled.

### After-interrupt hooks

Register cleanup callbacks to run right after a cell is interrupted (each hook is named for easy
inspection and removal):
```scala
kernel.addPostInterruptHook("CancelWork", () => cancelActiveJobs())

kernel.postInterruptHooks()             // list registered hooks
kernel.removePostInterruptHook("CancelWork")
kernel.runPostInterruptHooks()          // invoked automatically after an interrupt
```

These hooks are the same as those of the Ammonite API (`interp.addPostInterruptHook`,
`interp.removePostInterruptHook`, `interp.postInterruptHooks()`), that libraries can rely on
to work both in Almond and in the Ammonite REPL, where hooks run upon Ctrl-C. Hooks run in
the order they were added, and an exception thrown by one of them doesn't prevent the next
ones from running.

### Execute hooks

Execute hooks pre-process raw cell code before Scala compilation. Each hook receives the cell
source and returns either `Right(transformedCode)` to continue processing or
`Left(ExecuteHookResult)` (`Success`, `Error`, `Abort`, or `Exit`) to short-circuit execution:
```scala
kernel.addExecuteHook { code =>
  import almond.api.JupyterApi
  import almond.interpreter.api.DisplayData

  if (code.linesIterator.take(1).toList == List("%sql")) {
    val sql = code.linesWithSeparators.drop(1).mkString
    val htmlTable = runSql(sql)
    Left(JupyterApi.ExecuteHookResult.Success(DisplayData.html(htmlTable)))
  }
  else
    Right(code)
}
```
Hooks run in registration order and can be registered in a cell or a
[`--predef`](install-options.md#--predef) script. Remove a hook with `kernel.removeExecuteHook`.

### Post-run hooks

Post-run hooks run after every cell finishes and can inspect or transform its
`almond.interpreter.api.ExecuteResult`:
```scala
import almond.interpreter.api.{DisplayData, ExecuteResult}

val hook: almond.api.JupyterApi.PostRunHook = {
  case s: ExecuteResult.Success if !s.data.isEmpty =>
    // e.g. observe or enrich successful cell results
    s
  case other =>
    other
}

kernel.addPostRunHook(hook)
// later: kernel.removePostRunHook(hook)
```

### Completion and inspection hooks

Cells handled by an execute hook (such as a custom `%sql` or `%%python` cell) still receive Scala
completions and inspections by default. Register completion and inspection hooks to handle those
cells yourself:
```scala
kernel.addCompletionHook { (code: String, pos: Int) =>
  import almond.api.JupyterApi

  if (code.linesIterator.take(1).toList == List("%sql")) {
    val start    = code.lastIndexWhere(c => !c.isLetter, pos - 1) + 1
    val prefix   = code.substring(start, pos).toUpperCase
    val keywords = Seq("SELECT", "FROM", "WHERE", "GROUP", "ORDER")
    val matches  = keywords.filter(_.startsWith(prefix))
    Some(JupyterApi.CompletionHookResult(start, pos, matches, matches.map(_ => "keyword")))
  }
  else
    None // fall through to the next hook or the Scala compiler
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

Hooks receive the full cell code and the cursor position as a UTF-16 `String` index. The first hook
returning `Some(...)` wins (returning an empty result suppresses Scala fallback). Because
completion and inspection hooks run concurrently on background threads — potentially while a cell
is executing — implementations must be thread-safe.

### Exception handlers

Exception handlers intercept `Throwable`s thrown by user code before they are reported to the
front-end.

To observe specific exceptions without altering them, use `kernel.handleExceptions`:
```scala
kernel.handleExceptions {
  case ex: IllegalArgumentException =>
    println(s"Caught bad argument: ${ex.getMessage}")
}
```

To replace or suppress exceptions, register an `ExceptionHandler` with
`kernel.addExceptionHandler` (returning `Some(newEx)` to replace, or `None` to discard the
exception):
```scala
val handler: almond.api.JupyterApi.ExceptionHandler = {
  case ex: MyInternalException => Some(new RuntimeException(ex.userFriendlyMessage))
  case other                   => Some(other)
}
kernel.addExceptionHandler(handler)
// later: kernel.removeExceptionHandler(handler)
```

### Execute request metadata and headers

`kernel.currentExecuteRequest()` returns `Option[JupyterApi.ExecuteRequest]` for the cell
currently being executed, exposing:
- `metadata: String`: raw JSON metadata of the Jupyter `execute_request` message,
- `header: JupyterApi.MessageHeader`: `msgId`, `userName`, `session`, `msgType`, `version`, and
  `entries: Map[String, String]`,
- `parentHeader: Option[JupyterApi.MessageHeader]`.

```scala
kernel.currentExecuteRequest().foreach { req =>
  println(s"msgId=${req.header.msgId}, user=${req.header.userName}")
}
```

### Silencing output

Toggle whether Ammonite suppresses automatic printing of cell results programmatically:
```scala
kernel.silent(true)  // suppress automatic cell result printing
kernel.silent(false) // restore default printing
```

### Kernel console output

Code that redirects file descriptors 1 and 2 of the JVM process (for instance to capture output
from native libraries) can redirect the kernel's own console output (such as kernel logs) elsewhere
so it does not mix into the captured streams:
```scala
kernel.redirectConsole(savedStdout, savedStderr) // java.io.OutputStream instances
// later:
kernel.resetConsole()
```
