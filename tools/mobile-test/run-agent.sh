#!/usr/bin/env bash
# One command: emulator up -> install debug APK -> seed media -> let a free
# opencode model explore the app and write a bug report.
#
# Usage: tools/mobile-test/run-agent.sh
# Env:   MODEL=opencode/subq-savant-1.4-free  (any opencode model id)
#        APK=app/build/outputs/apk/debug/app-debug.apk
set -euo pipefail

REPO="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$REPO"

MODEL="${MODEL:-opencode/subq-savant-1.4-free}"
APK="${APK:-app/build/outputs/apk/debug/app-debug.apk}"
SDK="${ANDROID_SDK_ROOT:-/opt/android-sdk}"
ADB="$SDK/platform-tools/adb"
HERE=tools/mobile-test

if [ ! -f "$APK" ]; then
  JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk}" ./gradlew :app:assembleDebug --no-daemon
fi

"$HERE/emulator.sh" start
"$HERE/emulator.sh" wait
"$ADB" install -r "$APK" >/dev/null
"$HERE/seed-media.sh"

exec opencode run --auto -m "$MODEL" "$(cat "$HERE/brief.md")"
