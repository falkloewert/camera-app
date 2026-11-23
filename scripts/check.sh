#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
IMAGE_NAME="camera-app-builder:local"
CACHE_VOLUME="camera-app-gradle-cache"

MODE="auto"
EXPLICIT_MODE=""
REBUILD_IMAGE=0
RUST_MODE="auto"
RUST_STATUS=""
CUSTOM_TASKS=0
TASKS=()

usage() {
  cat <<'EOF'
Usage: scripts/check.sh [options] [gradle-tasks...]

Options:
  --docker         Force running inside the Docker build sandbox
  --local          Force running with local Java + Android SDK
  --rebuild-image  Rebuild the Docker builder image before running
  --with-rust      Also run scripts/check-rust.sh (fmt, clippy, test)
  --skip-rust      Skip scripts/check-rust.sh even if rust/ has changes
  -h, --help       Show this help

Default Gradle tasks:
  assembleDebug testDebugUnitTest lintDebug

Rust integration:
  When no custom Gradle tasks are passed and rust/panorama-stitcher/Cargo.toml
  exists, scripts/check-rust.sh runs automatically if rust/ has uncommitted
  changes or commits vs origin/master. Use --with-rust to force it or
  --skip-rust to skip it.
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --docker)
      MODE="docker"
      EXPLICIT_MODE="docker"
      shift
      ;;
    --local)
      MODE="local"
      EXPLICIT_MODE="local"
      shift
      ;;
    --rebuild-image)
      REBUILD_IMAGE=1
      MODE="docker"
      EXPLICIT_MODE="docker"
      shift
      ;;
    --with-rust|--rust)
      RUST_MODE="always"
      shift
      ;;
    --skip-rust)
      RUST_MODE="never"
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      CUSTOM_TASKS=1
      TASKS+=("$1")
      shift
      ;;
  esac
done

if [[ ${#TASKS[@]} -eq 0 ]]; then
  TASKS=(assembleDebug testDebugUnitTest lintDebug)
fi

has_local_toolchain() {
  command -v javac >/dev/null 2>&1 \
    && [[ -n "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}" ]] \
    && [[ -d "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}/platforms/android-36" ]]
}

if [[ "$MODE" == "auto" ]]; then
  if has_local_toolchain; then
    MODE="local"
  else
    MODE="docker"
  fi
fi

has_rust_changes() {
  command -v git >/dev/null 2>&1 || return 1
  git -C "$ROOT_DIR" rev-parse --is-inside-work-tree >/dev/null 2>&1 || return 1

  if [[ -n "$(git -C "$ROOT_DIR" status --porcelain -- rust/ 2>/dev/null)" ]]; then
    return 0
  fi

  local base_ref=""
  if git -C "$ROOT_DIR" rev-parse --verify --quiet origin/master >/dev/null; then
    base_ref="origin/master"
  elif git -C "$ROOT_DIR" rev-parse --verify --quiet master >/dev/null; then
    base_ref="master"
  fi

  if [[ -n "$base_ref" ]] && ! git -C "$ROOT_DIR" diff --quiet "${base_ref}...HEAD" -- rust/ 2>/dev/null; then
    return 0
  fi

  return 1
}

should_run_rust() {
  if [[ "$RUST_MODE" == "never" ]]; then
    RUST_STATUS="skipped (--skip-rust)"
    return 1
  fi

  if [[ ! -f "${ROOT_DIR}/rust/panorama-stitcher/Cargo.toml" ]] || [[ ! -f "${ROOT_DIR}/scripts/check-rust.sh" ]]; then
    if [[ "$RUST_MODE" == "always" ]]; then
      echo "[check] ERROR: --with-rust requested, but rust/panorama-stitcher/Cargo.toml or scripts/check-rust.sh is missing." >&2
      exit 1
    fi
    return 1
  fi

  if [[ "$RUST_MODE" == "always" ]]; then
    return 0
  fi

  if [[ "$CUSTOM_TASKS" -ne 0 ]]; then
    RUST_STATUS="skipped (custom Gradle tasks; pass --with-rust to run)"
    return 1
  fi

  if has_rust_changes; then
    return 0
  fi

  RUST_STATUS="skipped (no changes in rust/; pass --with-rust to force)"
  return 1
}

discover_gradle_modules() {
  local gradle_file mod_dir rel
  while IFS= read -r gradle_file; do
    mod_dir="$(dirname "$gradle_file")"
    rel="${mod_dir#"${ROOT_DIR}/"}"
    if [[ -d "${mod_dir}/build" ]]; then
      printf '%s\n' "$rel"
    fi
  done < <(
    find "$ROOT_DIR" -mindepth 2 -maxdepth 3 \
      \( -name .git -o -name .gradle -o -name build -o -name buildSrc -o -name gradle -o -name rust -o -name docs -o -name scripts -o -name docker \) -prune \
      -o -type f \( -name 'build.gradle' -o -name 'build.gradle.kts' \) -print \
      | sort -u
  )
}

print_summary() {
  echo ""
  echo "=== camera-app check summary ==="
  local mod apk apk_size test_dir lint_xml
  while IFS= read -r mod; do
    [[ -n "$mod" ]] || continue

    if [[ -d "${ROOT_DIR}/${mod}/build/outputs/apk/debug" ]]; then
      while IFS= read -r apk; do
        apk_size="$(du -h "$apk" | cut -f1)"
        echo "APK (${mod}):        $apk ($apk_size)"
      done < <(find "${ROOT_DIR}/${mod}/build/outputs/apk/debug" -maxdepth 1 -type f -name '*.apk' | sort)
    fi

    for test_dir in "${ROOT_DIR}/${mod}/build/test-results/testDebugUnitTest" "${ROOT_DIR}/${mod}/build/test-results/test"; do
      if [[ -d "$test_dir" ]] && compgen -G "${test_dir}/TEST-*.xml" >/dev/null; then
        python3 - "$mod" "$test_dir" <<'PY' 2>/dev/null || true
import glob, os, sys, xml.etree.ElementTree as ET
mod, test_dir = sys.argv[1], sys.argv[2]
total = failures = errors = skipped = 0
for path in glob.glob(os.path.join(test_dir, "TEST-*.xml")):
    root = ET.parse(path).getroot()
    total += int(root.attrib.get("tests", 0))
    failures += int(root.attrib.get("failures", 0))
    errors += int(root.attrib.get("errors", 0))
    skipped += int(root.attrib.get("skipped", 0))
print(f"Unit tests ({mod}): {total} run, {failures} failed, {errors} errors, {skipped} skipped")
PY
      fi
    done

    lint_xml="${ROOT_DIR}/${mod}/build/reports/lint-results-debug.xml"
    if [[ -f "$lint_xml" ]]; then
      python3 - "$mod" "$lint_xml" <<'PY' 2>/dev/null || true
import sys, xml.etree.ElementTree as ET
mod, lint_xml = sys.argv[1], sys.argv[2]
root = ET.parse(lint_xml).getroot()
issues = root.findall("issue")
errors = sum(1 for i in issues if i.attrib.get("severity") in ("Error", "Fatal"))
warnings = sum(1 for i in issues if i.attrib.get("severity") == "Warning")
print(f"Lint ({mod}):       {errors} errors, {warnings} warnings (report: {mod}/build/reports/lint-results-debug.html)")
PY
    fi
  done < <(discover_gradle_modules)

  if [[ -n "$RUST_STATUS" ]]; then
    echo "Rust (panorama-stitcher): ${RUST_STATUS}"
  fi
}

run_rust_check() {
  local rust_flags=()
  if [[ "$REBUILD_IMAGE" -eq 1 ]]; then
    rust_flags+=(--rebuild-image)
  elif [[ "$EXPLICIT_MODE" == "docker" ]]; then
    rust_flags+=(--docker)
  elif [[ "$EXPLICIT_MODE" == "local" ]]; then
    rust_flags+=(--local)
  fi

  if [[ ${#rust_flags[@]} -gt 0 ]]; then
    echo "[check] Running Rust checks: scripts/check-rust.sh ${rust_flags[*]}"
    bash "${ROOT_DIR}/scripts/check-rust.sh" "${rust_flags[@]}"
  else
    echo "[check] Running Rust checks: scripts/check-rust.sh"
    bash "${ROOT_DIR}/scripts/check-rust.sh"
  fi
  RUST_STATUS="passed"
}

if [[ "$MODE" == "local" ]]; then
  echo "[check] Running locally: ./gradlew --no-daemon ${TASKS[*]}"
  (cd "$ROOT_DIR" && ./gradlew --no-daemon -Dorg.gradle.jvmargs="-Xmx3072m -XX:MaxMetaspaceSize=768m" "${TASKS[@]}")
else
  if ! command -v docker >/dev/null 2>&1; then
    echo "[check] ERROR: Neither local Android SDK (API 36) nor Docker is available." >&2
    exit 1
  fi

  if [[ "$REBUILD_IMAGE" -eq 1 ]] || ! docker image inspect "$IMAGE_NAME" >/dev/null 2>&1; then
    echo "[check] Building Docker sandbox image ${IMAGE_NAME}..."
    docker build -f "${ROOT_DIR}/docker/android-builder.Dockerfile" -t "$IMAGE_NAME" "$ROOT_DIR"
  fi

  # Ensure the persistent Gradle cache volume exists and is writable by the host UID
  docker volume inspect "$CACHE_VOLUME" >/dev/null 2>&1 || docker volume create "$CACHE_VOLUME" >/dev/null

  echo "[check] Running in Docker (${IMAGE_NAME}): ./gradlew --no-daemon ${TASKS[*]}"
  docker run --rm \
    --user "$(id -u):$(id -g)" \
    --memory=6g \
    --cpus=2.0 \
    -e HOME=/gradle-cache \
    -e ANDROID_USER_HOME=/gradle-cache/.android \
    -e GRADLE_OPTS='-Duser.home=/gradle-cache "-Dorg.gradle.jvmargs=-Xmx3072m -XX:MaxMetaspaceSize=768m" -Dorg.gradle.daemon=false' \
    -v "${ROOT_DIR}:/workspace" \
    -v "${CACHE_VOLUME}:/gradle-cache" \
    -w /workspace \
    "$IMAGE_NAME" \
    ./gradlew --no-daemon -Dorg.gradle.jvmargs="-Xmx3072m -XX:MaxMetaspaceSize=768m" "${TASKS[@]}"
fi

if should_run_rust; then
  run_rust_check
fi

print_summary
