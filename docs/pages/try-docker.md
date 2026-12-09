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
