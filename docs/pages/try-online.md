---
title: Try online
---

You can try Almond right in your browser, without installing anything locally.

## Binder

Almond maintains a [repository of example notebooks](https://github.com/almond-sh/examples)
covering Scala basics, plotting libraries, Apache Spark, ScalaPy, and code reuse. Launch it
directly on [mybinder.org](https://mybinder.org):

- [Open Almond examples in JupyterLab on Binder](https://mybinder.org/v2/gh/almond-sh/examples/main?urlpath=lab%2Ftree%2Findex.ipynb)

The examples can also be run with the latest snapshot of Almond, built from its `main` branch,
[on Binder too](https://mybinder.org/v2/gh/almond-sh/examples/snapshot?urlpath=lab%2Ftree%2Findex.ipynb).
That runs the `snapshot` branch of the examples repository, which follows its `main` branch
but uses the [`almondsh/almond-snapshot`](try-docker.md) Docker image, and is updated a few
times a day, when either of those changes.

## Deepnote

[Deepnote](https://deepnote.com) offers hosted notebooks with real-time collaboration.
Almond publishes a dedicated Deepnote custom environment image on
[Docker Hub](https://hub.docker.com/r/almondsh/almond) on each release, alongside the
[standard Docker images](try-docker.md):
```text
almondsh/almond:@LATEST_RELEASE@-deepnote
```
(or `almondsh/almond:latest-deepnote` for the latest release). Set it as a custom image in the
environment settings of a Deepnote project (see the
[Deepnote custom environment documentation](https://deepnote.com/docs/custom-environment)).

This image is based on Deepnote's Python image and includes kernels for the same Scala versions as
the `almondsh/almond:@LATEST_RELEASE@` image, with Scala 2.13 (`scala213`) set as the default
kernel for new notebooks.

You can also try Almond right away by cloning
[this Deepnote project with Almond and the example notebooks](https://deepnote.com/project/9970220b-94df-4e6e-9695-85dda6b14c59#%2Fexamples%2Fnotebooks%2Findex.ipynb):

[![Launch in Deepnote](https://deepnote.com/buttons/launch-in-deepnote.svg)](https://deepnote.com/project/9970220b-94df-4e6e-9695-85dda6b14c59#%2Fexamples%2Fnotebooks%2Findex.ipynb)
