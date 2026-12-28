#!/usr/bin/env bash
set -euo pipefail

# Headless UI smoke test & visual evidence capture for :app-v2 (de.falkloewert.cameraapp.v2).
# Requires a booted Android emulator or connected ADB device and a built app-v2 Debug APK.
# Several devices attached: pick one with ANDROID_SERIAL=<serial> (adb reads it).
# Buttons are found by content-desc or text (Compose); the app is English only (#214).

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APK_PATH="${1:-${ROOT_DIR}/app-v2/build/outputs/apk/debug/app-v2-debug.apk}"
OUT_DIR="${2:-${ROOT_DIR}/build/ui-evidence}"

APP_PKG="de.falkloewert.cameraapp.v2.debug"
MAIN_ACTIVITY="${APP_PKG}/de.falkloewert.cameraapp.v2.MainActivity"
VIDEO_REMOTE="/sdcard/camera-app-smoke.mp4"
PHOTO_DIR="/sdcard/Pictures/Falks Kamera Dev"
MOVIE_DIR="/sdcard/Movies/Falks Kamera Dev"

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

# screenrecord stops after 180 s, less than the whole walk takes on a slow runner. The walk is therefore
# recorded in two parts, and each part is checked for its own mode switches.
start_recording() {
  echo "[smoke] Starting screen recording..."
  date +%s%3N > "${OUT_DIR}/record-start-ms.txt"
  : > "${OUT_DIR}/black-switches.txt"
  adb shell screenrecord --size 720x1280 --bit-rate 2000000 --time-limit 180 "$VIDEO_REMOTE" &
  RECORD_PID=$!
}
: > "${OUT_DIR}/black-frames.txt"
start_recording

cleanup() {
  rm -f "${OUT_DIR}/.ui-xml-fresh"
  if kill -0 "$RECORD_PID" 2>/dev/null; then
    adb shell pkill -2 screenrecord >/dev/null 2>&1 || true
    wait "$RECORD_PID" 2>/dev/null || true
  fi
}
trap cleanup EXIT

UI_XML_FRESH_FILE="${OUT_DIR}/.ui-xml-fresh"

invalidate_ui() {
  rm -f "$UI_XML_FRESH_FILE"
}

press_back() {
  adb shell input keyevent KEYCODE_BACK
  invalidate_ui
}

dump_ui() {
  local tmp="${1}.tmp"
  if adb exec-out 'uiautomator dump /sdcard/ui-dump.xml >/dev/null 2>&1 && cat /sdcard/ui-dump.xml' > "$tmp" 2>/dev/null \
    && grep -q '</hierarchy>' "$tmp" 2>/dev/null; then
    mv -f "$tmp" "$1"
    return 0
  fi
  rm -f "$tmp"
  adb shell uiautomator dump /sdcard/ui-dump.xml >/dev/null 2>&1 || return 1
  adb pull /sdcard/ui-dump.xml "$1" >/dev/null 2>&1
}

parse_ui_exact() {
  python3 -I - "$1" "$2" <<'PY'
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
}

# Prints the centre of the first enabled node whose content-desc or text equals one of the '|'-separated
# labels. Retries for up to $2 seconds (default 20): the emulator camera takes a while to bind.
# Reuses the most recent hierarchy dump if no UI-mutating input happened since it was captured; falls back
# to a fresh dump immediately if the requested label is not in the cached tree.
find_ui() {
  local labels="$1" wait_s="${2:-20}" xml_file="${OUT_DIR}/ui-hierarchy-step.xml" coords
  if [[ -f "$UI_XML_FRESH_FILE" && -f "$xml_file" ]] && coords="$(parse_ui_exact "$xml_file" "$labels" 2>/dev/null)"; then
    echo "$coords"
    return 0
  fi
  local deadline=$((SECONDS + wait_s))
  while :; do
    if dump_ui "$xml_file"; then
      : > "$UI_XML_FRESH_FILE"
      if coords="$(parse_ui_exact "$xml_file" "$labels")"; then
        echo "$coords"
        return 0
      fi
    fi
    if ((SECONDS >= deadline)); then
      echo "[smoke] ERROR: '${labels}' not found on screen" >&2
      return 1
    fi
    sleep 0.5
  done
}

tap_ui() {
  local coords
  coords="$(find_ui "$@")" || return 1
  echo "[smoke] Tapping '$1' at (${coords})..."
  # shellcheck disable=SC2086
  adb shell input tap $coords
  invalidate_ui
  sleep 0.3
}

parse_ui_contains() {
  python3 -I - "$1" "$2" <<'PY'
import re, sys, xml.etree.ElementTree as ET
needles = sys.argv[2].split("|")
for node in ET.parse(sys.argv[1]).iter("node"):
    if node.attrib.get("enabled") == "false":
        continue
    desc = node.attrib.get("content-desc", "")
    text = node.attrib.get("text", "")
    if any(n in desc or n in text for n in needles):
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            if x2 > x1 and y2 > y1:
                print(f"{(x1 + x2) // 2} {(y1 + y2) // 2}")
                sys.exit(0)
sys.exit(1)
PY
}

# Like find_ui/tap_ui, matching any enabled node whose text or content-desc contains one of the '|'-separated
# substrings (needed for dynamic gallery tiles).
find_ui_contains() {
  local needles="$1" wait_s="${2:-20}" xml_file="${OUT_DIR}/ui-hierarchy-step.xml" coords
  if [[ -f "$UI_XML_FRESH_FILE" && -f "$xml_file" ]] && coords="$(parse_ui_contains "$xml_file" "$needles" 2>/dev/null)"; then
    echo "$coords"
    return 0
  fi
  local deadline=$((SECONDS + wait_s))
  while :; do
    if dump_ui "$xml_file"; then
      : > "$UI_XML_FRESH_FILE"
      if coords="$(parse_ui_contains "$xml_file" "$needles")"; then
        echo "$coords"
        return 0
      fi
    fi
    if ((SECONDS >= deadline)); then
      echo "[smoke] ERROR: substring '${needles}' not found on screen" >&2
      if [[ -f "$xml_file" ]]; then
        echo "[smoke] Visible nodes:" >&2
        grep -oE '(text|content-desc)="[^"]+"' "$xml_file" | sort -u | head -n 40 >&2 || true
      fi
      return 1
    fi
    sleep 0.5
  done
}

tap_ui_contains() {
  local coords
  coords="$(find_ui_contains "$@")" || return 1
  echo "[smoke] Tapping substring '$1' at (${coords})..."
  # shellcheck disable=SC2086
  adb shell input tap $coords
  invalidate_ui
  sleep 0.3
}

# Checks that a captured screenshot is not black in the middle (e.g. SphereViewer GL surface, #330).
check_not_black() {
  local image="$1" name="$2"
  python3 -I - "$image" "$name" <<'PY'
import re, subprocess, sys
image, name = sys.argv[1:3]
res = subprocess.run([
    "ffmpeg", "-hide_banner", "-loglevel", "error", "-i", image, "-vf",
    "crop=iw*0.6:ih*0.6:iw*0.2:ih*0.2,signalstats,metadata=mode=print:file=-:key=lavfi.signalstats.YAVG",
    "-f", "null", "-",
], capture_output=True, text=True, timeout=60)
m = re.search(r"YAVG=([0-9.]+)", res.stdout)
if not m:
    print(f"ERROR: could not measure brightness of {name}: {res.stderr.strip()[:200]}", file=sys.stderr)
    sys.exit(1)
y = float(m.group(1))
print(f"[smoke] {name}: center YAVG={y:.1f}")
if y < 20.0:
    print(f"ERROR: {name} stayed black (YAVG={y:.1f} < 20.0)", file=sys.stderr)
    sys.exit(1)
PY
}

# Taps a mode/world switch and notes the wall-clock time; `check_black_frames` later analyses the recorded
# video around each tap (#238: a mode switch must keep the frozen frame up until the new session shows a
# picture). The video covers 30 fps between raw `screencap` calls, which take seconds on the emulator.
switch_without_black() {
  local name="$1" labels="$2" coords
  coords="$(find_ui "$labels")" || return 1
  echo "[smoke] Switching to '${labels}' at (${coords})..."
  # shellcheck disable=SC2086
  adb shell input tap $coords
  invalidate_ui
  printf '%s %s\n' "$name" "$(date +%s%3N)" >> "${OUT_DIR}/black-switches.txt"
}

# Checks the centre of the viewfinder in the screen recording around every mode-switch tap: the emulated
# camera shows a bright picture, so any frame with YAVG < 20 there is a black intermediate frame (#238).
check_black_frames() {
  local video="$1" report="${OUT_DIR}/black-frames.txt"
  if ! command -v ffmpeg >/dev/null 2>&1; then
    echo "[smoke] ERROR: ffmpeg needed for the black-frame check (#238)" >&2
    return 1
  fi
  python3 -I - "$video" "${OUT_DIR}/record-start-ms.txt" "${OUT_DIR}/black-switches.txt" "$report" <<'PY'
import re, subprocess, sys
video, starts, switches, report = sys.argv[1:5]
record_start = int(open(starts).read().strip())
checks = []
for line in open(switches):
    parts = line.split()
    if len(parts) == 2:
        checks.append((parts[0], int(parts[1])))
if not checks:
    print("ERROR: no mode switches recorded for the black-frame check", file=sys.stderr)
    sys.exit(1)
lines, bad = [], []
for name, tap_ms in checks:
    rel = (tap_ms - record_start) / 1000.0
    start = max(0.0, rel - 1.5)
    res = subprocess.run([
        "ffmpeg", "-hide_banner", "-loglevel", "error", "-ss", f"{start:.3f}", "-t", "8.000",
        "-i", video, "-vf",
        "crop=iw*0.3:ih*0.25:iw*0.35:ih*0.22,signalstats,metadata=mode=print:file=-:key=lavfi.signalstats.YAVG",
        "-an", "-f", "null", "-",
    ], capture_output=True, text=True, timeout=120)
    pts, ys = None, []
    for line in res.stdout.splitlines():
        m = re.search(r"pts_time:([0-9.]+)", line)
        if m:
            pts = float(m.group(1))
        m = re.search(r"YAVG=([0-9.]+)", line)
        if m and pts is not None:
            ys.append((pts, float(m.group(1))))
    if not ys:
        print(f"ERROR: no video frames in switch window '{name}' at {start:.1f}s: {res.stderr.strip()[:200]}", file=sys.stderr)
        sys.exit(1)
    dark = [(t, y) for t, y in ys if y < 20.0]
    lines.append(f"{name}: frames={len(ys)} minY={min(y for _, y in ys):.1f} black={len(dark)}")
    for t, y in dark[:5]:
        bad.append(f"{name} at video {start + t:.2f}s (Y={y:.1f})")
open(report, "a").write("\n".join(lines + bad) + "\n")
print("\n".join(lines))
if bad:
    print("ERROR: black viewfinder frame(s) during mode switch:\n  " + "\n  ".join(bad), file=sys.stderr)
    sys.exit(1)
PY
}

finish_recording() {
  local video="${OUT_DIR}/$1.mp4"
  echo "[smoke] Stopping screen recording..."
  adb shell pkill -2 screenrecord >/dev/null 2>&1 || true
  wait "$RECORD_PID" 2>/dev/null || true
  sleep 2
  if ! adb shell test -f "$VIDEO_REMOTE" 2>/dev/null; then
    echo "[smoke] ERROR: no screen recording to check mode switches for black frames (#238)" >&2
    exit 1
  fi
  adb pull "$VIDEO_REMOTE" "$video" >/dev/null
  adb shell rm -f "$VIDEO_REMOTE"
  echo "[smoke] Saved video: ${video} ($(du -h "$video" | cut -f1))"
  echo "[smoke] Checking recorded mode switches for black viewfinder frames..."
  check_black_frames "$video"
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
  for _ in $(seq 40); do
    now="$(media_count "$dir")"
    if ((now > before)); then
      echo "[smoke] Saved after '${step}': ${dir} now holds ${now} file(s)"
      return 0
    fi
    sleep 0.5
  done
  echo "[smoke] ERROR: nothing new saved in ${dir} after '${step}'" >&2
  return 1
}

# On a loaded machine the emulator's launcher may hang; its "isn't responding" dialog then covers our app.
# Our own app still fails the run: without the dialog Android ends it, and assert_alive notices.
adb shell settings put global hide_error_dialogs 1

echo "[smoke] Launching ${MAIN_ACTIVITY} with default settings..."
invalidate_ui
adb shell am force-stop "$APP_PKG" || true
# Saved settings (e.g. a photo timer) would change the flow; pm clear also drops the permissions.
adb shell pm clear "$APP_PKG" >/dev/null
for perm in CAMERA RECORD_AUDIO; do adb shell pm grant "$APP_PKG" "android.permission.${perm}"; done
adb shell am start -W -n "$MAIN_ACTIVITY"

# Step 1: viewfinder is up once the photo shutter is on screen
find_ui "Take photo" 60 >/dev/null
cp "${OUT_DIR}/ui-hierarchy-step.xml" "${OUT_DIR}/ui-hierarchy-initial.xml" || true
assert_alive "launch"
sleep 5 # let the emulated camera deliver frames
capture_shot "01-viewfinder"

# Step 2: a normal photo must leave the adjustment panel open (#216). The AVD may
# lack exposure compensation and manual white balance, but always has the tiles.
tap_ui "Open adjustments|Regler öffnen"
find_ui "Brightness|Helligkeit" >/dev/null
capture_shot "01b-photo-adjustments"
photos_before="$(media_count "$PHOTO_DIR")"
tap_ui "Take photo"
sleep 3
assert_alive "photo"
assert_new_media "$PHOTO_DIR" "$photos_before" "photo"
find_ui "White balance|Weißabgleich" >/dev/null
capture_shot "02-photo-taken"
press_back
find_ui "Open adjustments|Regler öffnen" >/dev/null

# Step 2b: the settings sheet with both tabs (#271, #225)
tap_ui "Settings|Einstellungen"
find_ui "Photo settings" >/dev/null
sleep 2
capture_shot "02b-settings-general"
tap_ui "Pro"
sleep 2
capture_shot "02c-settings-pro"
assert_alive "settings_sheet"
press_back
find_ui "Take photo" >/dev/null

# Step 3: video start / stop (the world switch is also a mode-switch transition check)
switch_without_black "photo-video" "Video" # photo world: only the world switch carries this label
sleep 4
videos_before="$(media_count "$MOVIE_DIR")"
tap_ui "Start video recording"
sleep 5
assert_alive "video_recording"
capture_shot "03-video-recording"
tap_ui "Stop video recording"
# The shutter offers "start" again once the clip is finalized (slow on emulators)
find_ui "Start video recording" 60 >/dev/null
assert_alive "video_stopped"
assert_new_media "$MOVIE_DIR" "$videos_before" "video"
capture_shot "04-video-stopped"

# Step 3b: the thumbnail opens the gallery at the video, its overview shows it too, back returns to the camera (#117).
# Not after a mode switch: its black background would count as a black frame there
tap_ui "Open last capture|Letzte Aufnahme öffnen"
find_ui "Overview|Übersicht" >/dev/null
assert_alive "gallery_viewer"
capture_shot "04b-gallery-viewer"
tap_ui "Overview|Übersicht"
find_ui "Gallery|Galerie" >/dev/null
sleep 2
assert_alive "gallery_overview"
capture_shot "04c-gallery-overview"
press_back
find_ui "Start video recording" 60 >/dev/null
assert_alive "gallery_closed"

# Step 4: switch camera (front)
tap_ui "Switch camera|Kamera wechseln"
sleep 5
assert_alive "switch_camera"
capture_shot "05-camera-switched"

# Step 5: switch mode (time lapse works on front and back camera)
switch_without_black "video-timelapse" "Time-lapse"
sleep 4
assert_alive "time_lapse_mode"
capture_shot "06-time-lapse-mode"
finish_recording "camera-app-smoke"
start_recording

# Step 5b: the strength pill opens the sheet, a choice keeps it open and shows on the pill afterwards (#265)
tap_ui "Time-lapse: 5x faster"
find_ui "Speed|Geschwindigkeit" >/dev/null
tap_ui "30x faster|30-fach schneller"
sleep 1
find_ui "Speed|Geschwindigkeit" >/dev/null
capture_shot "06b-time-lapse-speed"
# The two times are one sum with the speed: setting one calculates the other (#219)
tap_ui "Record for"
tap_ui "5 min"
find_ui "10s" >/dev/null
capture_shot "06c-time-lapse-length"
tap_ui "No limit"
press_back
find_ui "Time-lapse: 30x faster" >/dev/null
assert_alive "time_lapse_speed"

# Step 6: back to the photo world (crosses the world switch and the mode change)
switch_without_black "timelapse-photo" "Photo"
sleep 3
assert_alive "photo_mode_again"

# Final UI hierarchy dump
dump_ui "${OUT_DIR}/ui-hierarchy-final.xml" || true

finish_recording "camera-app-smoke-2"

# Step 7: open a 2:1 sphere test picture in SphereViewer from the gallery and verify it is not black (#330)
SPHERE_NAME="FK_SPHERE_20991231_235959.jpg"
SPHERE_LOCAL="${OUT_DIR}/${SPHERE_NAME}"
SPHERE_REMOTE="/storage/emulated/0/Pictures/Falks Kamera Dev/${SPHERE_NAME}"
ffmpeg -y -hide_banner -loglevel error \
  -f lavfi -i testsrc2=size=2048x1024:duration=1:rate=1 \
  -frames:v 1 -q:v 2 "$SPHERE_LOCAL"
# Grant READ_MEDIA_IMAGES for this step so MediaStore shows the pushed test image in the app's gallery too.
adb shell pm grant "$APP_PKG" android.permission.READ_MEDIA_IMAGES
adb shell "mkdir -p '/storage/emulated/0/Pictures/Falks Kamera Dev'"
adb push "$SPHERE_LOCAL" "$SPHERE_REMOTE" >/dev/null
adb shell "content call --uri content://media --method scan_file --arg '${SPHERE_REMOTE}'"
invalidate_ui
sleep 2

# Gallery -> overview -> 360° picture -> "View 360°"
tap_ui "Open last capture|Letzte Aufnahme öffnen"
tap_ui "Overview|Übersicht"
find_ui "Gallery|Galerie" >/dev/null
tap_ui_contains "360° picture|360°-Bild"
tap_ui "View 360°|360° ansehen"
find_ui "Panorama, swipe to look around|Rundum-Bild, wischen dreht den Blick" 30 >/dev/null
sleep 2
assert_alive "sphere_gallery"
capture_shot "07-sphere-gallery"
check_not_black "${OUT_DIR}/screenshots/07-sphere-gallery.png" "sphere-gallery"
tap_ui "Close|Schließen"
find_ui "View 360°|360° ansehen" >/dev/null
tap_ui "Back|Zurück"
find_ui "Gallery|Galerie" >/dev/null
press_back
find_ui "Take photo" 60 >/dev/null
adb shell "rm -f '${SPHERE_REMOTE}'" >/dev/null 2>&1 || true
adb shell "content call --uri content://media --method scan_file --arg '${SPHERE_REMOTE}'" >/dev/null 2>&1 || true

# Collect logcat and verify no fatal crash in our app (the line after FATAL EXCEPTION names the process)
adb logcat -d > "${OUT_DIR}/logcat.txt"
if grep -A1 "FATAL EXCEPTION" "${OUT_DIR}/logcat.txt" | grep -q "Process: ${APP_PKG}"; then
  echo "[smoke] ERROR: Fatal exception detected for ${APP_PKG} in logcat!" >&2
  grep -A 25 "FATAL EXCEPTION" "${OUT_DIR}/logcat.txt" | head -n 40 >&2
  exit 1
fi

echo "[smoke] SUCCESS: UI smoke test & evidence capture passed."
