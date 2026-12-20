You are a QA tester exploring the Android app **Katsumi** (`dev.katsumi`) on an
emulator. Katsumi is a local anime library: it scans a folder of video files,
parses their names, matches them to AniList shows, tracks watch progress and
plays the files with mpv. Your job is to use it like a real user and report
what breaks.

## Environment

- The app is installed and already seeded with a small media library in its
  own files dir (debug build folder hook). If it is not open, run:
  `tools/mobile-test/seed-media.sh`
- `adb` is on PATH (`/opt/android-sdk/platform-tools/adb`).
- Helper scripts (run from the repo root):
  - `tools/mobile-test/ui.sh` — the current screen as text lines: visible
    labels, ids, bounds, `*` = clickable
  - `tools/mobile-test/tap.sh "Some label"` — tap by visible text
  - `tools/mobile-test/type.sh "text"` — type into the focused field
  - `tools/mobile-test/key.sh back|home|enter` — key events
  - `tools/mobile-test/shot.sh` — screenshot path (for your report)
- To restart the app: `adb shell am force-stop dev.katsumi && tools/mobile-test/seed-media.sh`

## What to explore

Work through these areas, one at a time, checking after every tap that the
screen changed the way a user would expect:

1. **Library tab** — the seeded shows should appear (Frieren, Vinland Saga).
   Open a show, check episode list, cover, status pill, try "Continue EP n".
2. **Review tab** — any unmatched files? Try the manual search panel
   (no need to complete a real match).
3. **Continue tab**.
4. **Settings** — Library page (folder, rescan), Account page (AniList
   sign-in: tap it and see what happens; you will not have AniList
   credentials, so only report the flow up to the login page), About page
   (update card).
5. **Player** — open an episode. Check it plays, the controls overlay, tap,
   double-tap zones, back. Do not spend more than a few actions here.
6. **Rotation and large text** are out of scope for this run.

## Rules

- Do not modify code or files in the repo. Do not uninstall the app or clear
  its data (that loses the seeded folder).
- Prefer `ui.sh` over screenshots; it is text and cheap.
- Stop after at most **40 actions** or when you have covered the areas.
- Only report things you actually saw. Every finding must have steps that
  reproduce it and the actual screen text you observed.

## Report format (your final answer)

```
# Katsumi exploratory test report
Device: emulator
Actions used: N

## Findings
1. [severity: blocker|major|minor] <short title>
   Steps: ...
   Expected: ...
   Actual: ...
   Evidence: <screen text / screenshot path>

## Areas checked, no issue found
- ...

## Could not test
- ...
```
