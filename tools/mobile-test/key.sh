#!/usr/bin/env bash
# Sends a key event: back | home | enter | recents | menu | <numeric keycode>.
set -euo pipefail

SDK="${ANDROID_SDK_ROOT:-/opt/android-sdk}"
ADB="$SDK/platform-tools/adb"

case "${1:-back}" in
  back) k=4 ;;
  home) k=3 ;;
  enter) k=66 ;;
  recents) k=187 ;;
  menu) k=82 ;;
  *) k="$1" ;;
esac
"$ADB" shell input keyevent "$k"
