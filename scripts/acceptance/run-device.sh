#!/usr/bin/env bash
# Hardware matrix of the acceptance test on a real device: builds the core-camera test APK (Docker),
# runs AcceptanceMatrixDeviceTest and pulls its facts to <out>/device.jsonl.
# Usage: scripts/acceptance/run-device.sh <adb-serial> <out-dir>
set -euo pipefail

SERIAL="${1:?adb serial, e.g. 100.106.47.27:5555}"
OUT="${2:?output directory}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ADB="${ADB:-adb} -s $SERIAL"
PKG=de.falkloewert.cameraapp.core.camera.test
APK="$ROOT/core-camera/build/outputs/apk/androidTest/debug/core-camera-debug-androidTest.apk"

mkdir -p "$OUT"
"$ROOT/scripts/check.sh" :core-camera:assembleDebugAndroidTest >"$OUT/build-device.log" 2>&1
$ADB install -r -g "$APK" >/dev/null

old_timeout="$($ADB shell settings get system screen_off_timeout | tr -d '\r')"
trap '$ADB shell settings put system screen_off_timeout "$old_timeout"' EXIT
$ADB shell settings put system screen_off_timeout 1800000
$ADB shell input keyevent KEYCODE_WAKEUP
# The camera app would hold the camera (CAMERA_IN_USE).
for app in de.falkloewert.cameraapp.v2 de.falkloewert.cameraapp.v2.debug; do $ADB shell am force-stop $app; done
$ADB shell input keyevent KEYCODE_HOME

# KEEP=true keeps the captures in the album "AcceptanceTest" (Movies/Pictures) for a look at full size.
$ADB shell am instrument -w -e keep "${KEEP:-false}" \
  -e class de.falkloewert.cameraapp.core.camera.AcceptanceMatrixDeviceTest \
  "$PKG/androidx.test.runner.AndroidJUnitRunner" >"$OUT/instrument.log" 2>&1 || true
$ADB pull "/sdcard/Android/data/$PKG/files/acceptance.jsonl" "$OUT/device.jsonl" >/dev/null
echo "device facts: $(wc -l <"$OUT/device.jsonl") lines in $OUT/device.jsonl"
