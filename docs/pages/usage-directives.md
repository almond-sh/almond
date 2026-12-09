---
title: Using directives
---

Like [Scala CLI](https://scala-cli.virtuslab.org/docs/reference/directives), Almond accepts
`//> using` directives at the beginning of cells, before any code:
```scala
//> using dep "com.lihaoyi::os-lib:0.11.4"
//> using option "-Xfatal-warnings"

os.list(os.pwd)
```

Values can be quoted or unquoted, and directives accepting several values take them separated by
commas, like `//> using options "-unchecked", "-Wunused:imports"`. Unrecognized directives are
reported as errors.

## Kernel directives

Kernel directives can be used in any cell and take effect before that cell is compiled.

| Directive | Aliases | Description |
|-----------|---------|-------------|
| `//> using dep` | `deps`, `dependency`, `dependencies`, `lib`, `libs` | Add Maven dependencies, like `//> using dep "com.lihaoyi::os-lib:0.11.4"`. See [Adding dependencies](usage-notebooks.md#adding-dependencies-and-repositories) and [Load dependencies](api-ammonite.md#load-dependencies). |
| `//> using repository` | `repositories` | Add repositories to resolve dependencies from: predefined names like `jitpack`, `sonatype:snapshots`, `m2Local`, `ivy2Local`, or the URL of a Maven repository. |
| `//> using option` | `options`, `scalacOption`, `scalacOptions`, `scalac-option`, `scalac-options` | Add Scala compiler options, like `//> using option "-Xfatal-warnings"`. See [Compiler options](usage-compiler-options.md). |
| `//> using script` | `scripts` | Compile and run [Ammonite scripts](api-ammonite.md#load-scripts) (`path/to/script.sc`) or [other notebooks](api-ammonite.md#load-other-notebooks) (`other.ipynb`), automatically reloading them if they change. |
| `//> using python` | `scalapy` | Load [ScalaPy](https://scalapy.dev) and [almond-scalapy](https://github.com/almond-sh/almond-scalapy), import `py`, and enable `%%python` cells. Optionally takes a ScalaPy version (`//> using scalapy @SCALAPY_VERSION@`). See [Python & ScalaPy](usage-python.md). |
| `//> using outputStyle` | `output-style` | Change how the results of subsequent cells are displayed: `default`, `last`, or `python`. See [Controlling cell output](usage-notebooks.md#controlling-cell-output) and [`--output-style`](install-options.md#--output-style). |

## Launcher directives

The [newer launcher](install-advanced.md#creating-an-almond-launcher-and-installing-it---newer-launcher)
(`sh.almond::launcher`) accepts additional directives configuring the kernel JVM and Scala version
it spawns. These are only taken into account in the leading cells of a notebook, up to the first
cell containing actual code (not just directives, comments, or blank lines), which triggers kernel
startup.

| Directive | Aliases | Description |
|-----------|---------|-------------|
| `//> using scala` | — | Scala version of the kernel, like `//> using scala "@SCALA213_VERSION@"` or short versions like `"2.13"` or `"3"`. Defaults to the `--scala` option passed at install time. |
| `//> using jvm` | — | JVM to run the kernel with, like `//> using jvm 21`, `//> using jvm graalvm:21`, or `//> using jvm system`. Downloaded via [coursier](https://get-coursier.io/docs/cli-java) if needed. |
| `//> using javaOpt` | `javaOptions`, `java-opt`, `java-options` | Java options to pass to the kernel JVM, like `//> using javaOpt "-Xmx4g"`. See [Memory](install-advanced.md#memory). |
| `//> using javaCmd` | `java-cmd` | Full `java` command to run the kernel with, like `//> using javaCmd "/path/to/java" "-Dfoo=bar"`. |

Kernel directives can also be placed in these leading cells and are forwarded to the kernel when it
starts.

Launcher directives appearing after the kernel has started, or used with a fixed-Scala kernel
installation, are ignored with a warning.

### Custom directives

The newer launcher supports custom directive groups handled by an external executable configured
via [`--custom-directive-group`](install-options.md#--custom-directive-group) at install time:
```bash
cs launch --use-bootstrap @EXTRA_COURSIER_ARGS@sh.almond::launcher:@VERSION@ -- --install \
  --custom-directive-group spark:/path/to/handle-spark-directives
```

Directives whose key matches or starts with the prefix (for example `//> using spark.version "3.5.8"`
or `//> using spark`) are passed to that command as the path to a JSON file:
```json
{
  "entries": [{"key": "spark.version", "values": ["3.5.8"]}],
  "currentLauncherParameters": {"scala": "@SCALA213_VERSION@", "javaOptions": []},
  "currentKernelParameters": {"dependencies": []}
}
```
The command writes parameter updates as JSON to standard output:
```json
{
  "launcherParameters": {"javaOptions": ["-Xmx4g"]},
  "kernelParameters": {"dependencies": ["org.apache.spark::spark-sql:3.5.8"]}
}
```
`launcherParameters` accepts `jvm`, `javaOptions`, `scala`, and `javaCmd`; `kernelParameters`
accepts `dependencies`, `scalacOptions`, `extraRepositories`, `scripts`, `outputStyle`, `python`
(boolean), and `scalapyVersion`.
