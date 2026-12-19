#!/usr/bin/env bash
set -euo pipefail

# Headless UI smoke test & visual evidence capture for :app-v2 (de.falkloewert.cameraapp.v2).
# Requires a booted Android emulator or connected ADB device and a built app-v2 Debug APK.
# Several devices attached: pick one with ANDROID_SERIAL=<serial> (adb reads it).
# Buttons are found by content-desc or text (Compose), English or German UI.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APK_PATH="${1:-${ROOT_DIR}/app-v2/build/outputs/apk/debug/app-v2-debug.apk}"
OUT_DIR="${2:-${ROOT_DIR}/build/ui-evidence}"

APP_PKG="de.falkloewert.cameraapp.v2.debug"
MAIN_ACTIVITY="${APP_PKG}/de.falkloewert.cameraapp.v2.MainActivity"
VIDEO_REMOTE="/sdcard/camera-app-smoke.mp4"
PHOTO_DIR="/sdcard/Pictures/Falks Kamera"
MOVIE_DIR="/sdcard/Movies/Falks Kamera"

mkdir -p "${OUT_DIR}/screenshots"

if [[ ! -f "$APK_PATH" ]]; then
  echo "[smoke] ERROR: APK not found at $APK_PATH" >&2
  exit 1
fi

echo "[smoke] Waiting for ADB device..."
adb wait-for-device
# Screen on, no keyguard (no PIN on emulators), no notification shade over the app
adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
adb shell cmd statusbar collapse >/dev/null 2>&1 || true

echo "[smoke] Installing ${APK_PATH} (granting runtime permissions)..."
adb install -r -g "$APK_PATH"

# Clear logs and stale recording
adb logcat -c
adb shell rm -f "$VIDEO_REMOTE" /sdcard/ui-dump.xml || true

# Start screen recording in the background (max 90s)
echo "[smoke] Starting screen recording..."
adb shell screenrecord --size 720x1280 --bit-rate 2000000 --time-limit 90 "$VIDEO_REMOTE" &
RECORD_PID=$!

cleanup() {
  if kill -0 "$RECORD_PID" 2>/dev/null; then
    adb shell pkill -2 screenrecord >/dev/null 2>&1 || true
    wait "$RECORD_PID" 2>/dev/null || true
  fi
}
trap cleanup EXIT

dump_ui() {
  adb shell uiautomator dump /sdcard/ui-dump.xml >/dev/null 2>&1 || return 1
  adb pull /sdcard/ui-dump.xml "$1" >/dev/null 2>&1
}

# Prints the centre of the first enabled node whose content-desc or text equals one of the '|'-separated
# labels. Retries for up to $2 seconds (default 20): the emulator camera takes a while to bind.
find_ui() {
  local labels="$1" wait_s="${2:-20}" xml_file="${OUT_DIR}/ui-hierarchy-step.xml" coords
  local deadline=$((SECONDS + wait_s))
  while :; do
    if dump_ui "$xml_file" && coords="$(python3 -I - "$xml_file" "$labels" <<'PY'
import re, sys, xml.etree.ElementTree as ET
labels = set(sys.argv[2].split("|"))
for node in ET.parse(sys.argv[1]).iter("node"):
    if node.attrib.get("enabled") == "false":
        continue
    if node.attrib.get("content-desc") in labels or node.attrib.get("text") in labels:
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            if x2 > x1 and y2 > y1:
                print(f"{(x1 + x2) // 2} {(y1 + y2) // 2}")
                sys.exit(0)
sys.exit(1)
PY
    )"; then
      echo "$coords"
      return 0
    fi
    if ((SECONDS >= deadline)); then
      echo "[smoke] ERROR: '${labels}' not found on screen" >&2
      return 1
    fi
    sleep 2
  done
}

tap_ui() {
  local coords
  coords="$(find_ui "$@")" || return 1
  echo "[smoke] Tapping '$1' at (${coords})..."
  # shellcheck disable=SC2086
  adb shell input tap $coords
}

# Taps a mode/world switch while raw screen captures are sampled and fails when the middle of the viewfinder
# turns black (#238: a mode switch must keep the frozen frame up until the new session shows a picture). The
# background sampler uses `adb exec-out screencap` (raw RGBA, no PNG decoder) and checks a 5x5 grid in the
# viewfinder centre; the emulated camera shows a bright test picture there.
switch_without_black() {
  local name="$1" labels="$2" wait_s="${3:-4}" coords
  coords="$(find_ui "$labels")" || return 1
  local report="${OUT_DIR}/black-watch-${name}.txt"
  python3 -I - "$report" "$wait_s" <<'PY' &
import struct, subprocess, sys, time

report, seconds = sys.argv[1], float(sys.argv[2])
end = time.monotonic() + seconds
frames = black = 0
worst = []
while time.monotonic() < end:
    try:
        raw = subprocess.run(["adb", "exec-out", "screencap"], capture_output=True, timeout=30).stdout
    except Exception:
        continue
    if len(raw) < 16:
        continue
    w, h, fmt = struct.unpack("<III", raw[:12])
    if w <= 0 or h <= 0 or fmt not in (1, 2, 5) or len(raw) < 12 + w * h * 4:
        continue
    header = len(raw) - w * h * 4
    if header not in (12, 16):
        continue
    levels = []
    for fy in (0.22, 0.28, 0.34, 0.40, 0.46):
        for fx in (0.35, 0.425, 0.5, 0.575, 0.65):
            o = header + (int(h * fy) * w + int(w * fx)) * 4
            levels.append(max(raw[o], raw[o + 1], raw[o + 2]))
    level = max(levels)
    frames += 1
    if level <= 8:
        black += 1
        worst.append(f"frame {frames}: max {level}")
with open(report, "w") as f:
    f.write(f"frames={frames} black={black}\n")
    for line in worst[:5]:
        f.write(line + "\n")
sys.exit(1 if frames == 0 or black > 0 else 0)
PY
  local watcher=$!
  sleep 0.4
  echo "[smoke] Switching to '${labels}' at (${coords}) (black-frame watch running)..."
  # shellcheck disable=SC2086
  adb shell input tap $coords
  local status=0
  wait "$watcher" || status=$?
  cat "${report}" 2>/dev/null || true
  if ((status != 0)); then
    echo "[smoke] ERROR: black viewfinder frame during switch to '${labels}' (see ${report})" >&2
    return 1
  fi
  echo "[smoke] No black viewfinder frame during switch to '${labels}'"
}

capture_shot() {
  local name="$1"
  local target="${OUT_DIR}/screenshots/${name}.png"
  adb exec-out screencap -p > "$target"
  if [[ ! -s "$target" ]]; then
    echo "[smoke] ERROR: Screenshot ${target} is empty" >&2
    return 1
  fi
  echo "[smoke] Captured ${target} ($(du -h "$target" | cut -f1))"
}

assert_alive() {
  local step="$1"
  local pid
  pid="$(adb shell pidof "$APP_PKG" 2>/dev/null | tr -d '\r\n' || true)"
  if [[ -z "$pid" ]]; then
    echo "[smoke] ERROR: ${APP_PKG} is not running after step '${step}'!" >&2
    return 1
  fi
  echo "[smoke] Process alive (${APP_PKG}, pid=${pid}) after '${step}'"
}

media_count() {
  adb shell ls "'$1'" 2>/dev/null | tr -d '\r' | grep -c . || true
}

# Waits up to 20s for one more file in a MediaStore folder (photos and videos are written asynchronously).
assert_new_media() {
  local dir="$1" before="$2" step="$3" now
  for _ in $(seq 10); do
    now="$(media_count "$dir")"
    if ((now > before)); then
      echo "[smoke] Saved after '${step}': ${dir} now holds ${now} file(s)"
      return 0
    fi
    sleep 2
  done
  echo "[smoke] ERROR: nothing new saved in ${dir} after '${step}'" >&2
  return 1
}

echo "[smoke] Launching ${MAIN_ACTIVITY} with default settings..."
adb shell am force-stop "$APP_PKG" || true
# Saved settings (e.g. a photo timer) would change the flow; pm clear also drops the permissions.
adb shell pm clear "$APP_PKG" >/dev/null
for perm in CAMERA RECORD_AUDIO; do adb shell pm grant "$APP_PKG" "android.permission.${perm}"; done
adb shell am start -W -n "$MAIN_ACTIVITY"

# Step 1: viewfinder is up once the photo shutter is on screen
find_ui "Take photo|Foto aufnehmen" 60 >/dev/null
dump_ui "${OUT_DIR}/ui-hierarchy-initial.xml" || true
assert_alive "launch"
sleep 5 # let the emulated camera deliver frames
capture_shot "01-viewfinder"

# Step 2: a normal photo must leave the adjustment panel open (#216). The AVD may
# lack exposure compensation and manual white balance, but always has the tiles.
tap_ui "Open adjustments|Regler öffnen"
find_ui "Brightness|Helligkeit" >/dev/null
capture_shot "01b-photo-adjustments"
photos_before="$(media_count "$PHOTO_DIR")"
tap_ui "Take photo|Foto aufnehmen"
sleep 3
assert_alive "photo"
assert_new_media "$PHOTO_DIR" "$photos_before" "photo"
find_ui "Shadows|Schatten" >/dev/null
capture_shot "02-photo-taken"
adb shell input keyevent KEYCODE_BACK
find_ui "Open adjustments|Regler öffnen" >/dev/null

# Step 3: video start / stop (the world switch is also a mode-switch transition check)
switch_without_black "photo-video" "Video" 4 # photo world: only the world switch carries this label
videos_before="$(media_count "$MOVIE_DIR")"
tap_ui "Start video recording|Videoaufnahme starten"
sleep 5
assert_alive "video_recording"
capture_shot "03-video-recording"
tap_ui "Stop video recording|Videoaufnahme stoppen"
# The shutter offers "start" again once the clip is finalized (slow on emulators)
find_ui "Start video recording|Videoaufnahme starten" 60 >/dev/null
assert_alive "video_stopped"
assert_new_media "$MOVIE_DIR" "$videos_before" "video"
capture_shot "04-video-stopped"

# Step 4: switch camera (front)
tap_ui "Switch camera|Kamera wechseln"
sleep 5
assert_alive "switch_camera"
capture_shot "05-camera-switched"

# Step 5: switch mode (time lapse works on front and back camera)
switch_without_black "video-timelapse" "Time lapse|Zeitraffer" 4
assert_alive "time_lapse_mode"
capture_shot "06-time-lapse-mode"

# Step 6: back to the photo world (crosses the world switch and the mode change)
switch_without_black "timelapse-photo" "Photo|Foto" 4
assert_alive "photo_mode_again"

# Final UI hierarchy dump
dump_ui "${OUT_DIR}/ui-hierarchy-final.xml" || true

# Stop recording and pull video
echo "[smoke] Stopping screen recording..."
adb shell pkill -2 screenrecord >/dev/null 2>&1 || true
wait "$RECORD_PID" 2>/dev/null || true
sleep 2
if adb shell test -f "$VIDEO_REMOTE" 2>/dev/null; then
  adb pull "$VIDEO_REMOTE" "${OUT_DIR}/camera-app-smoke.mp4" >/dev/null
  echo "[smoke] Saved video: ${OUT_DIR}/camera-app-smoke.mp4 ($(du -h "${OUT_DIR}/camera-app-smoke.mp4" | cut -f1))"
fi

# Collect logcat and verify no fatal crash in our app (the line after FATAL EXCEPTION names the process)
adb logcat -d > "${OUT_DIR}/logcat.txt"
if grep -A1 "FATAL EXCEPTION" "${OUT_DIR}/logcat.txt" | grep -q "Process: ${APP_PKG}"; then
  echo "[smoke] ERROR: Fatal exception detected for ${APP_PKG} in logcat!" >&2
  grep -A 25 "FATAL EXCEPTION" "${OUT_DIR}/logcat.txt" | head -n 40 >&2
  exit 1
fi

echo "[smoke] SUCCESS: UI smoke test & evidence capture passed."
