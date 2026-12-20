#!/usr/bin/env bash
# Pushes the bundled sample video as a fake anime library into the app's own
# internal files dir (always readable by the app) and launches the
# debug app pointed at it through the debug-only folder hook.
#
# Files are written as the app user via `run-as`: files pushed by adb are
# owned by `shell` and the app cannot even list them under scoped storage.
set -euo pipefail

SDK="${ANDROID_SDK_ROOT:-/opt/android-sdk}"
ADB="$SDK/platform-tools/adb"
PKG=dev.katsumi
ROOT=/data/data/$PKG/files/Anime
REPO="$(cd "$(dirname "$0")/../.." && pwd)"
SAMPLE="$REPO/app/src/main/assets/sample.mp4"

[ -f "$SAMPLE" ] || { echo "missing $SAMPLE (run the debug build that packages it)" >&2; exit 1; }

push_as_app() { # <local file> <path under the app's files dir>
  # The whole device command is passed as ONE quoted string: adb joins its
  # arguments and the device shell re-splits them, so spaces in paths only
  # survive when the device-side quotes are part of the string we send.
  "$ADB" shell "run-as $PKG mkdir -p 'files/$(dirname "$2")'"
  "$ADB" exec-in "run-as $PKG sh -c 'cat > files/seed.tmp'" < "$1"
  "$ADB" shell "run-as $PKG mv files/seed.tmp 'files/$2'"
}

push_as_app "$SAMPLE" "Anime/Frieren/Season 1/[SubPlease] Frieren - 01 (1080p).mp4"
push_as_app "$SAMPLE" "Anime/Frieren/Season 1/[SubPlease] Frieren - 02 (1080p).mp4"
push_as_app "$SAMPLE" "Anime/Vinland Saga/Season 2/Vinland Saga S02E01 1080p.mp4"

"$ADB" shell am force-stop "$PKG"
"$ADB" shell am start -n "$PKG/.MainActivity" --es dev.katsumi.extra.FOLDER "$ROOT" >/dev/null
echo "seeded $ROOT and launched $PKG"
