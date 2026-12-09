---
title: Other installation methods
---

Besides `cs launch --use-bootstrap almond`, Almond can be installed from pre-built launchers,
standalone offline launchers, or custom `cs bootstrap` launchers.

## Pre-built launchers from GitHub Releases

Each [Almond release on GitHub](https://github.com/almond-sh/almond/releases) ships pre-built
coursier bootstrap launchers for each supported Scala series (`almond-scala-3.10`,
`almond-scala-3.9`, `almond-scala-3.3`, `almond-scala-2.13`, `almond-scala-2.12`, along with `.bat`
counterparts for Windows).

You do not need `cs` installed to use them — only a `java` command matching the Scala version (see
[Supported versions](install-versions.md)):
```bash
curl -fLo almond https://github.com/almond-sh/almond/releases/download/v@LATEST_RELEASE@/almond-scala-2.13
chmod +x almond
./almond --install
rm -f almond # safe to remove after --install, as it copies itself to the kernel directory
```

On Windows, download the `.bat` asset instead (for example `almond-scala-2.13.bat`) and run
`almond-scala-2.13.bat --install`.

These launchers still fetch the kernel JARs to the local coursier cache on first launch, and accept
all standard [kernel options](install-options.md) such as `--id`, `--display-name`, `--force`, or
`--java-opt`.

### Nightly launchers

To try unreleased changes from the `main` branch without building from sources, pre-built snapshot
launchers are published under the
[`nightly` release on GitHub](https://github.com/almond-sh/almond/releases/tag/nightly):
```bash
curl -fLo almond https://github.com/almond-sh/almond/releases/download/nightly/almond-scala-2.13
chmod +x almond
./almond --install --id scala-nightly --display-name "Scala (nightly)"
rm -f almond
```

## Generating a launcher with `cs bootstrap`

Instead of `cs launch --use-bootstrap`, you can generate a launcher file explicitly with
`cs bootstrap` and run it yourself:
```bash
cs bootstrap @EXTRA_COURSIER_ARGS@almond:@VERSION@ --scala @SCALA_VERSION@ -o almond
./almond --install
rm -f almond
```
The same works for the [newer launcher](install-advanced.md#creating-an-almond-launcher-and-installing-it---newer-launcher):
```bash
cs bootstrap @EXTRA_COURSIER_ARGS@sh.almond::launcher:@VERSION@ -o almond
./almond --scala @SCALA_VERSION@ --install
rm -f almond
```

## All-included launcher

By default, a kernel installed with `cs launch --use-bootstrap` or a standard bootstrap launcher
downloads its JARs into the [coursier cache](https://get-coursier.io/docs/cache.html#location) of
whoever starts the kernel. On multi-user machines or air-gapped environments, you may prefer a
self-contained launcher that embeds all of its JARs so nothing needs to be downloaded at startup.

Pass `--standalone` to `cs bootstrap` to build an all-included launcher:
```bash
cs bootstrap --standalone @EXTRA_COURSIER_ARGS@\
    almond:@VERSION@ --scala @SCALA_VERSION@ \
    -o almond
./almond --install
rm -f almond # the launcher copied itself into the kernel directory
```

A standalone launcher also embeds the source JARs of the kernel dependencies, which
[inspections](usage-completion.md#inspections) use to display documentation. Kernels extract these
source JARs into a temporary `almond-sources…` directory (Scala 2 kernels extract them on the first
inspection; Scala 3 kernels extract only the JARs being inspected) and delete that directory on
clean exit.

:::note
Up to Almond `0.15.0`, kernels run from `--standalone` launchers were noticeably slower when
creating the Scala compiler, did not work with Scala 3, and did not show documentation from
embedded source JARs. Starting from Almond `0.16.0`, embedded JARs are read about as fast as files
on disk, and Scala 3 and source-JAR inspections work normally (see
[#1244](https://github.com/almond-sh/almond/issues/1244)).
:::
