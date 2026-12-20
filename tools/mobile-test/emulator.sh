#!/usr/bin/env bash
# Emulator lifecycle for the mobile test harness.
# Usage: emulator.sh [create|start|wait|stop|status]
set -euo pipefail

SDK="${ANDROID_SDK_ROOT:-/opt/android-sdk}"
ADB="$SDK/platform-tools/adb"
EMU="$SDK/emulator/emulator"
AVD="${AVD_NAME:-katsumi34}"
IMAGE="${SYSTEM_IMAGE:-system-images;android-34;google_apis;x86_64}"
LOG="/tmp/mobile-test-emulator.log"

cmd="${1:-status}"
case "$cmd" in
  create)
    "$SDK/cmdline-tools/latest/bin/avdmanager" create avd -n "$AVD" -k "$IMAGE" -d pixel_5 --force
    ;;
  start)
    if "$ADB" get-state >/dev/null 2>&1; then
      echo "emulator already running"
      exit 0
    fi
    nohup "$EMU" -avd "$AVD" -no-window -no-audio -no-boot-anim \
      -gpu swiftshader_indirect -no-snapshot-save >"$LOG" 2>&1 &
    echo "emulator starting (log: $LOG)"
    ;;
  wait)
    "$ADB" wait-for-device
    for _ in $(seq 1 180); do
      if [ "$("$ADB" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; then
        "$ADB" shell input keyevent 82 >/dev/null 2>&1 || true
        echo "emulator booted"
        exit 0
      fi
      sleep 2
    done
    echo "emulator did not boot within 6 minutes" >&2
    exit 1
    ;;
  stop)
    "$ADB" emu kill >/dev/null 2>&1 || true
    ;;
  status)
    "$ADB" devices -l
    ;;
  *)
    echo "usage: $0 [create|start|wait|stop|status]" >&2
    exit 2
    ;;
esac
