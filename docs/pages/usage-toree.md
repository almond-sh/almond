---
title: Toree compatibility
---

Almond provides optional compatibility with
[Apache Toree](https://toree.apache.org) magics and API calls to ease migrating existing Toree
notebooks to Almond.

## Enabling Toree compatibility

Pass one of the Toree options when installing the kernel (supported by both the default kernel and
the [newer launcher](install-advanced.md#creating-an-almond-launcher-and-installing-it---newer-launcher)):

- [`--toree-magics`](install-options.md#--toree-magics): enables built-in and custom line/cell
  magics (`%AddDeps`, `%AddJar`, `%%html`, …),
- [`--toree-api`](install-options.md#--toree-api): enables Toree API compatibility methods on
  `kernel` (`kernel.display`, `kernel.addJars`, …),
- [`--toree-compatibility`](install-options.md#--toree-compatibility): enables both.

```bash
cs launch --use-bootstrap @EXTRA_COURSIER_ARGS@sh.almond::launcher:@VERSION@ -- \
  --install \
  --scala @SCALA213_VERSION@ \
  --toree-compatibility
```

## Built-in magics

### Line magics

Line magics are processed at the top of a cell (possibly interleaved with blank lines or `//`
comments) and are case-insensitive:

| Magic | Description |
|-------|-------------|
| `%AddDeps org name version [--transitive] [--repository url]` | Adds a Maven dependency. Intransitive by default; pass `--transitive` to resolve transitive dependencies, and `--repository` to add a Maven repository. |
| `%AddJar url [-f]` | Adds a JAR from a `file:`, `http:`, `https:`, or other supported `java.net.URL` protocol (see [Custom URL protocol support](install-advanced.md#custom-url-protocol-support)). Pass `-f` to check for updates to cached HTTP(S) JARs. |
| `%LsMagic` | Lists all available built-in and custom line and cell magics. |
| `%Truncation [on\|off]` | Queries or toggles truncation in Ammonite's pretty-printer. |

```text
%AddDeps org.typelevel cats-core_2.13 2.12.0 --transitive
%AddJar https://repo1.maven.org/maven2/info/picocli/picocli/4.7.3/picocli-4.7.3.jar
%Truncation off
```

:::tip
For new notebooks that do not need Toree compatibility, prefer
[`//> using dep`](usage-directives.md) and `//> using repository` directives instead of `%AddDeps`.
:::

### Cell magics

| Magic | Description |
|-------|-------------|
| `%%html` | Displays the rest of the cell as rendered HTML (`text/html`). |
| `%%javascript` | Evaluates the rest of the cell as JavaScript (`application/javascript`). |

```html
%%html
<b>Hello from Toree HTML magic</b>
```

## Spark `%%sql` and `%%sparksql` magics

Support for Toree's `%%sql` and `%%sparksql` cell magics lives in
[almond-spark](https://github.com/almond-sh/almond-spark) (they used to be in a separate
`almond-toree-spark` module, which is no longer published).

Load `almond-spark` (or load Spark, which pulls `almond-spark` automatically) and call
`almond.spark.ToreeSql.setup()` from a setup cell or predef script:
```scala
almond.spark.ToreeSql.setup()
```
To pre-configure it for every session of an installed kernel:
```bash
cat > predef.sc <<'EOF'
almond.spark.ToreeSql.setup()
EOF

cs launch --use-bootstrap @EXTRA_COURSIER_ARGS@sh.almond::launcher:@VERSION@ -- \
  --install \
  --scala @SCALA213_VERSION@ \
  --toree-compatibility \
  --dependency sh.almond::almond-spark:@AMMONITE_SPARK_VERSION@ \
  --predef predef.sc
```
Once a `spark` `SparkSession` is defined in the notebook, cells starting with `%%sql` or
`%%sparksql` run the query with `spark.sql(...)` and render the results as an HTML table (10 rows
by default; change with `almond.spark.ToreeSql.sqlLimit = 20`). See
[Apache Spark](usage-spark.md#sql-cell-magics) for details.

## Custom magics

When `--toree-magics` or `--toree-compatibility` is enabled, you can register custom line and cell
magics via `almond.toree.LineMagicHook.addHandler` and `almond.toree.CellMagicHook.addHandler`
(either from a predef script or from a notebook cell). Custom magic names are case-insensitive and
take precedence over built-in magics with the same name.

A **line magic handler** receives the magic name and its whitespace-separated arguments, and
returns either Scala code to substitute for that line (`Right(code)`) or an
`almond.api.JupyterApi.ExecuteHookResult` (`Left(result)`) to short-circuit execution:
```scala
almond.toree.LineMagicHook.addHandler("greet") { (_, args) =>
  Right(s"""val greeting = "Hello ${args.mkString(" ")}"""")
}
```
```text
%greet Alice
// greeting: String = "Hello Alice"
```

A **cell magic handler** receives the magic name and the body of the cell after the `%%name` line:
```scala
// Wrap cell body in a block and assign it to `thing`
almond.toree.CellMagicHook.addHandler("thing") { (_, content) =>
  val nl = System.lineSeparator()
  Right("val thing = {" + nl + content + nl + "}" + nl)
}

// Display the cell body directly without compiling it
almond.toree.CellMagicHook.addHandler("echo") { (_, content) =>
  import almond.api.JupyterApi
  import almond.interpreter.api.DisplayData
  Left(JupyterApi.ExecuteHookResult.Success(DisplayData.text(content)))
}
```
```text
%%thing
println("Hello")
2
// Hello
// thing: Int = 2
```

Magics that are neither built-in nor registered with these hooks are left untouched so user-defined
[execute hooks](api-jupyter.md#execute-hooks) can process them (for example `%%python` cells from
[almond-scalapy](usage-python.md)). If no hook handles them, the cell fails with an error such as
`Line magic %foo not found`.

Custom magics appear in `%LsMagic`. Remove all custom handlers with
`almond.toree.LineMagicHook.clearHandlers()` and `almond.toree.CellMagicHook.clearHandlers()`.

## Toree API

Enabling `--toree-api` (or `--toree-compatibility`) imports implicit compatibility methods onto
`kernel`:
- `kernel.display.html("<b>foo</b>")`
- `kernel.display.javascript("...")`
- `kernel.display.content("text/markdown", "**bold**")`
- `kernel.out`, `kernel.err`, `kernel.in`
- `kernel.addJars(uri1, uri2)` (for `file:` URIs)

When using [almond-spark](usage-spark.md), importing `almond.spark.syntax._` also adds
`kernel.sparkSession`, `kernel.sparkContext`, and `kernel.sparkConf`.
