---
title: Try with Docker
---

Docker images of Almond are automatically published on
[Docker Hub](https://hub.docker.com/r/almondsh/almond) upon each release (multi-platform, for
`linux/amd64` and `linux/arm64`).

Run the latest release:
```bash
docker run -it --rm -p 8888:8888 almondsh/almond:latest
```

Run a specific Almond release:
```bash
docker run -it --rm -p 8888:8888 almondsh/almond:@LATEST_RELEASE@
```

Run a specific Almond release with a single Scala version:
```bash
docker run -it --rm -p 8888:8888 almondsh/almond:@LATEST_RELEASE@-scala-@SCALA_VERSION@
```

The `latest` and `@LATEST_RELEASE@` images include kernels for Scala 3, Scala 2.13, and Scala 2.12,
while the `@LATEST_RELEASE@-scala-…` images include only the Scala version in their tag.
See [Supported versions](install-versions.md) for compatible Almond and Scala versions.

## Example notebooks

Run the [example notebooks](https://github.com/almond-sh/examples), along with what they need
(Python libraries, Graphviz, Spark settings, …), on top of the latest release image:
```bash
docker run -it --rm -p 8888:8888 almondsh/examples
```

The [`almondsh/examples`](https://hub.docker.com/r/almondsh/examples) images are published from the
`main` branch of the examples repository after their notebooks ran fine. `almondsh/examples:next`
runs them with the latest snapshot of Almond instead. To try the examples without installing
anything, run them [on Binder](try-online.md).

## Mounting local notebooks

Snapshot images, with kernels for Scala 3, Scala 2.13 and Scala 2.12 built from the latest
commit of the `main` branch of Almond, are published on
[dockerhub](https://hub.docker.com/r/almondsh/almond-snapshot) after each push to it:
```
$ docker run -it --rm -p 8888:8888 almondsh/almond-snapshot
```

The images are based on the `base-notebook` image of the
[Jupyter Docker Stacks](https://jupyter-docker-stacks.readthedocs.io) and run JupyterLab as the
`jovyan` user from `/home/jovyan`. To work on notebooks from your machine, mount their directory
under `/home/jovyan`:
```bash
docker run -it --rm -p 8888:8888 -v "$PWD:/home/jovyan/work" almondsh/almond:latest
```

JupyterLab in these images is preconfigured to show
[completions while typing](usage-completion.md#completions-while-typing), follow the system
theme, and indent with 2 spaces.

## Full images

The images above only have JupyterLab and the almond kernels. Each version also gets a "full"
image, with tags ending with `-full`, that adds a few JupyterLab extensions:
- the [variable inspector](https://github.com/jupyterlab-contrib/jupyterlab-variableInspector)
  (open it with "Open Variable Inspector", from the context menu of a notebook), with the kernels
  started with `--variable-inspector`
- [almond-scalafmt](https://github.com/almond-sh/almond-scalafmt), to format cells with scalafmt
- the extension of [plotly](https://pypi.org/project/plotly/), rendering the charts of
  [plotly-scala](https://github.com/alexarchambault/plotly-scala)
- [Jupyter AI](https://jupyter-ai.readthedocs.io/), with its Claude and Codex personas

These are the same extensions as the ones of the JupyterLab started by the
[commands running almond from its sources](dev-from-sources.md).
Run the latest full image with
```
$ docker run -it --rm -p 8888:8888 almondsh/almond:latest-full
```
or a specific version with
```
$ docker run -it --rm -p 8888:8888 almondsh/almond:@LATEST_RELEASE@-full
```
For Jupyter AI to chat with Claude or Codex, pass their API keys to the container, like
```
$ docker run -it --rm -p 8888:8888 -e ANTHROPIC_API_KEY -e OPENAI_API_KEY almondsh/almond:latest-full
```

## Memory

The kernels in the Docker images do not set a fixed maximum heap size, so the JVM defaults to a
quarter of the memory available to the container. To change it, pass JVM options via the
`JDK_JAVA_OPTIONS` environment variable:
```bash
docker run -it --rm -p 8888:8888 -e JDK_JAVA_OPTIONS=-Xmx8g almondsh/almond:latest
```

:::note
`JAVA_OPTS` is not read by the kernels in the Docker images: Jupyter invokes `java` directly,
which only picks up `JDK_JAVA_OPTIONS` and `JAVA_TOOL_OPTIONS`. Only the
[dynamic launcher](install-advanced.md#memory) reads `JAVA_OPTS`.
:::

When limiting the container's memory, give the JVM a share of that limit rather than a fixed size:
```bash
docker run -it --rm -p 8888:8888 -m 16g -e JDK_JAVA_OPTIONS=-XX:MaxRAMPercentage=75 almondsh/almond:latest
```
