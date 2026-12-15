# Dockerfile with support for creating images with kernels for multiple Scala versions.
# Expects ALMOND_VERSION and SCALA_VERSIONS to be set as build arg, like this:
# docker build -f docker/Dockerfile --build-arg ALMOND_VERSION=0.13.11 --build-arg SCALA_VERSIONS="2.12.19 2.13.11" --target base .
# (from the root of the repository, which is the build context)
#
# It has two targets:
# - base: JupyterLab and the almond kernels
# - full: the base image, plus the JupyterLab extensions and the Jupyter AI setup of the
#   dev.jupyter* Mill commands (see the end of this file). This is the default target.

# Set LOCAL_IVY=yes to have the contents of ivy-local copied into the image.
# Can be used to create an image with a locally built almond that isn't on maven central yet.
ARG LOCAL_IVY=no

# Pinned by digest, so that rebuilding an almond version gives the same base image, and that a tag
# moved on quay.io can't change what ends up in the images (Dependabot updates it)
FROM quay.io/jupyter/base-notebook:lab-4.6.7@sha256:c7aa1ec2d1bef2f04bbd421a2e0430aeda5ba53763a4a63e9cd225ea94e37a9f AS coursier_base

USER root

RUN apt-get -y update && \
    apt-get install --no-install-recommends -y \
      curl \
      openjdk-17-jre-headless \
      ca-certificates-java && \
    apt-get clean && \
    rm -rf /var/lib/apt/lists/*

# Native coursier launcher as "cs", JVM one as "coursier"
# On ARM64, we use the "container" native launcher, built with GraalVM container support disabled,
# as GraalVM native images can crash when reading cgroup files in containers
# (https://github.com/coursier/coursier/pull/2742)
# The SHA-256 checksums are those of the COURSIER_VERSION launchers, and need to be updated along with it
# (they're listed on the GitHub release page, or can be computed with sha256sum).
ARG COURSIER_VERSION=2.1.26
ARG CS_X86_64_SHA256=348e37bc2a8c706640e6b032c4551a0e055a7f1537485b4a91540e9d3598ec6d
ARG CS_AARCH64_SHA256=5408497d21a728d02333d455f79cc8e445f863adef4fcc75b8ece955fc3ac1e8
ARG COURSIER_SHA256=eb0c35379e76f44404f777ab0a2335ca5326f6b7721b8cdfa873e87bd9f4ac0c
RUN set -eu; \
    case "$(uname -m)" in \
      x86_64) CS_LAUNCHER=cs-x86_64-pc-linux.gz; CS_SHA256="$CS_X86_64_SHA256" ;; \
      aarch64) CS_LAUNCHER=cs-aarch64-pc-linux-container.gz; CS_SHA256="$CS_AARCH64_SHA256" ;; \
      *) echo "Unsupported CPU architecture: $(uname -m)" >&2; exit 1 ;; \
    esac; \
    curl -fLo /tmp/cs.gz https://github.com/coursier/coursier/releases/download/v${COURSIER_VERSION}/${CS_LAUNCHER}; \
    curl -fLo /usr/local/bin/coursier https://github.com/coursier/coursier/releases/download/v${COURSIER_VERSION}/coursier; \
    printf '%s  %s\n' "$CS_SHA256" /tmp/cs.gz "$COURSIER_SHA256" /usr/local/bin/coursier | sha256sum --strict -c -; \
    gzip -d < /tmp/cs.gz > /usr/local/bin/cs; \
    rm -f /tmp/cs.gz; \
    chmod +x /usr/local/bin/cs /usr/local/bin/coursier

USER $NB_UID

FROM coursier_base AS local_ivy_yes
USER $NB_UID
ONBUILD RUN mkdir -p .ivy2/local/
ONBUILD COPY --chown=1000:100 ivy-local/ .ivy2/local/

FROM coursier_base AS local_ivy_no

FROM local_ivy_${LOCAL_IVY} AS base
ARG ALMOND_VERSION
# Set to a single Scala version string or list of Scala versions separated by a space.
# i.e SCALA_VERSIONS="2.12.19 2.13.11"
ARG SCALA_VERSIONS
USER $NB_UID
COPY scripts/install-kernels.sh .
RUN ./install-kernels.sh && \
    rm install-kernels.sh && \
    rm -rf .ivy2

# Default JupyterLab settings (completions shown while typing, 2-space indentation, …),
# the same ones as the dev.jupyter* Mill commands use. Settings changed by users still take precedence.
COPY --chown=1000:100 examples/jupyterlab-overrides.json jupyterlab-overrides.json
RUN mkdir -p "${CONDA_DIR}/share/jupyter/lab/settings/overrides.d" && \
    mv jupyterlab-overrides.json "${CONDA_DIR}/share/jupyter/lab/settings/overrides.d/almond.json"

# uv, to install the Python packages of the full image from examples/uv.lock (same version as
# Versions.uv in mill-build)
FROM ghcr.io/astral-sh/uv:0.13.15@sha256:9e1afff0fa28872489c48436636abdb8b81f1a7cb4ad2052e73cb28b834f0027 AS uv

# The full image: the base one, plus what the dev.jupyter* Mill commands set up in JupyterLab,
# from examples/: the JupyterLab extensions (variable inspector, almond-scalafmt, plotly, …) and
# Jupyter AI, with its Claude and Codex personas
FROM base AS full

USER root
# Node.js, for the ACP agents below, that need Node.js 22 or later. The SHA-256 checksums are those
# of the NODE_VERSION archives, listed in https://nodejs.org/dist/v<NODE_VERSION>/SHASUMS256.txt,
# and need to be updated along with it.
ARG NODE_VERSION=24.22.2
ARG NODE_X64_SHA256=361718c444e49af2ca5a110c83ba6a8901143f23ab285ebbef0341f391f482a9
ARG NODE_ARM64_SHA256=95c264150aceb7f3437a29fd6984924f5f8d1511ea3cbd6c508b83f6c555dae2
RUN set -eu; \
    case "$(uname -m)" in \
      x86_64) NODE_ARCH=x64; NODE_SHA256="$NODE_X64_SHA256" ;; \
      aarch64) NODE_ARCH=arm64; NODE_SHA256="$NODE_ARM64_SHA256" ;; \
      *) echo "Unsupported CPU architecture: $(uname -m)" >&2; exit 1 ;; \
    esac; \
    curl -fLo /tmp/node.tar.gz "https://nodejs.org/dist/v${NODE_VERSION}/node-v${NODE_VERSION}-linux-${NODE_ARCH}.tar.gz"; \
    echo "$NODE_SHA256  /tmp/node.tar.gz" | sha256sum --strict -c -; \
    mkdir -p /opt/node; \
    tar -xzf /tmp/node.tar.gz -C /opt/node --strip-components=1 --no-same-owner; \
    rm -f /tmp/node.tar.gz; \
    mkdir -p /opt/acp-agents; \
    chown "${NB_UID}:${NB_GID}" /opt/acp-agents
USER $NB_UID
ENV PATH="/opt/acp-agents/node_modules/.bin:/opt/node/bin:${PATH}"

# The ACP agents Jupyter AI uses for its Claude and Codex personas. They use the ANTHROPIC_API_KEY
# and OPENAI_API_KEY environment variables (or the credentials of 'codex login', for Codex).
COPY --chown=1000:100 examples/acp-agents/package.json examples/acp-agents/package-lock.json /opt/acp-agents/
RUN cd /opt/acp-agents && \
    npm ci --no-audit --no-fund --loglevel=error --cache /tmp/npm-cache && \
    rm -rf /tmp/npm-cache

# JupyterLab, its extensions and Jupyter AI, at the versions of examples/uv.lock (the main
# dependencies and the lab and ai groups of examples/pyproject.toml)
COPY --from=uv --chown=1000:100 /uv /tmp/uv
COPY --chown=1000:100 examples/pyproject.toml examples/uv.lock /tmp/almond-jupyter/
RUN /tmp/uv export --project /tmp/almond-jupyter --frozen --no-hashes --no-emit-project --no-header \
      --group lab --group ai -o /tmp/almond-jupyter/requirements.txt && \
    pip install --no-cache-dir -r /tmp/almond-jupyter/requirements.txt && \
    rm -rf /tmp/almond-jupyter /tmp/uv

# Makes the kernels track variables from the start, for the variable inspector
COPY --chown=1000:100 scripts/add-kernel-options.py /tmp/add-kernel-options.py
RUN python /tmp/add-kernel-options.py --variable-inspector && \
    rm -f /tmp/add-kernel-options.py
