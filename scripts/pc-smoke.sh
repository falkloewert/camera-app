#!/usr/bin/env bash
# Emulator-Rundgang (scripts/emulator-smoke.sh) für einen gepushten Branch auf dem Zorin-PC, mit echter GPU.
# Aufruf von docker01: scripts/pc-smoke.sh <branch>
# Schnelle Vorab-Prüfung für Agenten; der GitHub-Smoke (ui-evidence.yml) bleibt das Tor im PR.
# Exit 75: PC beschäftigt (Spiel läuft oder zu wenig freier RAM) -> GitHub-Smoke oder scripts/acceptance/ nehmen.
# Belege (Screenshots, Video, Logcat) landen auf docker01 unter build/pc-smoke/<branch>/.
# Nutzt denselben Worktree wie pc-check.sh, eine frisch geprüfte APK wird also nicht neu gebaut.
set -euo pipefail

BRANCH="${1:?Branch angeben}"
SAFE="${BRANCH//\//-}"
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="${ROOT_DIR}/build/pc-smoke/${SAFE}"
PC_HOST="${PC_BUILD_HOST:-pc}"

if command -v pc-build-run >/dev/null 2>&1; then
  RUN=(pc-build-run --)
else
  RUN=(ssh "$PC_HOST")
fi

set +e
"${RUN[@]}" bash -s -- "$BRANCH" "$SAFE" <<'EOF'
set -euo pipefail
BRANCH="$1"; SAFE="$2"
export ANDROID_HOME="$HOME/Android/Sdk"
export JAVA_TOOL_OPTIONS="-Duser.language=en -Duser.country=US"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
AVD=camera-smoke
IMAGE="system-images;android-34;google_apis;x86_64"
SERIAL=emulator-5570
WT="$HOME/camera-app-wt/$SAFE"
START=$SECONDS

# Falk spielt oder der RAM reicht nicht für Emulator + Desktop: nicht stören, Agent nimmt einen anderen Weg.
busy() {
  local grund avail_mb
  grund="$(/usr/local/bin/ha-pc status 2>/dev/null | python3 -c 'import json,sys; print(json.load(sys.stdin).get("grund",""))' || true)"
  if [[ ",${grund// /}," == *",spiel,"* ]]; then
    echo "== PC beschäftigt: Spiel läuft. Abbruch (75), GitHub-Smoke oder scripts/acceptance/ nehmen." >&2
    return 0
  fi
  avail_mb=$(awk '/MemAvailable/ {print int($2/1024)}' /proc/meminfo)
  if (( avail_mb < 4096 )); then
    echo "== PC beschäftigt: nur ${avail_mb} MB RAM frei. Abbruch (75)." >&2
    return 0
  fi
  return 1
}
busy && exit 75

git -C "$HOME/camera-app" fetch -q https://github.com/falkloewert/camera-app.git "$BRANCH"
SHA=$(git -C "$HOME/camera-app" rev-parse FETCH_HEAD)
if [[ -d "$WT" ]]; then
  git -C "$WT" checkout -q --detach "$SHA"
else
  mkdir -p "$HOME/camera-app-wt"
  git -C "$HOME/camera-app" worktree add -q --detach "$WT" "$SHA"
  cp "$HOME/camera-app/local.properties" "$WT/" 2>/dev/null || true
fi
cd "$WT"
rm -rf build/ui-evidence
echo "== $BRANCH @ $(git rev-parse --short HEAD), warte auf Build-Lock ..."
flock /tmp/camera-app-gradle.lock nice -n 10 ./gradlew --no-daemon -q \
  -Dorg.gradle.jvmargs="-Xmx3072m -XX:MaxMetaspaceSize=768m" :app-v2:assembleDebug
echo "== APK fertig nach $((SECONDS - START)) s, warte auf Emulator-Lock ..."

exec 9>/tmp/camera-app-emulator.lock
flock 9
busy && exit 75

# Einmal-Einrichtung: eigenes AVD wie in der CI (API 34, pixel_6, beide Kameras emuliert).
if ! emulator -list-avds | grep -qx "$AVD"; then
  [[ -d "$ANDROID_HOME/system-images/android-34/google_apis/x86_64" ]] || sdkmanager --install "$IMAGE" < <(yes) >/dev/null
  echo no | avdmanager create avd -n "$AVD" -k "$IMAGE" -d pixel_6 >/dev/null
  CFG="$HOME/.android/avd/$AVD.avd/config.ini"
  sed -i -E '/^hw\.(cpu\.ncore|ramSize|camera\.back|camera\.front|keyboard) ?=/d' "$CFG"
  cat >> "$CFG" <<'INI'
hw.cpu.ncore=4
hw.ramSize=2048M
hw.camera.back=emulated
hw.camera.front=emulated
hw.keyboard=yes
INI
fi

nice -n 10 emulator -avd "$AVD" -port 5570 -no-window -no-audio -no-boot-anim -no-snapshot \
  -gpu "${PC_SMOKE_GPU:-host}" >/tmp/camera-smoke-emulator.log 2>&1 &
EMU_PID=$!
# Emulator immer beenden, damit der Auto-Schlaf von pc-build-run greift.
trap 'adb -s "$SERIAL" emu kill >/dev/null 2>&1 || true; wait "$EMU_PID" 2>/dev/null || true' EXIT

for _ in $(seq 90); do
  [[ "$(adb -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]] && break
  kill -0 "$EMU_PID" 2>/dev/null || { echo "== Emulator beendet, siehe /tmp/camera-smoke-emulator.log:" >&2; tail -20 /tmp/camera-smoke-emulator.log >&2; exit 1; }
  sleep 2
done
# emulator-smoke.sh macht pm clear: nur auf diesem Emulator laufen lassen, nie auf einem angesteckten Pixel.
if [[ "$(adb -s "$SERIAL" shell getprop ro.kernel.qemu 2>/dev/null | tr -d '\r')" != 1 ]]; then
  echo "== $SERIAL ist kein gebooteter Emulator, Abbruch." >&2
  exit 1
fi
export ANDROID_SERIAL="$SERIAL"
echo "== Emulator bereit nach $((SECONDS - START)) s"
for s in window_animation_scale transition_animation_scale animator_duration_scale; do
  adb shell settings put global "$s" 0
done

./scripts/emulator-smoke.sh app-v2/build/outputs/apk/debug/app-v2-debug.apk build/ui-evidence
echo "== pc-smoke grün nach $((SECONDS - START)) s"
EOF
rc=$?
set -e

if [[ "$rc" -ne 75 ]]; then
  rm -rf "$OUT" && mkdir -p "$OUT"
  if scp -rq "${PC_HOST}:camera-app-wt/${SAFE}/build/ui-evidence/." "$OUT/" 2>/dev/null; then
    echo "== Belege: $OUT"
  fi
fi
exit "$rc"
