#!/usr/bin/env bash
# Saves a screenshot to /tmp/mobile-test-shots/shot-N.png and prints the path.
set -euo pipefail

SDK="${ANDROID_SDK_ROOT:-/opt/android-sdk}"
ADB="$SDK/platform-tools/adb"

dir=/tmp/mobile-test-shots
mkdir -p "$dir"
n=$(find "$dir" -name 'shot-*.png' | wc -l)
out="$dir/shot-$((n + 1)).png"
"$ADB" exec-out screencap -p >"$out"
echo "$out"
