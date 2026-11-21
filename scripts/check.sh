#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
IMAGE_NAME="camera-app-builder:local"
CACHE_VOLUME="camera-app-gradle-cache"

MODE="auto"
REBUILD_IMAGE=0
TASKS=()

usage() {
  cat <<'EOF'
Usage: scripts/check.sh [options] [gradle-tasks...]

Options:
  --docker         Force running inside the Docker build sandbox
  --local          Force running with local Java + Android SDK
  --rebuild-image  Rebuild the Docker builder image before running
  -h, --help       Show this help

Default Gradle tasks:
  assembleDebug testDebugUnitTest lintDebug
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

print_summary() {
  echo ""
  echo "=== camera-app check summary ==="
  for mod in app spike; do
    local apk="${ROOT_DIR}/${mod}/build/outputs/apk/debug/${mod}-debug.apk"
    if [[ -f "$apk" ]]; then
      local apk_size
      apk_size="$(du -h "$apk" | cut -f1)"
      echo "APK (${mod}):        $apk ($apk_size)"
    fi

    local test_dir="${ROOT_DIR}/${mod}/build/test-results/testDebugUnitTest"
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

    local lint_xml="${ROOT_DIR}/${mod}/build/reports/lint-results-debug.xml"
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
  done
}

if [[ "$MODE" == "local" ]]; then
  echo "[check] Running locally: ./gradlew --no-daemon ${TASKS[*]}"
  (cd "$ROOT_DIR" && ./gradlew --no-daemon "${TASKS[@]}")
  print_summary
  exit 0
fi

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
  --memory=4g \
  --cpus=2.0 \
  -e HOME=/gradle-cache \
  -e ANDROID_USER_HOME=/gradle-cache/.android \
  -e GRADLE_OPTS="-Duser.home=/gradle-cache -Dorg.gradle.jvmargs=-Xmx2048m -Dorg.gradle.daemon=false" \
  -v "${ROOT_DIR}:/workspace" \
  -v "${CACHE_VOLUME}:/gradle-cache" \
  -w /workspace \
  "$IMAGE_NAME" \
  ./gradlew --no-daemon "${TASKS[@]}"

print_summary
