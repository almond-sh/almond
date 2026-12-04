---
title: Python cells
---

Almond can run Python code alongside Scala, in the same notebook and the same process, via
[ScalaPy](https://scalapy.dev). Start a notebook with
```scala
//> using python
```
Then cells starting with `%%python` are run by Python:
```python
%%python
import numpy as np
xs = np.linspace(0, 1, 5)
print("mean:", xs.mean())
xs * 10
```
What Python cells print goes to the cell output, and their last expression is their result
(unless it's followed by `;`). Results, and the values passed to the `display` function these cells
can call, are shown using their `_repr_*_` methods (`_repr_html_`, `_repr_png_`, …). Exceptions are
reported with their Python traceback, and interrupting a cell raises `KeyboardInterrupt` in it.
[Matplotlib](https://matplotlib.org) figures are shown when cells end, or on `plt.show()`.

`//> using scalapy` is the same as `//> using python`. Both accept a ScalaPy version, like
`//> using scalapy @SCALAPY_VERSION@` (@SCALAPY_VERSION@ by default). They add ScalaPy and
[almond-scalapy](https://github.com/almond-sh/almond-scalapy) to the class path, import
`me.shadaj.scalapy.py`, and enable `%%python` cells with `almond.scalapy.initPython()`.

## Python environment

The Python of the active virtual environment (`VIRTUAL_ENV`) is used, or the `python3` of the
`PATH` if there's none, along with its packages. Start Jupyter from a virtual environment where
the Python packages you need are installed, like
```text
$ uv run --with jupyterlab --with matplotlib jupyter lab
```
Set `SCALAPY_PYTHON_LIBRARY` (like `python3.12`) and `SCALAPY_PYTHON_PROGRAMNAME` (the path of the
`python` executable) to use another Python.

## Sharing values with Scala

Python cells run in the globals of ScalaPy, so that what they define can be accessed from Scala:
```scala
py.Dynamic.global.xs.sum().as[Double]
```

`-i` sets Scala values as Python globals before running a cell, and `-o` binds Python globals as
Scala values after it, converted to a Scala type if one is given:
```scala
val prices = Seq(12.5, 8.0, 20.0)
```
```python
%%python -i prices -o total:Double
total = sum(prices) * 1.2
```
```scala
total / prices.length
```

`--bind` binds all the names a cell defines (but the imported modules) as Scala values:
```python
%%python --bind
def greet(name):
    return f"Hello, {name}!"
```
```scala
greet("Scala").as[String]
```
Call `almond.scalapy.initPython(autoBind = true)` to do that in all Python cells, and
pass `--no-bind` to disable it in specific cells. Cells with `-i`, `-o`, or names to bind are run
via generated Scala code, and take a Scala compilation, unlike the other ones.

See the [almond-scalapy README](https://github.com/almond-sh/almond-scalapy#python-cells) for more
details.
