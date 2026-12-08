---
title: Writing custom kernels
---

The `kernel` module of Almond implements the Jupyter protocol, independently of the
Scala interpreter of Almond. It can be used to write Jupyter kernels in Scala, for the
language of your choice.

The Almond sources contain a demo kernel relying on it, the
[echo kernel](https://github.com/almond-sh/almond/tree/main/modules/echo). It depends on
- the `kernel` module, `sh.almond::kernel:@VERSION@`, added with
  `mvn"sh.almond::kernel:@VERSION@"` in the `mvnDeps` of a [Mill](https://mill-build.org) module,
  `//> using dep sh.almond::kernel:@VERSION@` with [Scala CLI](https://scala-cli.virtuslab.org), or
  `"sh.almond" %% "kernel" % "@VERSION@"` in the `libraryDependencies` of an
  [sbt](https://www.scala-sbt.org) project,
- [case-app](https://github.com/alexarchambault/case-app), to parse its command-line arguments
  (case-app can be replaced by the command-line parsing library of your choice).

You can try it with
```text
$ cs launch --use-bootstrap @EXTRA_COURSIER_ARGS@sh.almond:echo_3:@VERSION@ -- --install
```
then pick the "Echo" kernel in Jupyter.

The echo kernel mainly consists in
- [`EchoInterpreter`](https://github.com/almond-sh/almond/blob/main/modules/echo/src/main/scala/almond/echo/EchoInterpreter.scala),
  an implementation of
  [`almond.interpreter.Interpreter`](https://github.com/almond-sh/almond/blob/main/modules/shared/kernel/src/main/scala/almond/interpreter/Interpreter.scala),
  that runs the code of cells (here, it just echoes it back), and optionally answers completion
  and inspection requests,
- [`EchoKernel`](https://github.com/almond-sh/almond/blob/main/modules/echo/src/main/scala/almond/echo/EchoKernel.scala),
  a small application that either installs the kernel, when passed `--install`, or actually
  runs it, when Jupyter launches it with a connection file.

When implementing a custom kernel, you may want to re-use `EchoKernel` almost as is,
instantiating your own `Interpreter` instead of `EchoInterpreter`. You may optionally handle
command-line arguments differently, or add extra command-line options to pass to your
`Interpreter` implementation.

For the kernel installation to work out-of-the-box, the kernel should be launched via
[coursier](https://get-coursier.io) in one way or another, like the Almond kernel is. (It is
possible nonetheless to rely on e.g. uber JARs, by tweaking the `arg` or `command` fields of
the installation options, see [`--arg`](install-options.md#--arg) and [`--command`](install-options.md#--command).)
To test your kernel locally, publish it locally (with `./mill <module>.publishLocal` with Mill,
`scala-cli --power publish local .` with Scala CLI, or `publishLocal` with sbt), note its
organization, module name, and version, then install it with
```text
$ cs launch --use-bootstrap organization:module-name_3:version -- --install
```
Your kernel should then be listed in [JupyterLab](https://jupyterlab.readthedocs.io) and
[Jupyter Notebook](https://jupyter-notebook.readthedocs.io).
