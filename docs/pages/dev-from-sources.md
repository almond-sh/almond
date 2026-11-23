---
title: Installing from sources
---

## Prerequisites

You don't need to install a JVM to build Almond. Its Mill launcher downloads Mill as a
native executable, and Mill downloads the JVMs the build needs on its own: the one Mill
runs on, and the JDK 17 the oldest Scala 2 versions are built with (see
[below](#list-available-scala-versions)).

The only exceptions are Linux distributions whose GLIBC is older than 2.39, and Windows on
ARM: the native Mill executable can't run there, so the launcher falls back to a JVM-based
Mill, that needs a `java` command (Java 17 or later) on the `PATH`. You can install one with
your OS package manager (`apt`, `dnf`, …), or with the
[coursier](https://get-coursier.io/docs/cli-installation.html#native-launcher) command-line
and its [`cs java` command](https://get-coursier.io/docs/cli-java.html#setting-a-default-jvm-version).

Check-out the sources with git:
```text
$ git clone https://github.com/almond-sh/almond.git
$ cd almond
```

Almond is built with [Mill](https://mill-build.org). A Mill
launcher ships with Almond, so that you don't need to install Mill yourself.
We list below useful commands, to help get you started using Mill to build Almond.

## Run a Jupyter notebook server without installing a kernel

```text
$ ./mill -i dev.jupyter
```

This should
- build Almond, and publish its modules to a local Maven repository (`local-repo.localRepo`),
- install kernels for Scala 2.13 and Scala 3 from it, with the same command as the
  [installation instructions](quick-start-install.md), plus that repository, like
  `cs launch --use-bootstrap almond:<version> --scala 2.13.18 --channel app -r file:///…/local-repo -- --install …`,
  along with a "special" kernel, that runs the Almond launcher, then
- start JupyterLab in the `notebooks` directory, in the background.

The [example notebooks](#validate-the-example-notebooks) are available from JupyterLab,
under `examples`: `notebooks/examples` is a symbolic link to the `examples` directory,
so that changes made to them from JupyterLab end up in the Almond sources. Where
symbolic links can't be created (Windows without developer mode, say), the notebooks
get copied there instead. `notebooks/examples` is left as is if it already exists:
remove it to have it re-created.

The `almond` app descriptor these commands use is `app/almond.json`, rather than the one
of the [coursier apps channel](https://github.com/coursier/apps), that the installation
instructions use. The two are expected to be the same, which the release CI checks
(see `scripts/check-app-descriptor.sh`). When changing one, change the other too.

Like `runBackground` in Mill, this command returns once JupyterLab is started, and
prints the URLs it can be reached at. JupyterLab keeps running in the background, so
that you can keep using Mill (to rebuild the kernels for example). Running the
command again restarts JupyterLab, and
```text
$ ./mill dev.jupyterStop
```
stops it. Its output goes to log files printed by the command. The command also
returns their paths, so that `./mill show` prints them as JSON, which allows to
start JupyterLab and follow its output in one go:
```text
$ ./mill show dev.jupyter | jq -r '.[]' | xargs tail -f
```

Neither JupyterLab nor Python need to be installed: the command downloads
[uv](https://docs.astral.sh/uv/), which then sets up a Python environment with the
Jupyter versions pinned in `examples/uv.lock` on the fly. To use a `uv` binary
you already have instead, set the `ALMOND_UV` environment variable to its path.

From the JupyterLab instance, select the kernel "Scala 2.13.18 (sources)" or
"Scala 3.10.1 (sources)" (the exact Scala versions can differ, see the
[Scala versions](#list-available-scala-versions) commands below).

The [xeus-python](https://github.com/jupyter-xeus/xeus-python) kernel is also available,
as "Python . (XPython)" (kernel id `xpython`, the display name comes as is from its
package), along with its "raw" variant and the standard Python kernel (ipykernel). These
come from the Python environment of JupyterLab, at the versions pinned in
`examples/uv.lock`. As xeus-python is built on
[xeus](https://github.com/jupyter-xeus/xeus) and
[xeus-zmq](https://github.com/jupyter-xeus/xeus-zmq), this is handy to compare how
Almond and xeus kernels behave. `dev.jupyterConsole` can run it too, with
`./mill -i dev.jupyterConsole --kernel=xpython`. (No xeus-python wheels exist for Linux
ARM64, so it isn't installed there.)

JupyterLab starts with a few settings changed from its defaults: its theme follows
the system one (light or dark), editors indent with 2 spaces,
[completions are shown while typing](usage-completion.md) (including those of
jupyterlab-lsp), and the hover boxes of jupyterlab-lsp show up without holding Ctrl,
after 150 ms. These are listed in
`examples/jupyterlab-overrides.json`. Anything you change in the settings still takes
precedence.

JupyterLab comes with the
[variable inspector](https://github.com/jupyterlab-contrib/jupyterlab-variableInspector)
extension, and the kernels are started with `--variable-inspector`, which enables Almond's
support for it. Open it with "Open Variable Inspector", from the context menu of a notebook
or from the command palette: it lists the variables defined in the notebook, along with
their types and values.

It also comes with the
[almond-scalafmt](usage-extensions.md#formatting-cells-with-scalafmt) extension, which
formats Scala cells with scalafmt (see
[below](#use-the-scalafmt-extension-from-its-sources) to use it from its sources instead).

JupyterLab also comes with [Jupyter AI](https://jupyter-ai.readthedocs.io/), which lets
you chat with Claude and Codex. Open the "Jupyter Chat" panel from the left sidebar
(speech bubbles icon), click "New chat", then pick an agent from the menu at the
bottom left of the message box (it shows "No one" initially). Chats are saved as
`.chat` files, next to the notebooks.

Jupyter AI talks to Claude and Codex through the [ACP](https://agentclientprotocol.com/)
agents `claude-agent-acp` and `codex-acp`, that the command installs with npm, at the versions pinned in
`examples/acp-agents/package-lock.json` (nothing gets installed globally). This
requires Node.js 22 or later on the `PATH`: without npm, the command only prints a
warning, and these two personas aren't available. The agents use your existing
Claude Code and Codex credentials (or the `ANTHROPIC_API_KEY` / `OPENAI_API_KEY`
environment variables).

Jupyter AI also ships an MCP server (`jupyter_server_mcp`), that lets MCP clients,
like these personas, read and edit notebooks, run cells and run JupyterLab commands.
That server doesn't require the Jupyter token, nor any other credentials: any process
running on the machine could use it. So it's disabled by default. Pass `--mcp` to
enable it:
```text
$ ./mill -i dev.jupyter --mcp
```
It then listens on a free port of `localhost`, that the command prints, rather than
on its default port (3001), so that servers started from different worktrees don't
clash. Pass `--MCPExtensionApp.mcp_port=…` along with `--mcp` to pick its port.

The same server also serves the Jupyter Notebook UI (the classic, single-document
one, [Notebook 7](https://jupyter-notebook.readthedocs.io/)) under `/tree`, next to
JupyterLab under `/lab`. Switch between them from the View menu ("Launch Jupyter
Notebook File Browser" or "Open in Jupyter Notebook" in JupyterLab, "Open in
JupyterLab" in the notebook UI), or change the URL by hand. To land on the classic
UI by default, pass `--classic`:
```text
$ ./mill -i dev.jupyter --classic
```

Optionally, pass a Scala version and / or JupyterLab options, like
```text
$ ./mill -i dev.jupyter 2.12.21
$ ./mill -i dev.jupyter --ip=192.168.0.1
$ ./mill -i dev.jupyter 2.12.21 --ip=192.168.0.1
```
(If specified, the Scala version needs to be passed first.) A Scala version replaces the
default one with the same binary version (`2.13.17` replaces the Scala 2.13 kernel, say), or
gets its own kernel next to the default ones (`2.12.21` adds a Scala 2.12 kernel).

If you reach JupyterLab through a reverse proxy that handles HTTPS (Tailscale
serve for example), pass the address you use in your browser with `--base-address`:
```text
$ ./mill -i dev.jupyter --base-address=https://pc-home.tail381281.ts.net:36227 --no-browser
```
JupyterLab then displays its URLs with that address, accepts requests and websocket
connections coming through it, and trusts the `X-Forwarded-*` headers set by the
proxy. Other options (like `--no-browser` above, or `--port=…` to pick the local
port the proxy forwards to) are passed to JupyterLab as is.

### Use the scalafmt extension from its sources

To work on [almond-scalafmt](https://github.com/almond-sh/almond-scalafmt), the
JupyterLab extension formatting cells with scalafmt, point the `ALMOND_SCALAFMT_EXTENSION`
environment variable at its sources (an absolute path, or a path relative to the Almond
sources):
```text
$ git clone https://github.com/almond-sh/almond-scalafmt.git work/almond-scalafmt
$ ALMOND_SCALAFMT_EXTENSION=work/almond-scalafmt ./mill -i dev.jupyter
```
`dev.jupyter` and `dev.jupyterCmd` then build
the extension, and enable it in JupyterLab and in the Jupyter Notebook UI. The extension
needs to be a JupyterLab 4 prebuilt extension (with a `jupyterlab.outputDir` field in its
`package.json`), and building it requires Node.js on the `PATH`. Its sources are copied
under `out/dev/scalafmtExtension.dest` and built there, with the `jlpm` command of the
Python environment of JupyterLab (nothing gets written to the extension sources). If
the directory `ALMOND_SCALAFMT_EXTENSION` points at doesn't exist, the commands print a
warning and use the latest almond-scalafmt release instead, like they do when
`ALMOND_SCALAFMT_EXTENSION` isn't set.

After changing the extension sources, run the command again: it rebuilds the extension
(keeping its dependencies around, so that this only takes a few seconds), and
`dev.jupyter` restarts JupyterLab with it. Reload JupyterLab from your
browser to pick it up.

### Use JupyterLab and jupyterlab-lsp from their sources

To work on JupyterLab itself, or on [jupyterlab-lsp](https://github.com/jupyter-lsp/jupyterlab-lsp),
clone them under `work`:
```text
$ git clone https://github.com/jupyterlab/jupyterlab.git work/jupyterlab
$ git clone https://github.com/jupyter-lsp/jupyterlab-lsp.git work/jupyterlab-lsp
```
The `dev.jupyter*` commands then use them, if these directories exist. Point the
`ALMOND_JUPYTERLAB` and `ALMOND_JUPYTERLAB_LSP` environment variables at other
checkouts to use those instead (absolute paths, or paths relative to the almond
sources), or set them to an empty value not to use them.

JupyterLab gets built in its checkout (with `jlpm install` and `jlpm run build`), and
runs in dev mode, serving the application built from the packages of the checkout.
It's installed, in editable mode, in a Python environment of its own (a uv project
under `out/dev/sourcesPythonProject.dest`), along with the dependencies of
`examples/pyproject.toml`. jupyterlab-lsp gets copied under
`out/dev/jupyterLabLspExtension.dest`, and built there, against the packages of the
JupyterLab checkout, which are linked from it (or against its own dependencies, if
JupyterLab isn't used from its sources). Its extension is then enabled in
JupyterLab, like the scalafmt one above. Building them requires Node.js on the `PATH`.

The commands rebuild JupyterLab and jupyterlab-lsp whenever their sources change,
committed or not (except for ignored files and changes in submodules).

When jupyterlab-lsp is used from its sources, the kernels the commands install get
`--lsp`, and answer the LSP requests of jupyterlab-lsp. These are actually handled by
[Plasmon](https://github.com/plasmon-scala/plasmon). If it's cloned under `work/plasmon`
(or if `ALMOND_PLASMON` points at another checkout of it), the commands build its JVM
launcher, and pass it to the kernels with `--plasmon`. Else, the kernels use the latest
native launcher of Plasmon, from [its nightly release](https://github.com/alexarchambault/plasmon/releases/tag/nightly),
that they download via the coursier cache when they first need Plasmon (and check for
updates once a day). Each kernel then writes the code of its cells under a session
directory, like Ammonite does, starts a BSP server for its session, and runs Plasmon,
connected to that BSP server.

"Jump to definition" often leads outside of the `notebooks` directory, the root
directory of JupyterLab, to the sources of dependencies Plasmon extracts under the
session directory of the kernel. JupyterLab only opens files under its root directory,
but jupyterlab-lsp gets around that via a `.lsp_symlink` symbolic link to `/` in it (see
[its README](https://github.com/jupyter-lsp/jupyterlab-lsp#installation)). So when
jupyterlab-lsp is used, the commands create `notebooks/.lsp_symlink`, and start
JupyterLab with `--ContentsManager.allow_hidden=True`, so that it serves that hidden
link. Note that this makes all the files of the machine readable and writable via the
JupyterLab server, like its terminals and kernels already allow.

## Get the command to run JupyterLab yourself

```text
$ ./mill show dev.jupyterCmd
```

This installs the kernels like `dev.jupyter` does, but
instead of starting JupyterLab, it prints the shell command line to do so, as a JSON
string: a `cd` to the workspace, the environment variables to set, then the command
itself, quoted as needed for POSIX shells:
```text
"cd /path/to/almond && JAVA_HOME=… PATH=… JUPYTER_PATH=… …/uv run --project /path/to/almond/examples --frozen jupyter lab …"
```

Pass it to `eval` to run JupyterLab, with jq for example:
```text
$ ( eval "$(./mill show dev.jupyterCmd | jq -r .)" )
```
(The subshell keeps the `cd` from changing the current directory of your shell.)
Like `dev.jupyter`, it accepts a Scala version, `--classic`, `--base-address`, `--mcp`,
and JupyterLab options.

`dev.jupyterFast` and `dev.jupyterCmdFast` are the same as `dev.jupyter` and `dev.jupyterCmd`.

## Run a Jupyter console

```text
$ ./mill -i dev.jupyterConsole
```

This installs the kernels like `dev.jupyter` does, then runs `jupyter console` on the
Scala 2.13 kernel. Pass a Scala version first to run another one, like
`./mill -i dev.jupyterConsole 3.10.1`, and `jupyter console` options after it.

`jupyter console` sends the standard error of the kernel to the terminal, so the kernels
it runs log to files rather than to their standard error, under
`out/dev/jupyterConsole0.dest/logs` (one file per kernel id). The command prints the
`tail -F` command to follow them.

## Build a kernel launcher

```text
$ ./mill dev.launcherFast
```

Once done building, this should print the path to the kernel launcher, like
`out/scala/scala-kernel/2.13.3/launchers/2.13.18/unixLauncherFast/dest/launcher` (2.13.3
being the Scala version the modules published for Scala 2.13 are built with, 2.13.18 the one
the kernel runs).

Optionally, pass a Scala version, like
```text
$ ./mill dev.launcherFast --scalaVersion 2.12.21
```

You can then run that launcher to install it on your system:
```text
$ out/scala/scala-kernel/2.13.3/launchers/2.13.18/unixLauncherFast/dest/launcher --install
```
Pass `--help` or see [this page](install-options.md) for the available options.

## Watch for source changes

You can re-build a launcher upon source changes with
```text
$ ./mill -w dev.launcherFast
```

If you [ran a JupyterLab server from the Almond sources](#run-a-jupyter-notebook-server-without-installing-a-kernel),
its kernels load the Almond JARs from the local repository. Re-publish them there upon source
changes with
```text
$ ./mill -w local-repo.localRepo
```
then restart the kernel from a notebook via JupyterLab to pick them up.

## Useful commands

### List available Scala versions
```text
$ ./mill -i dev.scalaVersions
2.13.18
2.13.17
…
```

The modules we publish are cross-published for binary Scala versions, and built with the
oldest full Scala version we support for each of them - those are the cross values to pass
to the modules themselves, while their tests are cross-built over the full Scala versions:
```text
$ ./mill -i dev.binaryScalaVersions
3.3.9
2.13.3
2.12.8
```

The oldest Scala 2 versions we support (2.12.x before 2.12.18, 2.13.x before 2.13.11) can't
run on the recent JDK the build runs on (they need JDK 17 at most): Mill downloads a JDK 17
to compile and test the modules built with them, and `dev.jupyter*` run their kernels with it
(all of them, when one of the kernels of a JupyterLab server runs such a version).
Scala 2.12.8 compiles with a small patch of its own class path handling, that lets it expand
macros on JDK 15+ (see `mill-build/scalac-patches`).

### Print the latest supported Scala 2.13 version
```text
$ ./mill --ticker false dev.scala213
2.13.18
```

### Print the latest supported Scala 2.12 version
```text
$ ./mill --ticker false dev.scala212
2.12.21
```

### Compile all modules for a Scala version
```text
$ ./mill '__[2.13.3].compile'
```

### Compile all modules for a Scala version and watch source changes
```text
$ ./mill -w '__[2.13.3].compile'
```

### Compile all tests for a Scala version
```text
$ ./mill '__[2.13.3].test.compile'
$ ./mill '__.test[2.13.18].compile'
```

### Compile all tests for a Scala version and watch source changes
```text
$ ./mill -w '__[2.13.3].test.compile'
```

### Run all tests for a Scala version and watch source changes
```text
$ ./mill -w '__[2.13.3].test'
$ ./mill -w '__.test[2.13.18]'
```

### Only run the tests affected by the changes of a branch

Once your changes are committed, record the state of the build at the commit your branch
started from with
```text
$ .github/scripts/selective-prepare.sh "$(git merge-base master HEAD)"
```
then run the tests affected by the changes since then with
```text
$ ./mill selective.run '__[2.13.3].test'
$ ./mill selective.run '__.test[2.13.18].testForked'
```
Use `selective.resolve` rather than `selective.run` to only print the tasks that would be run.
This is what CI does on pull requests.

### Compile specific modules
```text
$ ./mill 'scala.scala-kernel[2.13.3].compile'
```

The cross modules over Scala versions also accept shorter versions, when these only match one of
their instances: the binary version (`2.12`, `2.13`, `3.3`, `3.9`, `3.10`), or even `3` when a
module has a single Scala 3 instance. These can be written with dots or underscores:
```text
$ ./mill 'scala.scala-kernel[2.13].compile'
$ ./mill scala.scala-kernel.2_13.compile
$ ./mill scala.scala-interpreter.3.test.3_10.testOnly almond.ScalaInterpreterTests
$ ./mill scala.examples.2_12.test
```

### Set up an IDE

Mill supports IDEs via [BSP](https://build-server-protocol.github.io), that both
[Metals](https://scalameta.org/metals) and [IntelliJ IDEA](https://www.jetbrains.com/idea)
rely on. Generate the BSP configuration files of the project with
```text
$ ./mill --bsp-install
```
then open the project in your IDE, and choose to import it via BSP if asked. See the
[Mill documentation](https://mill-build.org/mill/cli/installation-ide.html) for more details.

The Almond modules are cross-built for many Scala versions. Importing them all can take a
while: to speed that up, you can temporarily trim the lists of Scala versions in
`mill-build/src/almondbuild/ScalaVersions.scala`.

## Validate the example notebooks

Example notebooks live under `examples/`. These are run
on the CI using nbconvert, and the resulting outputs are
compared to the committed ones. Any difference results
in the examples job on the CI to fail.

To validate the examples locally, run
```text
$ ./mill -i 'scala.examples[_].test'
```

This runs them with a Scala 2.12 version, whose outputs the notebooks record, and with
Scala 2.13 and Scala 3 versions. Pass one of these to run them with it only:
```text
$ ./mill -i 'scala.examples[3.10.1].test'
```

Optionally, you can pass a glob to filter notebook names:
```text
$ ./mill -i 'scala.examples[@SCALA212_VERSION@].test' 'almond.examples.Examples.plotly*'
```

Set `ALMOND_UPDATE_EXAMPLES=1` to update the notebooks from what the tests get. See
[`examples/README.md`](https://github.com/almond-sh/almond/blob/main/examples/README.md) for
how notebooks that differ on Scala 2.13 or Scala 3 are handled.

## Run the proxy and mirror tests

The [proxies and mirrors](install-proxies.md) instructions are tested with Docker. The tests
install the kernel and run a notebook with it, from containers on a Docker network that can't reach
the outside: the only way to Maven Central is an authenticated HTTP proxy, configured through
`~/.m2/settings.xml`, or a mirror (an nginx reverse proxy of Maven Central), configured through
`~/.config/coursier/mirror.properties`. They exercise both the newer launcher and the former one,
and check that a wrongly configured proxy doesn't let the kernel through.

With Docker running, run them with
```text
$ ./mill -i -j 1 scala.proxy-tests.test
```

These build a couple of images on first run (a JDK with `cs` and Jupyter, and the proxy), and pull
the `nginx` and `alpine` ones. Each test starts from an empty coursier cache, and downloads
everything the kernel needs through the proxy or mirror, so expect a few minutes per test.
