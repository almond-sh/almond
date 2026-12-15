---
title: Installation
---

## Prerequisites

Almond is a kernel for [Jupyter](https://jupyter.org), so you need a Jupyter front-end such as
[JupyterLab](https://jupyterlab.readthedocs.io),
[Jupyter Notebook](https://jupyter-notebook.readthedocs.io), or
[VS Code's Jupyter extension](https://code.visualstudio.com/docs/datascience/jupyter-notebooks).
For example, to install JupyterLab with [uv](https://docs.astral.sh/uv/getting-started/installation/)
(see [JupyterLab with uv](#jupyterlab-with-uv) below for details):
```bash
uv tool install jupyterlab --with-executables-from jupyter-core,jupyter-client
```
or with pip:
```bash
pip install jupyterlab
```
(See the
[JupyterLab installation guide](https://jupyterlab.readthedocs.io/en/stable/getting_started/installation.html)
for other installation methods such as `conda` or `pipx`.)

### JupyterLab with uv

`uv tool install` installs JupyterLab in its own Python environment, and adds its commands to
`~/.local/bin` (`%USERPROFILE%\.local\bin` on Windows):
```bash
uv tool install jupyterlab --with-executables-from jupyter-core,jupyter-client
```
Run `uv tool update-shell`, then open a new terminal, if uv warns that this directory isn't on your
`PATH`. `--with-executables-from` also adds the `jupyter` command, from `jupyter-core`, and
`jupyter kernelspec`, from `jupyter-client`; without it, uv only adds the commands of the
`jupyterlab` package itself, like `jupyter-lab`. The Almond installation below runs `jupyter` to
find where to install the kernel.

Then [install the Almond kernel](#install-the-almond-kernel) with `cs`, and start JupyterLab:
```bash
cs launch --use-bootstrap almond -- --install
jupyter lab
```
Upgrade JupyterLab with `uv tool upgrade jupyterlab`, and remove it with
`uv tool uninstall jupyterlab`. Almond kernels are installed in your user kernel directory (see
[Where the kernel gets installed](install-advanced.md#where-the-kernel-gets-installed)), outside of
the JupyterLab environment, so upgrading or re-installing JupyterLab keeps them.

You can also run JupyterLab with uv without installing it:
```bash
uvx --from jupyterlab jupyter-lab
```
or, to add Python packages to the environment of Jupyter (for
[ScalaPy and `%%python` cells](usage-python.md#python-environment), for example):
```bash
uv run --with jupyterlab --with numpy jupyter lab
```
Jupyter looks for kernels in your user kernel directory whichever environment it runs from, so
these find Almond kernels installed with `cs` too. If no `jupyter` command is on your `PATH` when
installing Almond, Almond warns that it can't run it and installs the kernel in the default user
kernel directory, which works for these too. To avoid the warning, run the Almond installation
from such an environment:
```bash
uv run --with jupyterlab cs launch --use-bootstrap almond -- --install
```

## Install the Almond kernel

Almond can be fetched and installed with the
[coursier](https://get-coursier.io/docs/cli-installation) command-line tool, `cs`:
```bash
curl -fL "https://github.com/coursier/coursier/releases/latest/download/cs-x86_64-pc-linux.gz" | gzip -d > cs
chmod +x cs
./cs launch --use-bootstrap almond -- --install
```

On other platforms, replace `cs-x86_64-pc-linux.gz` with:
- `cs-aarch64-pc-linux.gz` on Linux ARM64,
- `cs-aarch64-apple-darwin.gz` on Apple Silicon Macs,
- `cs-x86_64-apple-darwin.gz` on Intel Macs.

<details>
<summary>Equivalent Windows commands</summary>

These work from both Command Prompt and PowerShell (Windows 10 or later):

```batch
curl.exe -fLo cs-x86_64-pc-win32.zip https://github.com/coursier/coursier/releases/latest/download/cs-x86_64-pc-win32.zip
tar -xf cs-x86_64-pc-win32.zip
move cs-x86_64-pc-win32.exe cs.exe
.\cs launch --use-bootstrap almond -- --install
```

</details>

If `cs` is already on your `PATH`, just run:
```bash
cs launch --use-bootstrap almond -- --install
```
The rest of this documentation assumes `cs` is on your `PATH`. To install it there, run
`./cs install --setup && ./cs install cs` (or `.\cs install --setup` then `.\cs install cs` on
Windows), then open a new terminal.

Note the `--` before `--install`, separating the arguments handled by coursier from those passed
to Almond.

:::note
To install Almond versions older than `0.15.0`, use coursier newer than `2.1.26` (`cs version`
prints it): coursier `2.1.26` and earlier do not set up the class loaders of those versions
correctly.
:::

### Choosing the Almond, Scala, and Java versions

You can specify explicit Almond and Scala versions:
```bash
cs launch --use-bootstrap @EXTRA_COURSIER_ARGS@almond:@VERSION@ --scala @SCALA213_VERSION@ -- --install
```
Short Scala versions like `3`, `2.13`, or `2.12` are accepted too. See
[Supported versions](install-versions.md) for compatible Almond, Scala, and Java combinations, and
[Multiple kernels](install-multiple.md) to install several Scala versions side-by-side or to pick
the Scala version per notebook with the dynamic launcher (`sh.almond::launcher`).

You do not need to install a JVM yourself: `cs` uses your system JVM if it finds one and downloads
one otherwise. The installed kernel runs on the JVM it was installed with (whether or not it is on
your `PATH`) and receives it as `JAVA_HOME`. To install Almond with a specific JVM, pass `--jvm`
to `cs`:
```bash
cs launch --use-bootstrap --jvm 21 almond -- --install
```
JVMs downloaded by `cs` are stored in the coursier archive cache (`~/.cache/coursier/arc` on Linux,
`~/Library/Caches/Coursier/arc` on macOS, `%LOCALAPPDATA%\Coursier\Cache\arc` on Windows,
overridable via `COURSIER_ARCHIVE_CACHE`). Do not delete a JVM from the archive cache while an
installed kernel points to it, or re-install the kernel afterwards.

### Verify the installation

Check that Jupyter finds the kernel:
```text
$ jupyter kernelspec list
Available kernels:
  python3    /usr/local/share/jupyter/kernels/python3
  scala      /home/user/.local/share/jupyter/kernels/scala
```
You can now start `jupyter lab` (or `jupyter notebook`) and create a Scala notebook.

### Other installation methods

- **Multiple Scala versions or per-notebook Scala/JVM selection**: see [Multiple kernels](install-multiple.md).
- **Pre-built launchers from GitHub Releases or standalone offline launchers**: see [Other installation methods](install-other.md).
- **Behind a corporate proxy or Maven mirror**: see [Proxies and mirrors](install-proxies.md).

## Getting help

Pass `--help` instead of `--install` to list all kernel options:
```bash
cs launch --use-bootstrap almond -- --help
```
See [Options](install-options.md) for the full reference.

## Update the Almond kernel

To update an existing kernel, re-run the installation command with `--force` to overwrite the
previous kernel with the same id:
```bash
cs launch --use-bootstrap almond -- --install --force
```

## Uninstall the Almond kernel

Remove a kernel by its id with `jupyter kernelspec remove`:
```bash
jupyter kernelspec remove scala
```

## What happens during installation

### Downloads

`cs launch --use-bootstrap almond` resolves the Almond kernel and its dependencies from Maven
Central (or from the repositories in
[`COURSIER_REPOSITORIES`](install-advanced.md#using-custom-maven-repositories)), and downloads
their JARs along with their source JARs to the
[coursier cache](https://get-coursier.io/docs/cache.html#location) of the user running the
command:

| OS | Default coursier cache |
|----|------------------------|
| Linux | `~/.cache/coursier/v1` |
| macOS | `~/Library/Caches/Coursier/v1` |
| Windows | `%LOCALAPPDATA%\Coursier\Cache\v1` |

Set `COURSIER_CACHE` to use another directory. The cache is shared with other coursier-based tools
such as Mill, sbt, and Scala CLI. If Maven Central can only be reached through a proxy or mirror,
see [Proxies and mirrors](install-proxies.md).

### Launchers and `kernel.json`

`cs` writes a small temporary launcher (`coursier-launch-….jar`) listing the URLs of the Almond
JARs, runs it with `java -jar` passing the arguments after `--`, and deletes the temporary copy
once installation finishes.

With `--install`, Almond creates the kernel directory (such as
`~/.local/share/jupyter/kernels/scala` on Linux — see
[Where the kernel gets installed](install-advanced.md#where-the-kernel-gets-installed)) and writes
three files:
- `launcher.jar`: a copy of the launcher it was started from (skipped when `--arg` or `--command`
  is passed; see [`--copy-launcher`](install-options.md#--copy-launcher)),
- `kernel.json`: the kernel spec telling Jupyter how to start the kernel,
- `logo-64x64.png`: the logo shown by front-ends.

A typical `kernel.json` looks like:
```json
{
  "argv": [
    "/path/to/jdk/bin/java",
    "-cp",
    "/home/user/.local/share/jupyter/kernels/scala/launcher.jar",
    "coursier.bootstrap.launcher.Launcher",
    "--connection-file",
    "{connection_file}"
  ],
  "display_name": "Scala",
  "language": "scala",
  "kernel_protocol_version": "5.5",
  "env": {
    "JAVA_HOME": "/path/to/jdk"
  },
  "metadata": {
    "debugger": true,
    "supported_encryption": ["curve"]
  }
}
```
Options passed alongside `--install` are written into `argv` (except install-only options such as
`--id`, `--display-name`, `--jupyter-path`, `--env`, and `--java-opt`). Java options passed with
`--java-opt` (and JDWP options when the [debugger](usage-debugger.md) is enabled) are inserted
right after the `java` path. Environment variables passed via `--env` are written into `env`. When
installing in the user kernel directory, `kernel.json` is made readable only by its owner, since
`env` may contain secrets.

To customize the launch command completely, pass [`--arg`](install-options.md#--arg) or
[`--command`](install-options.md#--command).

### When the kernel starts

When a notebook is opened, Jupyter writes a connection file in its runtime directory
(`jupyter --runtime-dir`) and executes the command in `kernel.json` with `{connection_file}`
replaced by its path:
- The launcher verifies that the Almond JARs it lists are in the coursier cache and downloads any
  missing ones. Nothing is downloaded for the user who installed Almond, while another user on the
  same machine gets them downloaded to their own cache on first startup (use a
  [standalone launcher](install-other.md#all-included-launcher) to avoid that).
- The launcher loads the JARs in two class loaders so Almond's internal dependencies stay hidden
  from notebooks (see
  [Isolation of Almond internal dependencies](install-advanced.md#isolation-of-almond-internal-dependencies)).
- The kernel binds the ports from the connection file, answers Jupyter, and initializes the Scala
  compiler and any [predef](install-options.md#--predef) code in parallel.
- Compiled cell classes are written to a temporary `almond-output…` directory, dependencies added
  with `//> using dep` go to the coursier cache, and Ammonite's compilation cache lives under
  `~/.cache/almond/ammonite` (Linux), `~/Library/Caches/Almond/ammonite` (macOS), or
  `%LOCALAPPDATA%\Almond\cache\ammonite` (Windows) (disable with
  [`--disable-cache`](install-options.md#--disable-cache)).

Kernel logs go to stderr (the terminal where Jupyter runs); see [`--log`](install-options.md#--log)
and [`--log-to`](install-options.md#--log-to).

### With the newer launcher

The [newer launcher](install-advanced.md#creating-an-almond-launcher-and-installing-it---newer-launcher)
(`sh.almond::launcher`) installs the same way, but Jupyter starts a small launcher process instead
of a fixed-Scala kernel. It answers Jupyter while reading
[launcher directives](usage-directives.md#launcher-directives) (`//> using scala`, `//> using jvm`,
`//> using javaOpt`, …) in the leading cells. When the first cell with actual code runs, it:
- resolves and downloads the Almond kernel for the requested Scala version (showing download
  progress in the cell output if needed),
- downloads the requested JVM via coursier if `//> using jvm` was specified,
- spawns the actual Almond kernel for that Scala version and JVM, handing over the Jupyter sockets
  and any pending messages or kernel directives.

From Jupyter's point of view, both processes are the same kernel.
