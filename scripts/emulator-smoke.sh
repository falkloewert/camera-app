#!/usr/bin/env bash
set -euo pipefail

# Headless UI smoke test & visual evidence capture for de.falkloewert.cameraapp.
# Requires a booted Android emulator or connected ADB device and a built Debug APK.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APK_PATH="${1:-${ROOT_DIR}/app/build/outputs/apk/debug/app-debug.apk}"
OUT_DIR="${2:-${ROOT_DIR}/build/ui-evidence}"

APP_PKG="de.falkloewert.cameraapp"
MAIN_ACTIVITY="${APP_PKG}/net.sourceforge.opencamera.MainActivity"
VIDEO_REMOTE="/sdcard/camera-app-smoke.mp4"

mkdir -p "${OUT_DIR}/screenshots"

if [[ ! -f "$APK_PATH" ]]; then
  echo "[smoke] ERROR: APK not found at $APK_PATH" >&2
  exit 1
fi

echo "[smoke] Waiting for ADB device..."
adb wait-for-device
adb shell input keyevent 82 >/dev/null 2>&1 || true # unlock screen if locked

echo "[smoke] Installing ${APK_PATH} (granting runtime permissions)..."
adb install -r -g "$APK_PATH"

# Clear logs and stale recording
adb logcat -c
adb shell rm -f "$VIDEO_REMOTE" /sdcard/ui-dump.xml || true

# Start screen recording in the background (max 45s)
echo "[smoke] Starting screen recording..."
adb shell screenrecord --size 720x1280 --bit-rate 2000000 --time-limit 45 "$VIDEO_REMOTE" &
RECORD_PID=$!

cleanup() {
  if kill -0 "$RECORD_PID" 2>/dev/null; then
    adb shell pkill -2 screenrecord >/dev/null 2>&1 || true
    wait "$RECORD_PID" 2>/dev/null || true
  fi
}
trap cleanup EXIT

dump_and_tap_id() {
  local res_id="$1"
  local xml_file="${OUT_DIR}/ui-hierarchy-step.xml"
  adb shell uiautomator dump /sdcard/ui-dump.xml >/dev/null 2>&1 || return 1
  adb pull /sdcard/ui-dump.xml "$xml_file" >/dev/null 2>&1 || return 1
  local coords
  coords="$(python3 - "$xml_file" "$res_id" <<'PY'
import re, sys, xml.etree.ElementTree as ET
tree = ET.parse(sys.argv[1])
target = sys.argv[2]
for node in tree.iter("node"):
    rid = node.attrib.get("resource-id", "")
    if rid.endswith(":id/" + target) or rid == target:
        bounds = node.attrib.get("bounds", "")
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", bounds)
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            if x2 > x1 and y2 > y1:
                print(f"{(x1 + x2) // 2} {(y1 + y2) // 2}")
                sys.exit(0)
sys.exit(1)
PY
  )" || return 1

  echo "[smoke] Tapping ${res_id} at (${coords})..."
  # shellcheck disable=SC2086
  adb shell input tap $coords
  return 0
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

echo "[smoke] Launching ${MAIN_ACTIVITY}..."
adb shell am force-stop "$APP_PKG" || true
adb shell am start -W -n "$MAIN_ACTIVITY"
sleep 5

# Dismiss Open Camera first-run welcome dialog ("OK" -> android:id/button1) if shown
if dump_and_tap_id "button1"; then
  echo "[smoke] Dismissed first-run dialog"
  sleep 2
fi

adb shell uiautomator dump /sdcard/ui-dump.xml >/dev/null 2>&1 || true
adb pull /sdcard/ui-dump.xml "${OUT_DIR}/ui-hierarchy-initial.xml" >/dev/null 2>&1 || true

assert_alive "launch"
capture_shot "01-viewfinder"

# Step 2: Open Settings Sheet (if visible)
if dump_and_tap_id "settings_sheet_button"; then
  sleep 2
  assert_alive "settings_sheet"
  capture_shot "02-settings-sheet"
  adb shell input keyevent 4 # BACK
  sleep 1
else
  echo "[smoke] Note: settings_sheet_button not found in hierarchy; skipping shot 02"
fi

# Step 3: Open Pro Panel (if visible)
if dump_and_tap_id "pro_panel_button"; then
  sleep 2
  assert_alive "pro_panel"
  capture_shot "03-pro-panel"
  adb shell input keyevent 4 # BACK
  sleep 1
else
  echo "[smoke] Note: pro_panel_button not found in hierarchy; skipping shot 03"
fi

# Step 4: Switch to Panorama mode (if visible)
if dump_and_tap_id "mode_bar_panorama"; then
  sleep 2
  assert_alive "panorama_mode"
  capture_shot "04-panorama-mode"
else
  echo "[smoke] Note: mode_bar_panorama not found in hierarchy; skipping shot 04"
fi

# Final UI hierarchy dump
adb shell uiautomator dump /sdcard/ui-dump.xml >/dev/null 2>&1 || true
adb pull /sdcard/ui-dump.xml "${OUT_DIR}/ui-hierarchy-final.xml" >/dev/null 2>&1 || true

# Stop recording and pull video
echo "[smoke] Stopping screen recording..."
adb shell pkill -2 screenrecord >/dev/null 2>&1 || true
wait "$RECORD_PID" 2>/dev/null || true
sleep 2
if adb shell test -f "$VIDEO_REMOTE" 2>/dev/null; then
  adb pull "$VIDEO_REMOTE" "${OUT_DIR}/camera-app-smoke.mp4" >/dev/null
  echo "[smoke] Saved video: ${OUT_DIR}/camera-app-smoke.mp4 ($(du -h "${OUT_DIR}/camera-app-smoke.mp4" | cut -f1))"
fi

# Collect logcat and verify no fatal crash in our app
adb logcat -d > "${OUT_DIR}/logcat.txt"
if grep -E "FATAL EXCEPTION|Process: ${APP_PKG}" "${OUT_DIR}/logcat.txt" | grep -q "${APP_PKG}"; then
  echo "[smoke] ERROR: Fatal exception detected for ${APP_PKG} in logcat!" >&2
  grep -A 25 "FATAL EXCEPTION" "${OUT_DIR}/logcat.txt" | head -n 40 >&2
  exit 1
fi

echo "[smoke] SUCCESS: UI smoke test & evidence capture passed."
