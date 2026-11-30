#!/usr/bin/env bash
# Headless acceptance emulator on docker01 (KVM): `start` boots AVD "accept" (Android 15, virtual-scene back
# camera) detached and waits for boot, `stop` shuts it down. Serial: emulator-5560.
# One-time setup: Android SDK in ~/android-sdk (emulator, platform-tools, system image android-35 google_apis
# x86_64), AVD in ~/.android/avd/accept.avd, user in group kvm. See .agents/skills/test-camera-app.md.
set -euo pipefail

SDK="${ANDROID_SDK_ROOT:-$HOME/android-sdk}"
ADB="${ADB:-adb}"
SERIAL=emulator-5560

case "${1:-}" in
  start)
    if $ADB -s $SERIAL get-state >/dev/null 2>&1; then echo "$SERIAL already running"; exit 0; fi
    ANDROID_SDK_ROOT="$SDK" setsid nohup sg kvm -c "$SDK/emulator/emulator -avd accept -no-window -no-audio \
      -no-boot-anim -no-snapshot-save -gpu swiftshader_indirect -port 5560" >"${TMPDIR:-/tmp}/acceptance-emulator.log" 2>&1 < /dev/null &
    for _ in $(seq 60); do
      [ "$($ADB -s $SERIAL shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && { echo "$SERIAL booted"; exit 0; }
      sleep 5
    done
    echo "emulator did not boot, see ${TMPDIR:-/tmp}/acceptance-emulator.log" >&2; exit 1 ;;
  stop)
    $ADB -s $SERIAL emu kill >/dev/null 2>&1 || true ;;
  *)
    echo "usage: $0 start|stop" >&2; exit 2 ;;
esac
