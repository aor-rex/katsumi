#!/usr/bin/env bash
# Taps the best on-screen node matching the given string (case-insensitive):
# exact text beats a substring, and a clickable node beats a plain label.
# Usage: tap.sh "Sign in"
set -euo pipefail

SDK="${ANDROID_SDK_ROOT:-/opt/android-sdk}"
ADB="$SDK/platform-tools/adb"
XML=/tmp/mobile-test-ui.xml
HERE="$(cd "$(dirname "$0")" && pwd)"

"$HERE/ui.sh" "$XML" >/dev/null

ADB="$ADB" python3 - "$XML" "$*" <<'PY'
import os, re, subprocess, sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
needle = sys.argv[2].lower()
adb = os.environ['ADB']
best = None  # (score, label, x, y)
for n in root.iter('node'):
    label = ((n.get('text') or '') + ' ' + (n.get('content-desc') or '')).strip()
    low = label.lower()
    if needle not in low:
        continue
    m = re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', n.get('bounds') or '')
    if not m:
        continue
    x1, y1, x2, y2 = map(int, m.groups())
    score = (2 if low == needle else 0) + (1 if n.get('clickable') == 'true' else 0)
    if best is None or score > best[0]:
        best = (score, label, (x1 + x2) // 2, (y1 + y2) // 2)
if best is None:
    print(f"no on-screen node matching {needle!r}", file=sys.stderr)
    sys.exit(1)
_, label, x, y = best
subprocess.run([adb, 'shell', 'input', 'tap', str(x), str(y)], check=True)
print(f"tapped {label!r} at {x},{y}")
PY
