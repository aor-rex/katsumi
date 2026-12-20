# Parser evaluation gate (Milestone 3)

The scanner pipeline parse — Parsium (vendored JS) + Katsumi's Kotlin wrapper —
is exercised headlessly over a committed corpus of real anime filenames.
Every row asserts the five fields the app emits: `title`, `season`, `episode`,
`resolution`, `group`.

## Run it

Requirements: **JDK 17 only**. No Android SDK / `ANDROID_HOME`, no emulator, no
device, no network at run time. Run from the **repository root**:

```bash
./gradlew -p parser-eval parserEval --no-daemon
```

- Default corpus: `parser-eval/corpus.tsv` (committed, 71 rows).
- Alternate corpus: `./gradlew -p parser-eval parserEval -Pcorpus=<path> --no-daemon`.
  A relative `<path>` is resolved from the current working directory, i.e. the
  repository root when you run the command above (absolute paths also work).
- Exit code: `0` iff every strict row passes and all robustness checks pass;
  `1` on any failing row / robustness failure; `2` on a missing or malformed
  corpus. Gradle turns a non-zero exit into a failed task / red CI step.
- First run downloads Gradle plugins and the JS engine (build time only). After
  one online build the same command passes with `--offline`; the evaluator
  itself makes no network calls.

The gate lives in `parser-eval/` as a standalone pure-JVM Gradle build (Kotlin
JVM plugin + GraalJS; **no Android Gradle Plugin** on this path). It compiles
the shared parser wrapper straight from `parser-core/src/main/kotlin`, so the
gate exercises the same Kotlin code the Android app ships (not a test stub).

## Corpus format

UTF-8 TSV, header row, tab-separated, six required columns plus one optional:

```
path	title	season	episode	resolution	group	[mode]
```

- `path` — relative to the scan root, POSIX `/` separators. Stored and parsed
  **verbatim** (leading/trailing spaces are significant; the scan-root folder
  name is part of the path when the corpus includes it).
- `title` — expected cleaned title, exact case-sensitive match (this includes
  pinned Parsium's own punctuation normalisation).
- `season`, `episode` — 1-based integers, always present.
- `resolution`, `group` — empty field = `null` (absent).
- `mode` — optional 7th column: `strict` (default) or `review`. `review` rows
  are logged as `REVIEW` and never counted as failures (used for deliberately
  unasserted/ambiguous names).

Blank lines and `#`-less header rows are skipped; a non-header line with fewer
than six columns is a corpus error (exit 2).

## Output

One line per row with the parsed fields and the expected fields:

```
PASS   [SubsPlease] Frieren - 07 [1080p].mkv | parsed: title=Frieren season=1 episode=7 resolution=1080p group=SubsPlease | expected: title=Frieren season=1 episode=7 resolution=1080p group=SubsPlease
FAIL   Show - 99.mkv | parsed: ... | expected: ...
       mismatch: episode parsed=99 expected=98
REVIEW Anime/Show/S02/01.mkv | parsed: ... | expected: ...
```

`-` stands for `null` in `resolution` and `group`.

Then robustness checks (deterministic truncation fuzz of every path prefix,
empty string, whitespace-only, plain 10 KB string, structured 10 KB string;
each input is parsed twice to check determinism) and the summary:

```
Robustness: PASS (prefix fuzz, empty, whitespace, 10 KB; no throws, deterministic)
Summary: 71/71 passed, 0 failed, 0 review
RESULT: PASS
```

The evaluator exits non-zero on any failing row or robustness failure, so the
CI `parser-gate` job in `.github/workflows/build.yml` goes red on failure.

## Pinned parser

- Upstream: **Parsium (parsium-media) 1.1.1**, MIT —
  `NepiRaw/Parsium`, source commit `4f5250a3f623ee96b83186c677c161573a7d23d6`.
- Vendored file: `parser-core/src/main/resources/dev/katsumi/parser/parsium.js`
  (upstream `demo/parsium.browser.js`, with the trailing ESM `export{...};`
  rewritten to `globalThis.Parsium={...};` and one QuickJS-compatibility
  change: the season/episode range matcher is built with `"gi"` instead of
  `"gdi"` because the Android QuickJS is older than the `d` flag; the only use
  of the indices already falls back when they are absent). Provenance,
  transforms and the committed SHA-256 are in `third_party/parsium/`
  (LICENSE + README + SHA256SUMS); the license is also embedded next to the
  resource as `PARSIUM-LICENSE.txt`.
- JS engine: the Android app embeds QuickJS via
  `app.cash.quickjs:quickjs-android:0.9.2`. The JVM evaluator uses
  `org.graalvm.js:js-language:23.1.2` (pure JVM, x86_64 and aarch64) because
  `quickjs-jvm:0.9.2` ships x86_64 native libraries only and cannot run on
  aarch64 machines; both run the same unmodified Parsium bundle through the
  same Kotlin wrapper (`parser-core`).

## What the pipeline parses

Input is **filename + folder path only**. No media contents, container headers
or metadata are read, so 0-byte dummy files parse identically to real videos.

The wrapper in `parser-core/src/main/kotlin/dev/katsumi/parser/Parsium.kt`
applies Katsumi's rules on top of raw Parsium:

- Filename-derived title wins when it yields a non-empty title.
- Parent-folder title fallback when the filename yields no usable title
  (empty, punctuation-only, digits-only). Nearest non-season ancestor folder,
  walking up to and including the scan-root folder name; a folder ending in a
  video extension (`Frieren.mkv/`) has the extension stripped. Season-marker
  folders (`Season <n>`, case-insensitive, optional zero-pad) are skipped.
- Digits-only filename stem (`03.mkv`, `123456.mkv`): the number is the
  episode and the title comes from the folder.
- Season: filename wins; otherwise nearest `Season <n>` folder; otherwise 1.
- Episode: first episode Parsium finds (ranges `1101-1102` / `S01E01E02` take
  the first; `05v2` and `05.5` take 5); otherwise the digits-only stem;
  otherwise 1 (movies and episode-less names are S1E1).
- Resolution lowercased; release group without brackets, with unbalanced
  nested brackets balanced (`[Group [Nested]]` -> `Group [Nested]`).
- Malformed input never throws; the path is never trimmed.
- Video extensions are the five in `docs/spec.md`: `mkv`, `mp4`, `webm`, `avi`,
  `m4v`. `Scanner.kt` ignores everything else (`.mov`, `.ts` included).

## Android app integration

`Scanner.kt` now runs every video file through `Parsium.parsePath(...)` and
stores the result on `MediaFile.parsed` (`title`, `season`, `episode`,
`resolution`, `group`). The Library list shows the parsed summary. QuickJS is
created per scan and closed afterwards.

### Logcat contract (debug builds)

Debug builds (`FLAG_DEBUGGABLE`) log one line per scanned video file:

- Tag: `KatsumiParse`
- Line: `<path> -> title=<title> season=<season> episode=<episode> resolution=<res> group=<group>`
  where `resolution`/`group` print `-` when absent, and `<path>` is the path
  relative to the picked folder, including the picked folder name as the first
  segment (e.g. `Anime/Show/Season 2/01.mkv`).

```
adb logcat -s KatsumiParse:D
```

Release builds do not log parse results.

### Debug-only seed hook (no SAF picker needed)

Only active in debuggable builds; lets adb/CI scan a filesystem tree directly:

```bash
# seed a persisted folder path and scan it (replaces the SAF-picked folder while set)
adb shell am start -n dev.katsumi/.MainActivity --es dev.katsumi.extra.FOLDER /sdcard/Download/Anime

# re-run the current scan (works for the seeded path or the SAF folder)
adb shell am broadcast -a dev.katsumi.RESCAN -p dev.katsumi
```

The seeded path is stored in DataStore (`debug_folder_path`); clearing app data
returns to the normal SAF folder. The seed is ignored in release builds. The
raw filesystem scan reads directory listings with `java.io.File` (the app needs
read access to that path, e.g. `/sdcard/Download/...` on a debug build with
`adb shell` pushed files).

## CI

`.github/workflows/build.yml` (landed with this work from DevOps) runs on push
to `main` and on `pull_request`:

- `parser-gate` job: JDK 17, runs
  `./gradlew -p parser-eval parserEval --no-daemon`, fails on non-zero exit,
  uploads `parser-gate.log`.
- `build` job: unchanged `assembleDebug` APK build (now via `./gradlew`).

`.github/workflows/release.yml` is the DevOps release draft (tag `v*` /
dispatch -> signed APK -> **draft** GitHub Release only; publishing stays
manual). Neither workflow publishes anything automatically.
