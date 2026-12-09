---
title: Ammonite API
---

Almond runs on [Almond's fork of Ammonite](https://github.com/almond-sh/Ammonite)
(`sh.almond.ammonite`). The Ammonite API consists of instances created by Ammonite and Almond that
give programmatic access to the REPL. They are accessible by name in cells (`interp`, `repl`), or
implicitly via `implicitly[ammonite.interp.api.InterpAPI]` and
`implicitly[ammonite.repl.api.ReplAPI]`.

The following instances are available:
- `interp`, which is a [`ammonite.interp.api.InterpAPI`](#interpapi),
- `repl`, which is a [`ammonite.repl.api.ReplAPI`](#replapi).

## `InterpAPI`

[`InterpAPI`](https://github.com/almond-sh/Ammonite/blob/main/amm/repl/api/src/main/scala/ammonite/interp/api/InterpAPI.scala) allows to
- [load new dependencies](#load-dependencies), [JARs](#load-jars) or [compiler plugins](#load-compiler-plugins),
- [add repositories](#add-repositories) for dependencies,
- [add exit hooks](#add-exit-hooks),
- [configure compiler options](#configure-compiler-options).

### Load dependencies

`interp.load.ivy` accepts one or several
[`coursierapi.Dependency`](https://github.com/coursier/interface/blob/main/interface/src/main/java/coursierapi/Dependency.java).

Load simple dependencies
```scala
interp.load.ivy("com.lihaoyi" %% "os-lib" % "0.11.4")
```

Load dependencies while adjusting some parameters
```scala
interp.load.ivy(
  // replace with macosx-arm64 on Apple Silicon Macs, windows-x86_64 on Windows, …
  ("org.bytedeco" % "javacpp" % "1.5.10").withClassifier("linux-x86_64")
)
```

The dependencies can then be used in the cell right _after_ the one calling
`interp.load.ivy`.

Note that in the case of simple dependencies, when directly entering code
in a notebook, the [`//> using dep`](usage-directives.md) directive is preferred,
and allows to use the dependency in the current cell rather than the next one:
```scala
//> using dep "com.lihaoyi::os-lib:0.11.4"
```

Dependencies accept a classifier, appended to them as `,classifier=…`:
```scala
//> using dep "org.bytedeco:javacpp:1.5.10,classifier=linux-x86_64"
```

The `import $ivy` syntax of Ammonite is also accepted, and behaves the same way:
```scala
import $ivy.`com.lihaoyi::os-lib:0.11.4`
```

#### Pinning dependency versions

Loading dependencies upfront in a first cell effectively "pins" their versions:
dependencies loaded in later cells cannot replace them, even if they request newer
versions transitively. Run this first cell before loading libraries that depend on
those dependencies.

For example, to pin a transitive dependency such as `ujson` before loading a library that pulls
an older or newer version of it, load the pinned version in a first cell:

```scala
//> using dep "com.lihaoyi::ujson:4.4.3"
```

Then load the library depending on it in a subsequent cell:

```scala
//> using dep "com.lihaoyi::requests:0.9.0"
```

This is both a feature and a limitation: it lets you keep chosen versions when
loading more libraries, but also prevents upgrading an already loaded dependency
in a later cell. To change those versions, restart the kernel and run the updated
dependency cell first. The chosen versions still need to be compatible with the
libraries that use them.

### Load JARs

`interp.load.cp` adds JARs or directories of class files to the class path of the session.
It accepts a `java.nio.file.Path`, a sequence of `java.nio.file.Path`, or a `java.net.URL`:
```scala
interp.load.cp(java.nio.file.Paths.get("/path/to/lib.jar"))
```
```scala
interp.load.cp(os.list(os.pwd / "lib").filter(_.ext == "jar").map(_.toNIO))
```
```scala
interp.load.cp(
  java.net.URI.create("https://repo1.maven.org/maven2/info/picocli/picocli/4.7.3/picocli-4.7.3.jar").toURL
)
```

As with `interp.load.ivy`, the classes of these JARs can then be used in the cell right
_after_ the one calling `interp.load.cp`.

Unlike `interp.load.ivy`, `interp.load.cp` doesn't add source JARs to the class path:
pass these too for [inspections](usage-completion.md#inspections) to show the
documentation of the classes of the JARs.

Note that when directly entering code in a notebook, the following syntax is preferred,
and allows to use the JAR in the current cell rather than the next one:
```scala
import $cp.`/path/to/lib.jar`
```

Relative paths are resolved against the working directory of the kernel, which is usually
the directory of the notebook:
```scala
import $cp.`lib/lib.jar`
```

A single path can also be written as `.`-separated segments, where `^` stands for the parent
directory:
```scala
import $cp.^.lib.`lib.jar` // ../lib/lib.jar
```

If the kernel is started with [`--toree-magics`](install-options.md#--toree-magics), the
`%AddJar` magic accepts a `file:` or `http(s):` URL, and adds the corresponding JAR to the session:
```
%AddJar file:/path/to/lib.jar
%AddJar https://repo1.maven.org/maven2/info/picocli/picocli/4.7.3/picocli-4.7.3.jar
```

### Load compiler plugins

`interp.load.plugin.ivy` accepts one or several
[`coursierapi.Dependency`](https://github.com/coursier/interface/blob/main/interface/src/main/java/coursierapi/Dependency.java).

```scala
// Scala 2 kernel
interp.load.plugin.ivy("com.olegpy" %% "better-monadic-for" % "0.3.1")
```
The plugins can then be used in the cell right _after_ the one calling
`interp.load.plugin.ivy`.


Note that when directly entering code in a notebook, the following syntax
is more concise, and allows to use the compiler plugin in the current cell:
```scala
import $plugin.$ivy.`com.olegpy::better-monadic-for:0.3.1`

// example of use (doesn't compile without the plugin)
val e: Either[String, (Int, Int)] = Right((1, 2))
for ((a, b) <- e) yield a + b
```

### Load scripts

Ammonite scripts can be loaded from notebooks, with the same syntax as in Ammonite:
```scala
import $file.path.to.script
```
This compiles and runs `path/to/script.sc`, and brings its wrapper object in scope, so that
its definitions can be accessed like `script.foo()`. Paths are relative to the working directory of the kernel,
which is usually the directory of the notebook, and `^` stands for the parent directory.

Alternatively, scripts can be loaded with a directive, which accepts any path:
```scala
//> using script path/to/script.sc
//> using scripts path/to/script.sc, /absolute/path/to/other.sc
```
The wrapper object of each script is brought in scope under the name of the script file
(`script` for `path/to/script.sc`), like `import $file.…` does.

Either way, a script is compiled and run only once in a session, unless its content changed since it was
last loaded. In that case, importing it or loading it again re-compiles and re-runs it, and cells run after that
see its new definitions, including those imported from its former version (with `import script._`, say).

### Load other notebooks

Notebooks (`.ipynb` files) can be loaded like scripts, so that one notebook can use what another one defines:
```scala
//> using script other.ipynb
```
```scala
import other._

println(a * a)
```
`import $file.other` works too, and the `.ipynb` extension can be omitted (if both `other.sc` and
`other.ipynb` exist, `other.sc` wins).

The code cells of the notebook are compiled and run one after the other, like the commands of a session (their
outputs, saved in the notebook, are ignored). Like in the notebook, a cell can define again something that a former
cell defined (`val a = 1` in a cell, then `val a = 2` in another one), and `other.a` is then the latest definition.
Directives at the beginning of its cells, like `//> using dep`, are taken into account before any of its code is
compiled.

Like scripts, a notebook is loaded again by the directive or `import $file` once it changed, so that saving the
notebook then re-running the cell loading it picks its latest code.

### Add repositories

One can add extra
[`coursierapi.Repository`](https://github.com/coursier/interface/blob/main/interface/src/main/java/coursierapi/Repository.java) via

```scala
import coursierapi._

interp.repositories() ++= Seq(
  MavenRepository.of("https://nexus.corp.com/content/repositories/releases")
    .withCredentials(Credentials.of("user", "pass"))
)
```

### Add exit hooks

```scala
interp.beforeExitHooks += { _ =>
  // called before the kernel exits
}
```

### Configure compiler options

`interp.preConfigureCompiler` accepts a function that updates the settings of the compiler,
and requests a fresh compiler instance, used from the next cell onwards. In Scala 2, it
receives a `scala.tools.nsc.Settings`:
```scala
// Scala 2 - fail on warnings
interp.preConfigureCompiler(_.fatalWarnings.value = true)
```

In Scala 3, it receives a `dotty.tools.dotc.core.Contexts.FreshContext`:
```scala
// Scala 3 - fail on warnings
interp.preConfigureCompiler { ctx =>
  ctx.setSetting(ctx.settings.XfatalWarnings, true)
}
```

See [Compiler options](usage-compiler-options.md) for more details, including how to pass
options as strings, and how to set them with `//> using option` directives rather than
via this API.

## `ReplAPI`

[`ReplAPI`](https://github.com/almond-sh/Ammonite/blob/main/amm/repl/api/src/main/scala/ammonite/repl/api/ReplAPI.scala) allows to
- [access the pretty-printer and customize its behavior](#pretty-printer),
- [access the latest thrown exception](#latest-thrown-exception),
- [access the command history](#command-history),
- [request the compiler instance to be re-created](#refresh-compiler-instance),
- [get the current imports](#get-current-imports),
- [evaluate code from strings or files](#evaluate-code), and lastly
- [get the class names and byte code](#byte-code-of-repl-inputs) of the code entered during the current
session.

### Pretty-printer

```scala
class Foo(val x: Int)

repl.pprinter() = {
  val p = repl.pprinter()
  p.copy(
    additionalHandlers = p.additionalHandlers.orElse {
      case f: Foo =>
        pprint.Tree.Lazy(_ => Iterator(fansi.Color.Yellow(s"foo: ${f.x}").render))
    }
  )
}
```

### Latest thrown exception

```scala
repl.lastException // last thrown exception, or null if none were thrown
```

### Command history

```scala
repl.history // current session history
repl.fullHistory // shared history
```

### Refresh compiler instance

```scala
repl.newCompiler()
```

### Get current imports

```scala
repl.imports
```

### Evaluate code

```scala
repl.load("val a = 2")
```

### Byte code of REPL inputs

```scala
repl.sess.frames.flatMap(_.classloader.newFileDict).toMap
// Map[String, Array[Byte]], keys: class names, values: byte code
```

