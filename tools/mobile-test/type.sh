#!/usr/bin/env bash
# Types text into the focused field. Spaces become %s (adb input text rules).
# Only plain ASCII is reliable; avoid quotes and non-ASCII.
set -euo pipefail

SDK="${ANDROID_SDK_ROOT:-/opt/android-sdk}"
ADB="$SDK/platform-tools/adb"

escaped=$(printf '%s' "$*" | sed 's/ /%s/g')
"$ADB" shell input text "$escaped"
