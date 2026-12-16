#!/usr/bin/env bash
# The big acceptance test (after larger topics only, it costs time): JVM checks, UI walk on the docker01
# emulator and on the phone, hardware matrix on the phone, then report.md (ROT/GELB/GRÜN per state).
# The screenshots are meant for an independent evaluator (Opus), see .agents/skills/test-camera-app.md.
# Usage: scripts/acceptance/run-acceptance.sh <phone-serial> <out-dir> <app-v2 APK, e.g. the CI artifact>
set -euo pipefail

PHONE="${1:?phone adb serial}"
OUT="${2:?output directory}"
APK="${3:?app-v2 debug APK (CI artifact for the phone: local builds are signed differently)}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
export ADB="${ADB:-adb}"
EMU=emulator-5560
mkdir -p "$OUT"

echo "1/5 JVM checks"; "$ROOT/scripts/check.sh" >"$OUT/check.log" 2>&1
echo "2/5 emulator UI walk"
"$ROOT/scripts/acceptance/emulator.sh" start
$ADB -s $EMU install -r -g "$APK" >/dev/null
python3 -I "$ROOT/scripts/acceptance/ui-walk.py" $EMU "$OUT"
echo "3/5 phone hardware matrix"; "$ROOT/scripts/acceptance/run-device.sh" "$PHONE" "$OUT"
echo "4/5 phone UI walk"
$ADB -s "$PHONE" install -r "$APK" >/dev/null
python3 -I "$ROOT/scripts/acceptance/ui-walk.py" "$PHONE" "$OUT"
for app in de.falkloewert.cameraapp.v2 de.falkloewert.cameraapp.v2.debug; do $ADB -s "$PHONE" shell am force-stop $app; done
echo "5/5 report"; python3 -I "$ROOT/scripts/acceptance/report.py" "$OUT"
echo "report: $OUT/report.md"
