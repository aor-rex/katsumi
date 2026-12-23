# Katsumi

Local-first anime library for Android. Point it at any folder of video files:
Katsumi parses the filenames, matches them to AniList shows, tracks what you
have watched and plays the files with libmpv. Your progress syncs to AniList
when online, and the app updates itself from GitHub Releases.

No streaming sources, no torrents, no accounts besides AniList. Local files
only.

**Website:** https://aor-rex.github.io/katsumi/ · **Download:** [GitHub Releases](https://github.com/aor-rex/katsumi/releases)

## Screenshots

| Library | Show detail | Review queue |
|---|---|---|
| ![Library](docs/images/library.png) | ![Show detail](docs/images/show-detail.png) | ![Review queue](docs/images/review.png) |

| Player | Settings |
|---|---|
| ![Player](docs/images/player.png) | ![Settings](docs/images/settings.png) |

## Features

- **Scan any folder** through the system folder picker (SAF), recursively.
  Supported extensions: `mkv`, `mp4`, `webm`, `avi`, `m4v`.
- **Smart parsing**: Parsium (vendored, MIT) on QuickJS reads title, season,
  episode, resolution and release group, with folder-name fallbacks
  (`Season 2/`, bare `01.mkv`).
- **AniList matching**: unambiguous search hits match automatically; the rest
  go to a review queue where you pick the right show. Your pick becomes a
  permanent filename-pattern override, so the same files match on every
  rescan.
- **Absolute numbering**: episode numbers that run across a franchise are
  normalised onto the right sequel/prequel entry.
- **Library, show pages and Continue**: covers, episode progress, per-episode
  titles, banners and synopses (Kitsu fills the episode synopsis AniList does
  not have), up-next and resume markers.
- **Player**: libmpv, resume per episode, auto-mark watched at 85 %, tap to
  toggle controls, double-tap ±10 s, swipe brightness/volume, hold for 2×,
  audio focus, media notification, external subtitles.
- **AniList sync**: OAuth via Custom Tabs, an on-device outbox that drains in
  the background (WorkManager, exponential backoff, 90 req/min throttle),
  two-way newest-change-wins sync with server-clock correction.
- **Self-update**: checks GitHub Releases, verifies the APK is signed with the
  release certificate, installs through the system installer.
- **Local-only library switch** (Settings → Library): turns off every
  AniList/Kitsu call — matching, sync, details, search. Scans, playback,
  progress and saved overrides keep working on the device.

## Install

Download the latest APK from
[GitHub Releases](https://github.com/aor-rex/katsumi/releases) and open it on
your phone (Android 8.0+; allow installing from the app you download with).

Alpha releases are marked as pre-releases: the in-app updater only offers them
when **Settings → About → Include pre-releases** is on.

If an older Katsumi signed with another key is installed, Android refuses the
update: uninstall it first (that deletes the app's library data).

## Build from source

Requirements: JDK 17 and the Android SDK (compileSdk 36).

```bash
./gradlew :app:assembleDebug          # debug APK -> app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest      # 239 JVM unit tests (Room via Robolectric)
./gradlew -p parser-eval parserEval   # parser gate: 71-row corpus + fuzz probes
```

There is no `local.properties` in the repository: Gradle finds the SDK through
`ANDROID_HOME` / `ANDROID_SDK_ROOT` or your own `local.properties`.

On-device tests (needs an emulator or a phone with USB debugging):

```bash
./gradlew :app:connectedDebugAndroidTest   # real AndroidKeyStore token round-trip
```

## Testing on an emulator

`tools/mobile-test/` boots a headless emulator, seeds a small library and lets
a free opencode model explore the app and write a bug report:

```bash
tools/mobile-test/emulator.sh create   # once: creates the AVD
tools/mobile-test/run-agent.sh         # emulator + install + seed + agent
```

See [tools/mobile-test/README.md](tools/mobile-test/README.md) for the helper
scripts (UI dump, tap-by-text, screenshots).

## Project layout

| Path | What |
|---|---|
| `app/` | the Android app (Compose UI, Room, AniList, player, updater) |
| `parser-core/` | Parsium wrapper + vendored JS bundle (MIT, see `third_party/parsium/`) |
| `parser-eval/` | standalone JVM parser evaluation gate |
| `tools/mobile-test/` | emulator + opencode test harness |
| `docs/` | spec, per-wave design notes and the player-settings draft |
| `mock/` | design mockups |
| `RELEASE-RUNBOOK.md` | CI, signing and release process |

## Credits

Parsium by NepiRaw (MIT). mpv-android (mpv/libmpv, LGPL/GPL). AniList for the
metadata API. Kitsu for episode synopses.
