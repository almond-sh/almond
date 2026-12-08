---
title: Interactive widgets
---

[almond-widgets](https://github.com/almond-sh/almond-widgets) brings
[Jupyter widgets](https://ipywidgets.readthedocs.io) (ipywidgets 8) to Almond notebooks: sliders,
buttons, text fields, dropdowns, date pickers, file uploads, layouts, and custom JavaScript
widgets whose state stays synchronized with the Scala kernel.

```scala
//> using dep "sh.almond::widgets:0.1.0"

import almond.widgets._

val slider = IntSlider(value = 5, min = 0, max = 10, description = "n")
val label  = Label()
slider.value.observe { n =>
  label.value() = s"n² = ${n * n}"
}

VBox(Seq(slider, label))
```

## Requirements

- **Almond version**: requires Almond `0.16.0` or later. `sh.almond::widgets` is versioned
  independently of Almond (pass an explicit version such as `0.1.0`, not `_`).
- **Front-end extension**:
  - In **JupyterLab** or **Jupyter Notebook 7**, install `jupyterlab_widgets` (or `ipywidgets`,
    which depends on it) in the Python environment running Jupyter:
    ```bash
    pip install jupyterlab_widgets
    ```
  - **VS Code** renders Jupyter widgets out of the box.

## Creating and displaying widgets

Create widgets via their companion object's `apply` method, passing initial values for any
properties:
```scala
val text = Text(value = "Hello", placeholder = "Type something", description = "Text:")
```

A widget is displayed automatically when it is the result of a bare expression at the end of a cell.
Widgets assigned to a `val` are not displayed automatically so you can compose them into
containers first:
```scala
val a = IntSlider(description = "a")
val b = IntSlider(description = "b")
HBox(Seq(a, b)) // displays a and b side by side
```

Call `.display()` on any widget to show it from anywhere inside a cell. A widget can be displayed
multiple times; all views stay synchronized.

## Properties and observers

Each widget property is a `Prop[T]`, read with `()` and updated with `() =`:
```scala
val slider = FloatSlider(value = 0.5, max = 1.0)
slider.value()       // current value (updated as the user moves the slider)
slider.value() = 0.8 // updates the slider in the front-end
slider.max() = 2.0
```

Property names are camelCase versions of their ipywidgets names (`readout_format` →
`readoutFormat`). Nullable properties in ipywidgets are `Option`s, except CSS values and tooltips
where an empty string means unset.

React to property changes (from either user interaction or kernel updates) with `observe` or
`observeChange` (which receives both old and new values):
```scala
val sub = slider.value.observe(v => println(s"new value: $v"))
sub.cancel() // unsubscribe
```

Batch multiple property changes into a single message with `holdSync`:
```scala
slider.holdSync {
  slider.max() = 10.0
  slider.value() = 5.0
}
```

## Buttons and selection widgets

### Buttons

```scala
val button = Button(description = "Click me", buttonStyle = "success", icon = "check")
button.onClick {
  println("clicked")
}
button
```

### Selection widgets

`Dropdown`, `RadioButtons`, `Select`, `ToggleButtons`, `SelectionSlider`, `SelectMultiple`, and
`SelectionRangeSlider` can hold arbitrary Scala values — only their string labels (`toString` by
default, or custom `labels`) are sent to the browser:
```scala
val dropdown = Dropdown(
  options = Seq(1, 2, 3),
  labels = Seq("one", "two", "three"),
  value = Some(2),
  description = "Number:"
)
dropdown.value() // Some(2): Option[Int]
dropdown.label() // Some("two")
dropdown.setOptions(Seq(4, 5))
```

## Containers and layout

Combine widgets with `HBox`, `VBox`, `Box`, `GridBox`, `Tab`, `Accordion`, and `Stack`, and style
them with CSS properties via `Layout`:
```scala
val buttons = (1 to 4).map(i => Button(description = s"Button $i"))
GridBox(
  children = buttons,
  layout = Layout(gridTemplateColumns = "repeat(2, 150px)", gridGap = "4px")
)
```
```scala
Tab(
  children = Seq(IntSlider(), Text()),
  titles = Seq("Slider", "Text")
)
```

## Output widgets

`Output` widgets provide an embedded output area. Use `capture` to route `println` / `Console.out`
/ `Console.err` (and exceptions) from widget callbacks into the widget, since callbacks run when
no cell is executing:
```scala
val button = Button(description = "Run")
val out    = Output()
button.onClick {
  out.capture {
    println("Button clicked")
  }
}
VBox(Seq(button, out))
```
To send rich Almond [displays](api-jupyter.md#display) (HTML, images, plots, …) into an `Output`
widget, pass its `outputHandler`:
```scala
Html("<b>Bold</b>").display()(out.outputHandler)
```

## `interact`

`interact` renders a set of controls and automatically re-runs a function whenever any control
changes, displaying its output and return value underneath:
```scala
interact(IntSlider(value = 5, max = 25), Checkbox(description = "double")) { (n, double) =>
  if (double) 2 * n else n
}
```

## Linking widgets

- `jslink` / `jsdlink` link widget properties directly in the browser (staying responsive even when
  the kernel is busy or disconnected).
- `link` / `dlink` link widget properties in the kernel.

(`jsdlink` and `dlink` are one-way links from the first property to the second.)
```scala
val slider = IntSlider()
val text   = IntText()
jslink(slider.value, text.value)
HBox(Seq(slider, text))
```

## Binary media and file uploads

`Image`, `Video`, and `Audio` widgets transfer binary data as Jupyter binary buffers:
```scala
Image.fromFile("plot.png")
```

`FileUpload` lets users upload files from the browser to the Scala kernel:
```scala
val upload = FileUpload(accept = ".csv", multiple = true)
upload.value.observe { files =>
  for (file <- files)
    println(s"${file.name}: ${file.size} bytes")
}
upload
```

## Custom widgets

### With `anywidget`

Write custom JavaScript/ESM widgets without building a separate JupyterLab extension by extending
`AnyWidget` (requires `pip install anywidget` in Jupyter's Python environment):
```scala
class Counter extends AnyWidget(
  esm = """
    function render({ model, el }) {
      const button = document.createElement("button");
      const update = () => { button.textContent = `count is ${model.get("count")}`; };
      button.addEventListener("click", () => {
        model.set("count", model.get("count") + 1);
        model.save_changes();
      });
      model.on("change:count", update);
      update();
      el.appendChild(button);
    }
    export default { render };
  """
) {
  val count = prop("count", 0)
}

val counter = new Counter
counter.count.observe(n => println(s"count: $n"))
counter
```

### Other front-end widget libraries

Any third-party ipywidgets-compatible front-end extension can be driven via `GenericWidget`, or by
subclassing `DOMWidget` and declaring synced properties with `prop`:
```scala
class MyWidget(implicit manager: WidgetManager) extends DOMWidget(manager) {
  def modelName          = "MyModel"
  def modelModule        = "my-widgets"
  def modelModuleVersion = "^1.0.0"
  def viewName           = Some("MyView")
  def viewModule         = "my-widgets"
  def viewModuleVersion  = "^1.0.0"
  val layout             = prop("layout", Layout())
  val count              = prop("count", 0)
}
```

## Concurrency, libraries, and page reload

- **Concurrent callbacks**: unlike IPython, Almond executes widget callbacks (`observe`, `onClick`)
  on the kernel's comm-handling thread even while another cell is running. Users can interact with
  widgets during long computations, so synchronize access to mutable state shared between cells and
  callbacks.
- **Using from libraries**: widgets take an implicit `WidgetManager` (derived automatically in
  cells from the kernel's implicit `CommHandler`). Library methods can ask for an implicit
  `WidgetManager` or `almond.interpreter.api.CommHandler`.
- **Page reload**: when a notebook page is reloaded in JupyterLab while the kernel stays alive, the
  front-end requests the latest state of active widgets from the kernel and restores them.

## Available widgets

`almond-widgets` generates classes directly from the
[ipywidgets 8 model schema](https://github.com/jupyter-widgets/ipywidgets/blob/main/packages/schema/jupyterwidgetmodels.latest.md):

`Accordion`, `Audio`, `BoundedFloatText`, `BoundedIntText`, `Box`, `Button`, `Checkbox`,
`ColorPicker`, `ColorsInput`, `Combobox`, `Controller`, `DatePicker`, `Datetime`, `Dropdown`,
`FileUpload`, `FloatLogSlider`, `FloatProgress`, `FloatRangeSlider`, `FloatSlider`, `FloatText`,
`FloatsInput`, `GridBox`, `HBox`, `HTML`, `HTMLMath`, `Image`, `IntProgress`, `IntRangeSlider`,
`IntSlider`, `IntText`, `IntsInput`, `Label`, `Layout`, `NaiveDatetime`, `Output`, `Password`,
`Play`, `RadioButtons`, `Select`, `SelectMultiple`, `SelectionRangeSlider`, `SelectionSlider`,
`Stack`, `Tab`, `TagsInput`, `Text`, `Textarea`, `Time`, `ToggleButton`, `ToggleButtons`, `VBox`,
`Valid`, `Video`, style widgets (`SliderStyle`, `ButtonStyle`, …), and `Link` / `DirectionalLink`.

See the [almond-widgets repository](https://github.com/almond-sh/almond-widgets) and its
[example notebook](https://github.com/almond-sh/almond-widgets/blob/main/examples/widgets.ipynb)
for more details.
