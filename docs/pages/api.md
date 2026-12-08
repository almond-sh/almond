---
title: API overview
hide_title: true
---

# User API

Almond exposes two complementary APIs inside every notebook session:

- **[Almond Jupyter API](api-jupyter.md)** (`kernel`, plus `almond.display.*` and `almond.input.Input`):
  rich displays, updatable outputs, progress bars, user prompts, comm channels (including binary
  buffers), execute/post-run/completion/inspection/interrupt hooks, exception handlers, execute
  request metadata, and JSON extensions via [almond-jackson](https://github.com/almond-sh/almond-jackson).
- **[Ammonite API](api-ammonite.md)** (`interp` and `repl`):
  programmatic access to the REPL internals — loading dependencies, JARs, and compiler plugins,
  adding repositories, configuring the Scala compiler, customizing the pretty-printer, inspecting
  history, and evaluating code.

Both APIs are available:
- directly [from notebook cells](api-access-instances.md#from-jupyter-cells) (by name or implicitly),
- [from libraries](api-access-instances.md#from-a-library) compiled against `scala-kernel-api` or
  `ammonite-repl-api` (see also [Writing libraries for Almond](dev-libraries.md)).
