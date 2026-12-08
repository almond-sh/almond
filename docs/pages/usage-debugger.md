---
title: Debugger
---

Almond includes experimental support for the built-in
[JupyterLab debugger](https://jupyterlab.readthedocs.io/en/latest/user/debugger.html), backed by
[scala-debug-adapter](https://github.com/scalacenter/scala-debug-adapter) and the JVM Debug Wire
Protocol (JDWP).

You can set breakpoints in code cells, step through code, inspect the call stack and local
variables, and step into the sources of loaded libraries.

## Enabling and disabling the debugger

Debugger support is **enabled by default** when the kernel is installed on **Java 17 to 23**.

- To disable it at install time:
  ```bash
  cs launch --use-bootstrap almond -- --install --debugger=false
  ```
- To opt in on other Java versions (such as Java 24+ or Java 11):
  ```bash
  cs launch --use-bootstrap almond -- --install --debugger
  ```

:::note Why Java 24+ is opt-in
JDK 24 removed the JDWP option (`onjcmd`) that Almond relies on to activate the debug agent only on
demand. On Java 24 and later, Almond starts the agent via `onthrow`, which inspects every thrown
exception until the debugger is attached and can slow down exception-heavy code. For that reason,
the debugger is not enabled by default on Java 24+.
:::

### Requirements

- **JDK (not JRE)**: the kernel runs with a JDWP agent (`-agentlib:jdwp=…`), which requires a full
  JDK. (Note that the default Docker images ship a JRE.)
- **First-time download**: the first time you activate the debugger in a session, Almond downloads
  the debug adapter JARs via coursier.

## Using the debugger in JupyterLab

1. Open a Scala notebook in JupyterLab and click the **bug icon** in the notebook toolbar to enable
   the debugger and open the debugger sidebar.
2. Click in the left gutter next to any line of a code cell to set a breakpoint (a red dot
   appears).
3. Run the cell. Execution pauses at the breakpoint, highlighting the current line.
4. Use the debugger sidebar to inspect **Variables** and the **Call Stack**, and step **Over**,
   **Into**, **Out**, or **Continue**.

Helpful details:
- **Wrapper code is skipped**: Ammonite generates wrapper classes and result-printing code around
  each cell; Almond skips those frames automatically when stepping so you stay in your code.
- **Stepping into libraries**: stepping into methods of dependencies added with `//> using dep`
  opens their sources directly in JupyterLab, read from their source JARs.
- **Scala 3 stack frames**: Scala 3 kernels generally produce cleaner method and variable names in
  the call stack than Scala 2.

## Using with the newer launcher

The [newer launcher](install-advanced.md#creating-an-almond-launcher-and-installing-it---newer-launcher)
(`sh.almond::launcher`) supports `--debugger` as well, and forwards the JDWP agent options to the
kernel JVM it spawns (matching whatever `//> using jvm` and `//> using scala` directives the
notebook uses).

Because the actual Scala kernel only starts when the first cell containing code runs, activate the
debugger **after** running at least one code cell in a launcher-based notebook.

## Memory and security

- **Heap default**: with the newer launcher, enabling the debugger raises the default maximum heap
  size of the spawned kernel from 512 MB to 1 GB (overridable via `--java-opt` or
  `//> using javaOpt`; see [Memory](install-advanced.md#memory)).
- **Network isolation**: on Java 9 and later, the JDWP agent only opens a listening socket on a
  random **loopback** (`127.0.0.1`) port once you activate the debugger, and stops listening as
  soon as the kernel itself connects to it. The kernel holds that connection open for the rest of
  the session so no other process can attach to the agent.
