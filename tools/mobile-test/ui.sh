#!/usr/bin/env bash
# Dumps the current on-screen UI hierarchy as compact lines:
#   [n] * 'visible text' id=view_id bounds=[x1,y1][x2,y2]
# `*` marks clickable nodes. Usage: ui.sh [output-xml-path]
set -euo pipefail

SDK="${ANDROID_SDK_ROOT:-/opt/android-sdk}"
ADB="$SDK/platform-tools/adb"
OUT="${1:-/tmp/mobile-test-ui.xml}"

"$ADB" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
"$ADB" pull /sdcard/window_dump.xml "$OUT" >/dev/null

python3 - "$OUT" <<'PY'
import sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
i = 0
for n in root.iter('node'):
    text = (n.get('text') or '').strip()
    desc = (n.get('content-desc') or '').strip()
    rid = (n.get('resource-id') or '').split('/')[-1]
    label = text or desc
    if not label and not rid:
        continue
    mark = '*' if n.get('clickable') == 'true' else ' '
    print(f"[{i}] {mark} {label!r} id={rid} bounds={n.get('bounds') or ''}")
    i += 1
PY
