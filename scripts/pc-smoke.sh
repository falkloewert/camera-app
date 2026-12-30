#!/usr/bin/env bash
# Emulator-Rundgang (scripts/emulator-smoke.sh) für einen gepushten Branch auf dem Zorin-PC.
# Aufruf von docker01: scripts/pc-smoke.sh <branch>
# Schnelle Vorab-Prüfung für Agenten; der GitHub-Smoke (ui-evidence.yml) bleibt das Tor im PR.
# Exit 75: PC beschäftigt (Spiel läuft oder zu wenig freier RAM) -> GitHub-Smoke oder scripts/acceptance/ nehmen.
# Belege (Screenshots, Video, Logcat) landen auf docker01 unter build/pc-smoke/<branch>/.
# Nutzt denselben Worktree wie pc-check.sh, eine frisch geprüfte APK wird also nicht neu gebaut.
# Grafik wie in der CI per Software (swiftshader): läuft ohne angemeldeten Desktop und lässt die GPU frei.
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
# Alles in main: bash liest das Skript ganz, bevor adb/emulator am stdin (dem Skript) lesen könnten.
main() {
set -euo pipefail
local BRANCH="$1" SAFE="$2"
export ANDROID_HOME="$HOME/Android/Sdk"
export JAVA_TOOL_OPTIONS="-Duser.language=en -Duser.country=US"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
local AVD=camera-smoke IMAGE="system-images;android-34;google_apis;x86_64" SERIAL=emulator-5570
local WT="$HOME/camera-app-wt/$SAFE" START=$SECONDS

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

# Eigene Ref statt FETCH_HEAD: die teilen sich alle Läufe, parallel käme der Stand eines anderen Branches heraus.
git -C "$HOME/camera-app" fetch -q https://github.com/falkloewert/camera-app.git "+$BRANCH:refs/pc/$SAFE"
local SHA
SHA=$(git -C "$HOME/camera-app" rev-parse "refs/pc/$SAFE")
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

# adb-Server vor dem Lock starten: als Dauerprozess würde er das Lock-fd erben und die Sperre ewig halten.
adb start-server >/dev/null 2>&1
exec 9>/tmp/camera-app-emulator.lock
flock 9
busy && exit 75

# Einmal-Einrichtung: eigenes AVD wie in der CI (API 34, pixel_6, beide Kameras emuliert).
if ! emulator -list-avds 2>/dev/null | grep -qx "$AVD"; then
  [[ -d "$ANDROID_HOME/system-images/android-34/google_apis/x86_64" ]] || sdkmanager --install "$IMAGE" < <(yes) >/dev/null
  echo no | avdmanager create avd -n "$AVD" -k "$IMAGE" -d pixel_6 >/dev/null
  local CFG="$HOME/.android/avd/$AVD.avd/config.ini"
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
  -gpu "${PC_SMOKE_GPU:-swiftshader_indirect}" >/tmp/camera-smoke-emulator.log 2>&1 9>&- &
EMU_PID=$!
# Emulator immer beenden, damit der Auto-Schlaf von pc-build-run greift.
# Jeder Befehl mit "|| true": unter set -e würde ein Fehlschlag hier den Exit-Code eines grünen Laufs überschreiben.
trap 'timeout 10 adb -s emulator-5570 emu kill >/dev/null 2>&1 || true; sleep 3; kill -9 "$EMU_PID" 2>/dev/null || true; wait "$EMU_PID" 2>/dev/null || true' EXIT

local booted=""
for _ in $(seq 60); do
  kill -0 "$EMU_PID" 2>/dev/null || break
  if [[ "$(timeout 5 adb -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then
    booted=1
    break
  fi
  sleep 2
done
if [[ -z "$booted" ]]; then
  echo "== Emulator nicht gebootet, siehe /tmp/camera-smoke-emulator.log:" >&2
  tail -20 /tmp/camera-smoke-emulator.log >&2
  exit 1
fi
# emulator-smoke.sh macht pm clear: nur auf diesem Emulator laufen lassen, nie auf einem angesteckten Pixel.
if [[ "$(timeout 5 adb -s "$SERIAL" shell getprop ro.kernel.qemu 2>/dev/null | tr -d '\r')" != 1 ]]; then
  echo "== $SERIAL ist kein Emulator, Abbruch." >&2
  exit 1
fi
export ANDROID_SERIAL="$SERIAL"
echo "== Emulator bereit nach $((SECONDS - START)) s"
local s
for s in window_animation_scale transition_animation_scale animator_duration_scale; do
  adb shell settings put global "$s" 0
done

./scripts/emulator-smoke.sh app-v2/build/outputs/apk/debug/app-v2-debug.apk build/ui-evidence
echo "== pc-smoke grün nach $((SECONDS - START)) s"
}
main "$@" </dev/null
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
