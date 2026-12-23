# Changelog

Newest first. Sections are headed by the release tag (`## v<version>`); the
release workflow copies the matching section into the GitHub release notes and
the app shows it once after an update. `app/src/main/assets/changelog.md` is the
app's copy of this file — keep the two in sync.

## v0.3.0-alpha

- In-app update download no longer hangs at 0 % (streaming download + timeouts).
- Local-only library switch: no AniList or Kitsu calls; scans, playback, progress and saved overrides keep working.
- Appearance settings: theme (system/light/dark), Material You colours, AMOLED black.
- Playback settings: controls auto-hide, double-tap seek step, hold-for-2× on/off.
- Subtitle settings: font size, position and background style.
- Statistics page: shows, episodes watched, episodes in progress, time watched.
- Watched toggle on every episode row (syncs the change to AniList).
- Material You colours, edge-to-edge layout and a two-column library grid.
- "What's new" dialog after an update, and a What's new entry in About.

## v0.2.0-alpha

- Absolute episode numbers are normalised against AniList sequel/prequel relations.
- Library: search behind an icon, drag down to refresh, two large covers per row.
- Episode rows show the AniList episode title and banner, plus Kitsu episode synopses (Room v4 and v5 migrations).
- Episode metadata is preserved across rescans, list seeds and manual matches.
- Player settings draft and a README with screenshots.

## v0.1.1-alpha

- Fixed the crash on the first scan (a regex flag the bundled QuickJS does not support).
- Fixed scans being silently dropped when a setting changed mid-scan.
- AniList sign-in works on real phones (AndroidKeyStore IV fix), with a device test.
- Hardened storage/sync failures, OAuth redirect handling and background sync.
- Singular counts ("1 show", "1 file").
- Mobile test harness (emulator + opencode agent).

## v0.1.0-alpha

- First alpha: folder scanning, Parsium parsing, AniList matching and review queue, library and show pages, mpv player with gestures, AniList OAuth + outbox sync, self-update.
