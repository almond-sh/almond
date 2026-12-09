---
title: JupyterLab extensions
---

Besides [completions and inspections](usage-completion.md), Almond integrates with several
JupyterLab extensions.

## Formatting cells with scalafmt

The [almond-scalafmt](https://github.com/almond-sh/almond-scalafmt) extension formats Scala code
cells with [scalafmt](https://scalameta.org/scalafmt) (requires JupyterLab 4.0+). Install it in
the Python environment of JupyterLab:
```bash
pip install almond-scalafmt
```
No JupyterLab rebuild or Node.js installation is required: the extension ships prebuilt.

When a notebook uses the Almond kernel, the extension adds two commands (find them in the command
palette via <kbd>Ctrl</kbd>+<kbd>Shift</kbd>+<kbd>C</kbd> / <kbd>Cmd</kbd>+<kbd>Shift</kbd>+<kbd>C</kbd>
by typing `scalafmt`):
- **Format Selected Cells with scalafmt** (also in the right-click context menu of code cells),
- **Format All Code Cells with scalafmt**.

You can assign keyboard shortcuts to them in **Settings → Settings Editor → Keyboard Shortcuts**,
and undo formatting in any cell with <kbd>Ctrl</kbd>+<kbd>Z</kbd> / <kbd>Cmd</kbd>+<kbd>Z</kbd>.
Read-only cells and cells edited while formatting is running are left untouched.

### Configuring scalafmt

Configure scalafmt per notebook under the `scalafmt` key of the notebook metadata (**Property
Inspector** in the right sidebar → **Advanced Tools**). Use a JSON object with any
[scalafmt settings](https://scalameta.org/scalafmt/docs/configuration.html), either nested or with
dotted keys as in `.scalafmt.conf`:
```json
{
  "scalafmt": {
    "maxColumn": 80,
    "rewrite.rules": ["RedundantBraces"],
    "align": { "preset": "more" }
  }
}
```
By default, Almond selects its built-in scalafmt version and a dialect matching the kernel's Scala
version. Formatting is performed by the kernel and can be disabled at install time with
[`--scalafmt=false`](install-options.md#--scalafmt).

## Variable inspector

The [variable inspector](https://github.com/jupyterlab-contrib/jupyterlab-variableInspector)
extension displays a live table of variables defined in the notebook along with their types and
values. Install it in the Python environment of JupyterLab:
```bash
pip install lckr-jupyterlab-variableinspector
```
Open it via **Open Variable Inspector** in a notebook's context menu or from the command palette.

By default, Almond starts tracking variables once the inspector is opened, so variables from
earlier cells are not listed. `lazy val`s and parameterless `def`s appear as `[lazy]` and `[def]`
without evaluating them. The inspector's matrix view and variable deletion are not supported by
Almond.

Install with [`--variable-inspector=true`](install-options.md#--variable-inspector) to track
variables from the start of every session, or `--variable-inspector=false` to disable tracking
altogether.

## Extensions for widgets and plotting

Some Almond libraries rely on standard JupyterLab front-end extensions to render rich content:
- **Interactive widgets ([almond-widgets](usage-widgets.md))**: install `jupyterlab_widgets`
  (`pip install jupyterlab_widgets`). For custom `AnyWidget` widgets, also install `anywidget`
  (`pip install anywidget`).
- **Interactive Plotly charts ([plotly-scala](usage-plotting.md#plotly-scala))**: install the
  `plotly` Python package (`pip install plotly`), which bundles the `jupyterlab-plotly` renderer
  extension.

## Debugger (experimental)

Almond supports the built-in
[JupyterLab debugger](https://jupyterlab.readthedocs.io/en/latest/user/debugger.html) (enabled by
default on Java 17 to 23). See the dedicated [Debugger](usage-debugger.md) page for setup, usage,
and details.
