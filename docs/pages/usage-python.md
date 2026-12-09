---
title: Python & ScalaPy
---

Almond can run Python code alongside Scala in the same notebook and the same JVM process, backed by
[ScalaPy](https://scalapy.dev) and [almond-scalapy](https://github.com/almond-sh/almond-scalapy).
You can write `%%python` cells, pass values back and forth between Scala and Python, call Python
libraries directly from Scala, and render rich Python objects (Matplotlib plots, pandas DataFrames,
HTML, SVG, LaTeX, …) inline.

## Quick start

Enable Python support in any notebook with a `//> using python` directive:
```scala
//> using python
```
Then run Python in cells starting with `%%python`:
```python
%%python
import numpy as np
xs = np.linspace(0, 1, 5)
print("mean:", xs.mean())
xs * 10
```

`//> using scalapy` is an alias for `//> using python`. Both accept an optional ScalaPy version
(default: `@SCALAPY_VERSION@`), such as `//> using scalapy @SCALAPY_VERSION@`. Under the hood, the
directive adds ScalaPy and `sh.almond::almond-scalapy` to the classpath, imports
`me.shadaj.scalapy.py`, and calls `almond.scalapy.initPython()`.

## `%%python` cells

Cells starting with `%%python` execute in the embedded Python interpreter (this works whether or
not [`--toree-magics`](usage-toree.md) is enabled):

- **Output and results**: `print(...)` and `sys.stderr` stream to the cell output. The last
  expression is displayed as the cell result unless followed by `;`.
- **Rich displays**: cell results and values passed to `display(...)` inside a Python cell are
  rendered using their IPython `_repr_*_` methods (`_repr_html_`, `_repr_png_`, `_repr_jpeg_`,
  `_repr_svg_`, `_repr_markdown_`, `_repr_latex_`, `_repr_javascript_`).
- **Matplotlib**: unless `MPLBACKEND` is set, `almond-scalapy` configures Matplotlib so figures
  display automatically when a cell completes or on `plt.show()`:
  ```python
  %%python
  import matplotlib.pyplot as plt
  plt.figure(figsize=(5, 2.5))
  plt.plot([1, 2, 3, 4], [1, 4, 9, 16])
  plt.title("Squares");
  ```
- **Errors and interrupts**: Python exceptions display their Python traceback, and interrupting the
  kernel raises `KeyboardInterrupt` inside the Python cell.

## Sharing values between Scala and Python

### Accessing Python globals from Scala

`%%python` cells execute in ScalaPy's global namespace, so anything they define is immediately
accessible from Scala via `py.Dynamic.global`:
```scala
py.Dynamic.global.xs.sum().as[Double]
```

### Passing inputs (`-i`) and outputs (`-o`)

Pass `-i` (`--input`) on the `%%python` line to expose Scala values as Python globals before the
cell runs, and `-o` (`--output`) to bind Python globals back into Scala values afterwards
(optionally converting to a Scala type with `:Type`):
```scala
val prices = Seq(12.5, 8.0, 20.0)
```
```python
%%python -i prices -o total:Double,stats
total = sum(prices) * 1.2
stats = {"min": min(prices), "max": max(prices)}
```
```scala
total / prices.length                  // Double
stats.bracketAccess("max").as[Double]  // stats is a py.Dynamic
```
- `-i` accepts values ScalaPy can convert (numbers, strings, maps, tuples, `py.Any`, …) as well as
  Scala `Seq`s (copied to Python lists).
- `-o` supports generic Scala types containing commas, like `-o counts:Map[String, Int]`.
- Values bound with `-o` capture what the Python name points to when the cell finishes; later
  re-assignments in Python do not update the Scala `val`.

### Automatic binding (`--bind` and `autoBind`)

Pass `-b` / `--bind` to bind every top-level name defined by the cell (variables, functions,
classes — excluding names starting with `_` and imported modules) as Scala `py.Dynamic` values:
```python
%%python --bind
def greet(name):
    return f"Hello, {name}!"
```
```scala
greet("Scala").as[String]
```
Pass `--bind-imports` to bind imported module names too.

To bind top-level definitions in all `%%python` cells by default, call:
```scala
almond.scalapy.initPython(autoBind = true)
```
and pass `--no-bind` on any cell where you want to skip binding.

:::note
Cells using `-i`, `-o`, or bound names execute via generated Scala code and incur a Scala
compilation step. Plain `%%python` cells without bindings bypass Scala compilation and execute
directly in Python.
:::

## Calling Python directly from Scala

Because `//> using python` imports `me.shadaj.scalapy.py`, you can also call Python libraries
directly from Scala cells using ScalaPy:
```scala
val np  = py.module("numpy")
val arr = np.arange(1, 6)
arr.sum().as[Int] // 15
```

If you load ScalaPy manually instead of via `//> using python`:
```scala
//> using dep "dev.scalapy::scalapy-core:@SCALAPY_VERSION@"
import me.shadaj.scalapy.py
```
Almond automatically adds `sh.almond::almond-scalapy` to the classpath (see
[`--default-auto-dependencies`](install-options.md#--default-auto-dependencies)). Call:
```scala
almond.scalapy.initDisplay
```
to register a displayer for `py.Any` so Scala cells render Python objects (such as pandas
DataFrames, IPython display objects, or images) using their `_repr_*_` methods automatically.
(`initDisplay` and `initPython` must be called before anything else initializes ScalaPy so they can
configure the Python environment first.)

See the [ScalaPy documentation](https://scalapy.dev) and the
[ScalaPy example notebook](https://github.com/almond-sh/examples/blob/main/notebooks/scalapy.ipynb)
for more ScalaPy patterns.

## Python environment

By default, `almond-scalapy` picks the Python of the active virtual environment (`VIRTUAL_ENV`), or
the `python3` executable on `PATH` if no virtual environment is active, together with all packages
installed in it.

Start Jupyter from a Python environment containing the packages you want to use, for example with
[uv](https://docs.astral.sh/uv/):
```bash
uv run --with jupyterlab --with numpy --with matplotlib jupyter lab
```

To point ScalaPy at a different Python installation explicitly, set `SCALAPY_PYTHON_LIBRARY` (for
example `python3.12`) and `SCALAPY_PYTHON_PROGRAMNAME` (the path to the `python` executable),
either in the shell environment or via [`--env`](install-options.md#--env) when installing the
kernel.

## Current limitations

- Code completion and Shift+Tab inspections in `%%python` cells currently use the Scala compiler
  rather than Python introspection.
- Output written directly to file descriptors 1 and 2 by native C extensions (bypassing Python's
  `sys.stdout` / `sys.stderr`) is not captured in cell outputs.
- See the [almond-scalapy README](https://github.com/almond-sh/almond-scalapy) for additional
  details and updates.
