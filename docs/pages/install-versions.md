---
title: Supported versions
---

## Almond and Scala compatibility

Available Scala versions for each version of Almond:

| Almond version | Scala 2.11 | Scala 2.12 | Scala 2.13 | Scala 3 |
|----------------|------------|------------|------------|---------|
| `0.1.0` – `0.1.8` | `2.11.12` | `2.12.6` | - | - |
| `0.1.9` – `0.1.12` | `2.11.12` | `2.12.6`, `2.12.7` | - | - |
| `0.1.13` – `0.6.0` | `2.11.12` | `2.12.6`, `2.12.7`, `2.12.8` | - | - |
| `0.7.0` | - | `2.12.6`, `2.12.7`, `2.12.8` | `2.13.0` | - |
| `0.8.0` | - | `2.12.6` – `2.12.9` | `2.13.0` | - |
| `0.8.1` | - | `2.12.6` – `2.12.10` | `2.13.0` | - |
| `0.8.2` – `0.8.3` | - | `2.12.6` – `2.12.10` | `2.13.0`, `2.13.1` | - |
| `0.9.0` – `0.9.1` | - | `2.12.8` – `2.12.10` | `2.13.0`, `2.13.1` | - |
| `0.10.0` | - | `2.12.8` – `2.12.11` | `2.13.0` – `2.13.2` | - |
| `0.10.1` – `0.10.2` | - | `2.12.8` – `2.12.11` | `2.13.0` – `2.13.3` | - |
| `0.10.3` – `0.10.9` | - | `2.12.8` – `2.12.12` | `2.13.0` – `2.13.3` | - |
| `0.11.0` – `0.11.1` | - | `2.12.8` – `2.12.12` | `2.13.0` – `2.13.4` | - |
| `0.11.2` | - | `2.12.8` – `2.12.13` | `2.13.0` – `2.13.4` | - |
| `0.13.0` | - | `2.12.9` – `2.12.15` | `2.13.1` – `2.13.7` | `3.0.0` – `3.0.2` |
| `0.13.1` | - | `2.12.9` – `2.12.16` | `2.13.1` – `2.13.8` | `3.1.0` – `3.1.3` |
| `0.13.2` – `0.13.4` | - | `2.12.9` – `2.12.17` | `2.13.1` – `2.13.10` | `3.1.0` – `3.1.3` |
| `0.13.5` – `0.13.14` | - | `2.12.9` – `2.12.17` | `2.13.1` – `2.13.10` | `3.1.0` – `3.1.3`, `3.2.0` – `3.2.2` |
| `0.14.1` | - | `2.12.18` – `2.12.20` | `2.13.12` – `2.13.16` | `3.3.4`, `3.3.5`, `3.4.3`, `3.6.3` |
| `0.14.2` – `0.14.4` | - | `2.12.18` – `2.12.20` | `2.13.14` – `2.13.17` | `3.3.4` – `3.3.7`, `3.4.2`, `3.4.3`, `3.5.0` – `3.5.2`, `3.6.2` – `3.6.4`, `3.7.3` |
| `0.14.5` | - | `2.12.18` – `2.12.21` | `2.13.14` – `2.13.18` | `3.3.4` – `3.3.7`, `3.4.2`, `3.4.3`, `3.5.0` – `3.5.2`, `3.6.2` – `3.6.4`, `3.7.3`, `3.8.0`, `3.8.1` |
| `0.15.0` | - | `2.12.8` – `2.12.21` | `2.13.3` – `2.13.18` | `3.3.8`, `3.9.0` |

There are no `0.12.x` versions, and `0.14.0` was never published to Maven Central. Release
candidates (`0.14.0-RC*`) and intermediate versions (`0.14.1-*`) are omitted.

Starting from `0.15.0`, Almond publishes its modules once per binary Scala version (`_2.12`,
`_2.13`, `_3`) and supports:
- all Scala 2.12 versions from `2.12.8` up to the latest at release time (`@SCALA212_VERSION@`),
- all Scala 2.13 versions from `2.13.3` up to the latest at release time (`@SCALA213_VERSION@`),
- Scala 3 LTS releases (`3.3.x`, `3.9.x`) and the latest Scala 3 release.

See the [GitHub releases page](https://github.com/almond-sh/almond/releases) for release notes.

## Java version requirements

Almond's own modules target Java 8, but individual Scala compilers and Ammonite components impose
minimum (and, for older Scala 2 releases, maximum) JDK versions:

| Scala version | Supported Java versions |
|---------------|-------------------------|
| `2.12.8` – `2.12.17` | Java 8 – 17 |
| `2.12.18` – `@SCALA212_VERSION@` | Java 8+ |
| `2.13.3` – `2.13.10` | Java 8 – 17 |
| `2.13.11` | Java 8+ |
| `2.13.12` – `@SCALA213_VERSION@` | Java 11+ |
| `3.3.x` | Java 11+ |
| `3.9.x`, `3.10.x` | Java 17+ |

Java 17 or Java 21 is a good default for modern Scala 3 and recent Scala 2.12/2.13 kernels (the
experimental [JupyterLab debugger](usage-debugger.md) is enabled by default on Java 17 to 23).

## Checking your installed Almond version

From a running notebook in JupyterLab or Jupyter Notebook, select **Help → About the Scala Kernel**
in the menu bar, or evaluate in a cell:
```scala
almond.api.Properties.version
```
