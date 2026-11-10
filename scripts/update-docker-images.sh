#!/usr/bin/env bash
set -eu

# TODO Convert to a mill task

# Builds the almond Docker images, one platform at a time, then merges them in multi-platform images
#
# Two kinds of images get built, from the two targets of docker/Dockerfile: base ones (JupyterLab and
# the almond kernels), and full ones, whose tags end with "-full" (the base image, plus the
# JupyterLab extensions and the Jupyter AI setup of the dev.jupyter* Mill commands)
#
# Usage:
#   scripts/update-docker-images.sh build <dir>
#     Builds the images for the platform of the Docker daemon (or DOCKER_PLATFORM if set, like
#     linux/arm64), pushes them by digest only, and writes their digests and tags under <dir>.
#     Run that on each platform, then gather the content of the <dir> of each platform in a single
#     directory.
#   scripts/update-docker-images.sh merge <dir>
#     Creates the tagged multi-platform images, from the digests and tags written under <dir> by
#     the build command.

DOCKER_REPO=almondsh/almond
# Snapshots go to a repository of their own, so that they don't show up among the tags of releases
SNAPSHOT_DOCKER_REPO=almondsh/almond-snapshot

[[ $# -eq 2 ]] || { echo "Usage: $0 build|merge <dir>" ; exit 1; }
MODE="$1"
DIR="$2"
[[ $MODE == build || $MODE == merge ]] || { echo "Unrecognized command: $MODE (expected build or merge)" ; exit 1; }

echo "$DOCKER_PASSWORD" | docker login -u "$DOCKER_USERNAME" --password-stdin

# Builds an image for DOCKER_PLATFORM from a target of the Dockerfile (base or full, or "" for its
# last stage), pushes it by digest, and writes its digest and tags under DIR/<first tag, sanitized>/
# The image is pushed to the repository of the first tag.
# The image is built from DOCKERFILE (docker/Dockerfile by default), with the root of the
# repository as build context.
# Usage: [DOCKERFILE=docker/<name>.Dockerfile] build_image <target> <scala versions> <tag>... [-- <extra docker buildx build args>...]
build_image() {
  local target="$1"
  local scala_versions="$2"
  shift 2
  local tags=()
  while [[ $# -gt 0 && "$1" != "--" ]]; do
    tags+=("$1")
    shift
  done
  [[ $# -gt 0 ]] && shift
  local repo="${tags[0]%:*}"
  local image_dir="$DIR/$(echo "${tags[0]}" | tr ':/' '__')"
  local platform_id="$(echo "$DOCKER_PLATFORM" | tr '/' '-')"
  mkdir -p "$image_dir"
  echo "Building ${tags[*]} for $DOCKER_PLATFORM"
  docker buildx build \
    --platform "$DOCKER_PLATFORM" \
    ${target:+--target "$target"} \
    --build-arg ALMOND_VERSION="$ALMOND_VERSION" \
    --build-arg SCALA_VERSIONS="$scala_versions" \
    -f "${DOCKERFILE:-docker/Dockerfile}" \
    "$@" \
    --output "type=image,name=${repo},push-by-digest=true,name-canonical=true,push=true" \
    --metadata-file "$image_dir/metadata-$platform_id.json" \
    .
  jq -r '."containerimage.digest"' "$image_dir/metadata-$platform_id.json" > "$image_dir/digest-$platform_id"
  rm -f "$image_dir/metadata-$platform_id.json"
  printf '%s\n' "${tags[@]}" > "$image_dir/tags"
}

build() {
  DOCKER_PLATFORM="${DOCKER_PLATFORM:-$(docker version -f '{{.Server.Os}}/{{.Server.Arch}}')}"

  SCALA212_VERSION="$(./mill --ticker false dev.scala212)"
  SCALA213_VERSION="$(./mill --ticker false dev.scala213)"
  SCALA3_VERSION="$(./mill --ticker false dev.scala3)"

  TAG="$(git describe --exact-match --tags --always "$(git rev-parse HEAD)" || true)"

  if [[ ${TAG} != v* ]]; then
    echo "Not on a git tag, creating snapshot image"
    # The kernels are installed from the snapshots the release job just pushed to the Sonatype
    # Central snapshots repository (see install-kernels.sh), so nothing needs to be built here
    ALMOND_VERSION="$(./mill --ticker false show 'scala.scala-kernel[2.13].publishVersion' | jq -r .)"
    [[ ${ALMOND_VERSION} == *-SNAPSHOT ]] || { echo "Expected a snapshot version, got ${ALMOND_VERSION}" ; exit 1; }
    build_image base "$SCALA3_VERSION $SCALA213_VERSION $SCALA212_VERSION" ${SNAPSHOT_DOCKER_REPO}:latest
    # same kernels as the image above, so the build reuses its layers
    build_image full "$SCALA3_VERSION $SCALA213_VERSION $SCALA212_VERSION" ${SNAPSHOT_DOCKER_REPO}:latest-full
  else
    ALMOND_VERSION="$(git describe --tags --abbrev=0 --match 'v*' | sed 's/^v//')"
    echo "Creating release images for almond ${ALMOND_VERSION}"
    IMAGE_NAME=${DOCKER_REPO}:${ALMOND_VERSION}
    build_image base "$SCALA3_VERSION" ${IMAGE_NAME}-scala-${SCALA3_VERSION}
    build_image base "$SCALA213_VERSION" ${IMAGE_NAME}-scala-${SCALA213_VERSION}
    build_image base "$SCALA212_VERSION" ${IMAGE_NAME}-scala-${SCALA212_VERSION}
    build_image base "$SCALA3_VERSION $SCALA213_VERSION $SCALA212_VERSION" \
      ${IMAGE_NAME} ${DOCKER_REPO}:latest
    # same kernels as the image above, so the build reuses its layers
    build_image full "$SCALA3_VERSION $SCALA213_VERSION $SCALA212_VERSION" \
      ${IMAGE_NAME}-full ${DOCKER_REPO}:latest-full
    # Image for Deepnote, whose base images only exist for linux/amd64
    if [[ $DOCKER_PLATFORM == linux/amd64 ]]; then
      DOCKERFILE=docker/deepnote.Dockerfile build_image "" "$SCALA3_VERSION $SCALA213_VERSION $SCALA212_VERSION" \
        ${IMAGE_NAME}-deepnote ${DOCKER_REPO}:latest-deepnote
    fi
  fi
}

# Creates a multi-platform image from the digests under image_dir, with the tags listed in its
# tags file
# Usage: merge_image <image_dir>
merge_image() {
  local image_dir="$1"
  local args=()
  local tag digest_file
  local repo="$(head -n 1 "$image_dir/tags")"
  repo="${repo%:*}"
  while read -r tag; do
    args+=(-t "$tag")
  done < "$image_dir/tags"
  for digest_file in "$image_dir"/digest-*; do
    args+=("${repo}@$(cat "$digest_file")")
  done
  echo "Creating ${args[*]}"
  docker buildx imagetools create "${args[@]}"
}

merge() {
  local tags_files=("$DIR"/*/tags)
  [[ -f "${tags_files[0]}" ]] || { echo "No images found under $DIR" ; exit 1; }
  # the images with the "latest" and "latest-full" tags are merged last, so that these tags are
  # only updated if all the other images could be created
  local tags_file latest_image_dirs=() image_dir
  for tags_file in "${tags_files[@]}"; do
    if grep -q -x -E "${DOCKER_REPO}:latest(-full)?" "$tags_file"; then
      latest_image_dirs+=("$(dirname "$tags_file")")
    else
      merge_image "$(dirname "$tags_file")"
    fi
  done
  for image_dir in "${latest_image_dirs[@]}"; do
    merge_image "$image_dir"
  done
}

"$MODE"
