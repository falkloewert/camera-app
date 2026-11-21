#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CRATE_REL="rust/panorama-stitcher"
CRATE_DIR="${ROOT_DIR}/${CRATE_REL}"
IMAGE_NAME="camera-app-rust-builder:local"
CACHE_VOLUME="camera-app-cargo-cache"

MODE="auto"
REBUILD_IMAGE=0
CHECK_ARGS=()

usage() {
  cat <<'EOF'
Usage: scripts/check-rust.sh [options] [subcommand]

Options:
  --docker         Force running inside the Docker Rust sandbox
  --local          Force running with local cargo/rustfmt/clippy
  --rebuild-image  Rebuild the Docker Rust builder image before running
  -h, --help       Show this help

Default checks (when no subcommand is given):
  1. cargo fmt --check
  2. cargo clippy --all-targets -- -D warnings
  3. cargo test
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --docker)
      MODE="docker"
      shift
      ;;
    --local)
      MODE="local"
      shift
      ;;
    --rebuild-image)
      REBUILD_IMAGE=1
      MODE="docker"
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      CHECK_ARGS+=("$1")
      shift
      ;;
  esac
done

has_local_rust() {
  command -v cargo >/dev/null 2>&1 \
    && command -v rustc >/dev/null 2>&1 \
    && cargo fmt --version >/dev/null 2>&1 \
    && cargo clippy --version >/dev/null 2>&1
}

if [[ "$MODE" == "auto" ]]; then
  if has_local_rust; then
    MODE="local"
  else
    MODE="docker"
  fi
fi

run_checks_cmd() {
  if [[ ${#CHECK_ARGS[@]} -gt 0 ]]; then
    printf '%q ' cargo "${CHECK_ARGS[@]}"
  else
    printf '%s' "cargo fmt --check && cargo clippy --all-targets -- -D warnings && cargo test"
  fi
}

CMD_STR="$(run_checks_cmd)"

if [[ "$MODE" == "local" ]]; then
  echo "[check-rust] Running locally in ${CRATE_REL}: ${CMD_STR}"
  (cd "$CRATE_DIR" && bash -euo pipefail -c "$CMD_STR")
  echo "=== rust/panorama-stitcher check passed (local) ==="
  exit 0
fi

if ! command -v docker >/dev/null 2>&1; then
  echo "[check-rust] ERROR: Neither local Rust toolchain (cargo + rustfmt + clippy) nor Docker is available." >&2
  exit 1
fi

if [[ "$REBUILD_IMAGE" -eq 1 ]] || ! docker image inspect "$IMAGE_NAME" >/dev/null 2>&1; then
  echo "[check-rust] Building Docker Rust sandbox image ${IMAGE_NAME}..."
  docker build -f "${ROOT_DIR}/docker/rust-builder.Dockerfile" -t "$IMAGE_NAME" "$ROOT_DIR"
fi

docker volume inspect "$CACHE_VOLUME" >/dev/null 2>&1 || docker volume create "$CACHE_VOLUME" >/dev/null

echo "[check-rust] Running in Docker (${IMAGE_NAME}) in ${CRATE_REL}: ${CMD_STR}"
docker run --rm \
  --user "$(id -u):$(id -g)" \
  --memory=4g \
  --cpus=2.0 \
  -e HOME=/cargo-cache \
  -e CARGO_HOME=/cargo-cache \
  -v "${ROOT_DIR}:/workspace" \
  -v "${CACHE_VOLUME}:/cargo-cache" \
  -w "/workspace/${CRATE_REL}" \
  "$IMAGE_NAME" \
  bash -euo pipefail -c "$CMD_STR"

echo "=== rust/panorama-stitcher check passed (docker) ==="
