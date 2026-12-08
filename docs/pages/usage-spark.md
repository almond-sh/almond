---
title: Apache Spark
---

Almond integrates with [Apache Spark](https://spark.apache.org/) through
[almond-spark](https://github.com/almond-sh/almond-spark) (formerly *ammonite-spark*). It ships
compiled notebook cell classes and dependencies to Spark executors and adds notebook features such
as live stage progress bars, Spark UI links, HTML DataFrame tables, and `%%sql` cell magics.

## Version compatibility

- **Spark versions**: *almond-spark* supports **Spark 3.x** and **Spark 4.x** (Spark 4.x support
  requires `almond-spark` `0.16.0+`).
- **Scala versions**: the kernel's Scala version must match Spark's. Use a **Scala 2.13** kernel
  for Spark 4.x (matching the compiler version Spark was built with: `2.13.16` for Spark 4.0,
  `2.13.17` for 4.1, `2.13.18` for 4.2) and for Scala 2.13 builds of Spark 3.x, or a **Scala 2.12**
  kernel for Scala 2.12 builds of Spark 3.x (see [Multiple kernels](install-multiple.md)). Spark
  does not support Scala 3.
- **Java versions**: Spark 4.x requires Java 17+. Spark 3.x works on Java 8/11 out of the box, or
  on Java 17+ with the [`--add-opens` Java options](#java-options) below.

## Quick start

By default, *almond-spark* does not require a local Spark installation — load Spark in a cell like
any other dependency:
```scala
// Spark 3.x (or e.g. 4.2.0 on Scala 2.13.18 + Java 17+ with almond-spark 0.16.0+)
//> using dep "org.apache.spark::spark-sql:3.5.8"
```
Loading any `org.apache.spark` dependency automatically adds
`sh.almond::almond-spark:@AMMONITE_SPARK_VERSION@` to the session (see
[`--default-auto-dependencies`](install-options.md#--default-auto-dependencies)). You can also add
it explicitly with `//> using dep "sh.almond::almond-spark:_"`, where `_` resolves to the default
version for your Almond kernel.

To keep verbose Spark logs out of cell outputs (Spark 3.3+ and 4.x use Log4j 2):
```scala
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.core.config.Configurator
Configurator.setRootLevel(Level.OFF)
```

Create a `SparkSession` via `NotebookSparkSession.builder()` instead of `SparkSession.builder()`:
```scala
import org.apache.spark.sql._

val spark = NotebookSparkSession.builder()
  .master("local[*]")
  .getOrCreate()
```
`NotebookSparkSession.builder()` extends `SparkSession.Builder`, so `.appName(...)`,
`.config(key, value)`, `.enableHiveSupport()`, and all standard Spark builder methods work as
usual.

Run RDD or DataFrame computations in subsequent cells:
```scala
// Prefer `def` over `val` for SparkContext to avoid serialization issues in closures
def sc = spark.sparkContext

val rdd = sc.parallelize(1 to 1000000, 40)
val n   = rdd.map(_ + 1).sum()
```

### Java options

Spark 3.x accesses JDK internals that require `--add-opens` flags when running on Java 17 or later.
With the [newer launcher](install-advanced.md#creating-an-almond-launcher-and-installing-it---newer-launcher),
put them in the notebook's first cell:
```scala
//> using javaOpt "--add-opens=java.base/java.lang=ALL-UNNAMED"
//> using javaOpt "--add-opens=java.base/java.lang.invoke=ALL-UNNAMED"
//> using javaOpt "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED"
//> using javaOpt "--add-opens=java.base/java.io=ALL-UNNAMED"
//> using javaOpt "--add-opens=java.base/java.net=ALL-UNNAMED"
//> using javaOpt "--add-opens=java.base/java.nio=ALL-UNNAMED"
//> using javaOpt "--add-opens=java.base/java.util=ALL-UNNAMED"
//> using javaOpt "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED"
//> using javaOpt "--add-opens=java.base/java.util.concurrent.atomic=ALL-UNNAMED"
//> using javaOpt "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED"
//> using javaOpt "--add-opens=java.base/sun.nio.cs=ALL-UNNAMED"
//> using javaOpt "--add-opens=java.base/sun.security.action=ALL-UNNAMED"
//> using javaOpt "--add-opens=java.base/sun.util.calendar=ALL-UNNAMED"
```
Alternatively, pass them at install time with [`--java-opt`](install-options.md#--java-opt), or
via `JDK_JAVA_OPTIONS` (with [`--env`](install-options.md#--env)).

## Notebook features of `NotebookSparkSession`

On top of a standard `SparkSession`, `NotebookSparkSession.builder()` provides:

- **Live stage progress bars**: displays graphical progress bars for active Spark stages in cell
  outputs (adapting to JupyterLab's light and dark themes) and clears them after completion.
  Configure via `.progress(...)`:
  ```scala
  val spark = NotebookSparkSession.builder()
    .master("local[*]")
    .progress(enable = true, keep = false, useBars = true)
    .getOrCreate()
  ```
- **Spark UI link**: displays a link to the Spark UI when the session starts (automatically picking
  an available port starting from `4040` if `spark.ui.port` is unset, and respecting
  `spark.ui.reverseProxy` / `spark.ui.reverseProxyUrl`).
- **Automatic dependency syncing & JAR filtering**: dependencies added with `//> using dep` or
  `interp.load.cp` *after* the `SparkSession` is created are shipped to Spark executors
  automatically (the old `NotebookSparkSession.sync()` call is deprecated and no longer needed).
  Customize which JARs are uploaded with `.sendSparkJars(false)`, `.sendSparkYarnJars(false)`,
  `.ignoreJars(Set(...))`, `.keepJars(uri => ...)`, and `.sendSourceJars(true)`.
- **Spark logs**: when Spark's Log4j configuration writes to a file, enable forwarding it to the
  kernel stderr with `.logsInKernelOutput(true)` or `ALMOND_SPARK_LOGS_IN_KERNEL_OUTPUT=1`.
- **Clean shutdown**: stops the `SparkSession` automatically when the kernel exits.

## Displaying DataFrames as HTML tables

Import `almond.spark.syntax._` and call `.render()` on a `DataFrame` to display it as a formatted
HTML table instead of plain-text `df.show()`:
```scala
import almond.spark.syntax._

val df = spark.range(100).toDF("n")
df.render()           // first 10 rows (default)
df.render(limit = 20) // first 20 rows
```
`render` returns an `almond.display.Html` (call `.display()` if it is not the last expression in
the cell; for typed `Dataset[T]`, call `ds.toDF.render()`).

Importing `almond.spark.syntax._` also adds `kernel.sparkSession`, `kernel.sparkContext`, and
`kernel.sparkConf` for Apache Toree compatibility.

## SQL cell magics

When the kernel runs with [`--toree-magics`](usage-toree.md) (or `--toree-compatibility`),
`almond-spark` provides `%%sql` and `%%sparksql` cell magics. Enable them in a cell or predef:
```scala
almond.spark.ToreeSql.setup()
```
Once a `spark` session exists, run SQL queries directly and render their results as HTML tables:
```sql
%%sql
SELECT id, id * 2 AS doubled FROM range(5)
```
Up to 10 rows are shown by default; adjust with `almond.spark.ToreeSql.sqlLimit = 20`.

*(These magics previously lived in a separate `almond-toree-spark` module, which is no longer
published; use `almond-spark` instead.)*

## Cluster managers and Hive

### Standalone cluster

Set `.master("spark://…")` using a Spark version matching the cluster's master and workers (ensure
the driver machine is network-reachable from all cluster nodes):
```scala
val spark = NotebookSparkSession.builder()
  .master("spark://localhost:7077")
  .config("spark.executor.instances", "4")
  .config("spark.executor.memory", "2g")
  .getOrCreate()
```
For guaranteed JAR compatibility, reuse the cluster's Spark distribution via
[`SPARK_HOME`](#re-using-a-spark-distribution-via-spark_home).

### YARN cluster

Set `.master("yarn")`:
```scala
val spark = NotebookSparkSession.builder()
  .master("yarn")
  .config("spark.executor.instances", "4")
  .config("spark.executor.memory", "2g")
  .getOrCreate()
```
*almond-spark* automatically loads `spark-yarn` and `hadoop-yarn-server-web-proxy` (when not
already on the classpath), populates `spark.yarn.jars`, picks up `SPARK_YARN_QUEUE` as the default
queue, and adds `HADOOP_CONF_DIR`, `YARN_CONF_DIR`, or `/etc/hadoop/conf` to the classpath. Pass
those environment variables with [`--env`](install-options.md#--env) when installing the kernel if
needed.

### Hive support

Call `.enableHiveSupport()` on the builder. *almond-spark* automatically loads `spark-hive` (if not
already present) and adds `HIVE_CONF_DIR` to the classpath if `hive-site.xml` is not already
present:
```scala
val spark = NotebookSparkSession.builder()
  .master("local[*]")
  .enableHiveSupport()
  .getOrCreate()
```

### Kubernetes (experimental)

*almond-spark* (`0.16.0+`) can run executors on Kubernetes in client mode (`k8s://…`) using a
[provided Spark distribution](#re-using-a-spark-distribution-via-spark_home) and an executor image
matching the driver's Spark and Scala versions:
```scala
val spark = NotebookSparkSession.builder()
  .master("k8s://https://<api-server-host>:<port>")
  .config("spark.kubernetes.container.image", "<executor-image>")
  .config("spark.driver.host", "<address-reachable-from-pods>")
  .config("spark.executor.instances", "2")
  .config("spark.executor.memory", "2g")
  .getOrCreate()
```
Ensure kubeconfig credentials (`KUBECONFIG` / `~/.kube/config` or in-cluster service account) grant
pod create/watch/delete permissions and that executor pods can reach `spark.driver.host`. See the
[almond-spark Kubernetes documentation](https://github.com/almond-sh/almond-spark#kubernetes-experimental)
for details.

## Re-using a Spark distribution via `SPARK_HOME`

When a Spark distribution is already installed locally (edge node, EMR, Dataproc, container, or a
vendored build), you can reuse its JARs instead of downloading Spark from Maven Central:

1. **Expose `SPARK_HOME` to the kernel**, either in the shell launching Jupyter or pinned in the
   kernel spec with `--env`:
   ```bash
   cs launch --use-bootstrap @EXTRA_COURSIER_ARGS@almond:@VERSION@ --scala @SCALA213_VERSION@ -- \
     --install --env SPARK_HOME=/path/to/spark-3.5.8-bin-hadoop3
   ```
   Make sure the kernel's Scala binary version (`2.12` or `2.13`) matches `$SPARK_HOME/jars/scala-library-*`.
   Only set `SPARK_HOME` for kernels loading Spark from that distribution.
2. **Load `$SPARK_HOME/jars`** with `interp.load.cp` (excluding the distribution's Scala JARs and
   `spark-repl_*`, which would clash with Almond's own):
   ```scala
   interp.load.cp {
     val sparkHome = os.Path(sys.env.getOrElse("SPARK_HOME", sys.error("SPARK_HOME not set")))
     os.list(sparkHome / "jars")
       .filter(_.ext == "jar")
       .filterNot { jar =>
         jar.last.startsWith("scala-library-") ||
         jar.last.startsWith("scala-reflect-") ||
         jar.last.startsWith("scala-compiler-") ||
         jar.last.startsWith("spark-repl_")
       }
       .map(_.toNIO)
   }
   ```
   (To avoid running this in every notebook, put it in a [`--predef`](install-options.md#--predef)
   script.)
3. **Load `almond-spark` explicitly and create the session**:
   ```scala
   //> using dep "sh.almond::almond-spark:_"

   import org.apache.spark.sql._

   val spark = NotebookSparkSession.builder()
     .master("spark://localhost:7077")
     .getOrCreate()
   ```

When `SPARK_HOME` is set:
- `$SPARK_HOME/jars` (and any entries in `SPARK_DIST_CLASSPATH`, for Hadoop-free builds) are treated
  as already present on executors and excluded from `spark.jars` — only Almond runtime JARs and
  extra notebook dependencies are shipped.
- On YARN, `spark.yarn.jars` is populated from the distribution unless you set it yourself or call
  `.sendSparkYarnJars(false)`.

### Loading `spark-defaults.conf`

Setting `SPARK_HOME` does not automatically read `$SPARK_HOME/conf/spark-defaults.conf`. To load a
configuration file, either:
- set `SPARK_CONF_DEFAULTS` (or `SPARK_CONF_DEFAULTS_<major><minor>`, e.g. `SPARK_CONF_DEFAULTS_42`)
  in the kernel's environment, or
- call `.loadConf("/path/to/spark-defaults.conf")` on `NotebookSparkSession.builder()`.

`NotebookSparkSession.builder()` also honors `SPARK_MASTER` as the default master when `.master(…)`
is not called.

## Spark Connect (experimental)

With [Spark Connect](https://spark.apache.org/docs/latest/spark-connect-overview.html) (Spark
3.5.1+ or 4.x, Scala 2.13 only), the notebook runs a thin gRPC client against a remote Spark
Connect server instead of hosting the Spark driver in the kernel.

Use `sh.almond::ammonite-spark-connect` (`0.16.0+`) in a notebook **without** classic `spark-sql`
(the two cannot share a classpath):
```scala
//> using dep "org.apache.spark::spark-connect-client-jvm:4.2.0"
//> using dep "sh.almond::ammonite-spark-connect:_"

import org.apache.spark.sql._

val spark = AmmoniteSparkConnectSession.builder()
  .remote("sc://localhost:15002") // defaults to SPARK_REMOTE if omitted
  .getOrCreate()

spark.range(100).count()
```
`AmmoniteSparkConnectSession.builder()` uploads compiled cell classes and dependencies (including
dependencies added mid-session) as artifacts to the Connect server and closes the session on kernel
exit. Because Connect has no `SparkContext`, use the `Dataset` / `DataFrame` API and UDFs rather
than RDDs.

## Troubleshooting

### `AnalysisException` when calling `.toDS`

Case classes defined in notebook cells work directly with `.toDS` on Spark 3.0+. Case classes
defined inside a predef script or external Ammonite script are not recognized automatically by
Spark's encoder; register their enclosing scope with `OuterScopes.addOuterScope(this)` in the same
block:
```scala
import spark.implicits._

org.apache.spark.sql.catalyst.encoders.OuterScopes.addOuterScope(this)
case class Foo(id: String, value: Int)

val ds = List(Foo("Alice", 42), Foo("Bob", 43)).toDS
```

For full details and compatibility tables, see the
[almond-spark README](https://github.com/almond-sh/almond-spark#readme).
