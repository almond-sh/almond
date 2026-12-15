<div align="center">
<img src="docs/website/static/logos/impure-logos-almond-0.svg" alt="Almond logo" width="40%">
</div>

# Almond

*Almond* is a [Scala](https://scala-lang.org) kernel for [Jupyter](https://jupyter.org), supporting Scala 3, Scala 2.13, and Scala 2.12.

[![Build Status](https://github.com/almond-sh/almond/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/almond-sh/almond/actions/workflows/ci.yml?query=branch%3Amain)
[![Maven Central](https://img.shields.io/maven-central/v/sh.almond/kernel_3)](https://central.sonatype.com/artifact/sh.almond/kernel_3)
[![Binder](https://mybinder.org/badge_logo.svg)](https://mybinder.org/v2/gh/almond-sh/examples/main?urlpath=lab%2Ftree%2Findex.ipynb)

## Features

- Powered by [Ammonite](https://ammonite.io), with customizable pretty-printing, magic imports, and dependency management
- Notebook configuration via `//> using` directives (Scala version, dependencies, compiler options, …)
- Code completion, inspections, cell formatting with [almond-scalafmt](https://github.com/almond-sh/almond-scalafmt), variable inspector, and experimental debugger support in JupyterLab
- Interactive Jupyter widgets via [almond-widgets](https://github.com/almond-sh/almond-widgets) and extensible [plotting](https://almond.sh/docs/usage-plotting) support
- Python cells (`%%python`) alongside Scala via [ScalaPy](https://scalapy.dev) and [almond-scalapy](https://github.com/almond-sh/almond-scalapy)
- [Apache Spark](https://spark.apache.org) integration via [almond-spark](https://github.com/almond-sh/almond-spark), with progress bars and job cancellation
- [APIs](https://almond.sh/docs/api) for libraries to interact with Jupyter front-ends, and libraries to [write custom Jupyter kernels in Scala](https://almond.sh/docs/dev-custom-kernel)

## Try it

### Online

Try the [example notebooks](https://github.com/almond-sh/examples) directly in your browser on [Binder](https://mybinder.org/v2/gh/almond-sh/examples/main?urlpath=lab%2Ftree%2Findex.ipynb) (see the [mybinder documentation](https://almond.sh/docs/try-mybinder)).

### With Docker

Run a JupyterLab instance with Almond kernels for Scala 3, Scala 2.13, and Scala 2.12 using the [Docker images](https://hub.docker.com/r/almondsh/almond):

```bash
docker run -it --rm -p 8888:8888 almondsh/almond:latest
```

To get the [example notebooks](https://github.com/almond-sh/examples) too, build their image straight from GitHub, and run it:

```bash
docker build -t almond-examples https://github.com/almond-sh/examples.git
docker run -it --rm -p 8888:8888 almond-examples
```

See the [Docker documentation](https://almond.sh/docs/try-docker) for specific versions, mounting local notebooks, and memory settings.

## Installation

Make sure Jupyter is installed (for example `pip install jupyterlab`), then install the Almond kernel with [coursier](https://get-coursier.io) (`cs`):

```bash
cs launch --use-bootstrap almond -- --install
```

To install a specific Scala version (e.g. Scala 3 or 2.13):

```bash
cs launch --use-bootstrap almond --scala 3 -- --install
```

See the [installation instructions](https://almond.sh/docs/quick-start-install) for installing `cs`, platform-specific steps, kernel options, and [supported Scala versions](https://almond.sh/docs/install-versions).

## Documentation

See the [Almond website](https://almond.sh) for the full documentation:

- [Overview](https://almond.sh/docs/intro)
- [Installation](https://almond.sh/docs/quick-start-install) and [supported versions](https://almond.sh/docs/install-versions)
- [User API](https://almond.sh/docs/api)
- [Plotting](https://almond.sh/docs/usage-plotting) and [Spark](https://almond.sh/docs/usage-spark)
- [Custom kernels](https://almond.sh/docs/dev-custom-kernel)

Documentation sources for the `main` branch live under [`docs/pages`](docs/pages).

## Development

Almond is built with [Mill](https://mill-build.org) using the included `./mill` launcher. To build Almond from sources and start JupyterLab with the development kernels:

```bash
./mill -i dev.jupyter
```

See [`docs/pages/dev-from-sources.md`](docs/pages/dev-from-sources.md) (and [the website](https://almond.sh/docs/dev-from-sources)) for full developer documentation, testing, and IDE setup.

Bug reports, feature requests, and pull requests are welcome on [GitHub](https://github.com/almond-sh/almond/issues).

## License

Almond is licensed under the [3-Clause BSD license](LICENSE).
