# Wave 3 — real playback + player gestures (`feat/wave3-playback`)

Source of truth for behaviour: `docs/spec.md` (Player). QA gate plan:
`shared/katsumi-m3-qa/wave-3-4-gate-plan.md`. Mock reference: `mock/03-player.html`.

## fd spike (SAF file → mpv)

- This mpv build (`io.github.marlboro-advance:mpv-android:1.0.0`, `is.xyz.mpv.MPVLib`)
  has **no content-resolver bridge** of its own: `libplayer.so` only exposes the raw
  MPVLib JNI surface (`loadfile`, properties, surface attach).
- `libmpv.so` in the same AAR **does register the `fd://` protocol** (string verified in
  `libmpv.so` for arm64-v8a and x86_64). So the primary path is:
  `contentResolver.openFileDescriptor(uri, "r")` → `"fd://<fd>"`, with the
  `ParcelFileDescriptor` held open by `PlayerSourceResolver.ResolvedSource` until the
  player stops with it.
- Fallback (no descriptor / SecurityException): copy the stream into
  `cacheDir/player/<sha1-16>-<name>` and play that path.
- Debug `file://` URIs play the path directly.
- Not verified on a device in this environment (no emulator): the fd path is verified by
  unit test with a real `ParcelFileDescriptor` (Robolectric) and by the `libmpv.so`
  protocol string; Tolu's device row is the final proof.

## What shipped

- **Player** (`dev.katsumi.ui.PlayerActivity` + `dev.katsumi.player.MpvEngine`): opens the
  episode's scanned file in libmpv (`AndroidView` SurfaceView, `vo=gpu`, `hwdec=mediacodec`,
  `keep-open=yes`), `PlayerScreen` overlay per mock/03 (back + show title + `EP n · episode
  title`, slider, times, `−10s` / play-pause / `+10s` / `CC`).
- **Resume per episode** (`PlayerController.open`): reads `progress` for `(mediaId, episode)`;
  watched episodes restart at 0; an unwatched episode stored in the last 5%
  (`>= 0.95 × duration`) also restarts at 0; otherwise starts at the stored position
  (mpv `start` option + exact `seek` on `MPV_EVENT_FILE_LOADED`).
- **Progress → Room + outbox** (`RoomPlaybackStore`, `PlaybackPolicy`): every persisted
  tick writes `progress` and one `outbox` row keyed by `(mediaId, episode)` (REPLACE =
  last-write-wins). Tick writes are throttled to 5 s; a newly reached 85% mark, a pause,
  a seek, end-of-file and backgrounding write immediately.
  - `outbox.progress` = AniList completed-episodes: in progress in episode N → `N−1`;
    watched → `N`.
  - `outbox.status` = `COMPLETED` only when the watched episode is the last one
    (`show.episodes` known and `episode >= episodes`), else `CURRENT`.
- **Auto-mark watched at 85%**: `PlaybackPolicy.isWatched(position, duration)` is true at
  `>= 0.85` (84.9% is not watched; 85.0% is). `watched` stays true once crossed (seeking
  back does not un-watch); re-crossing does not create a second outbox row (unique key).
- **Gestures** (`PlayerGestures` + `PlayerController`):
  - tap → toggle controls overlay;
  - double-tap: left third −10 s, right third +10 s, middle third nothing; targets clamp to
    `[0, duration]`;
  - vertical swipe: left half of the screen = brightness, right half = volume, both clamp
    0..1 (applied as a dim overlay and mpv `brightness`/`volume`);
  - hold (system long-press timeout, `ViewConfiguration.longPressTimeoutMillis`, typically ~500 ms) → speed 2.0 (`holdSpeedActive`), release restores the prior speed;
    `release()` resets the hold state to 1.0.
- **Lifecycle**: audio focus (`AUDIOFOCUS_GAIN`, movie attributes; loss/transient loss
  pauses), pause on background (`onStop` → `onBackground()` pauses + persists immediately),
  media notification (play/pause, −10 s, +10 s; `POST_NOTIFICATIONS` declared/requested),
  external subtitles selectable via the system document picker → `sub-add` on the running
  file.
- **Library wiring**: Show detail `Continue EP n` and episode rows start the player for the
  mapped file (snackbar when an episode has no file); Continue tab card starts the
  in-progress episode (Continue row now carries `fileUri`).

## New dependencies / permissions

- No new Gradle dependencies (mpv-android, Room, Compose were already present).
- Manifest: `POST_NOTIFICATIONS` permission added. PlayerActivity unchanged (still
  non-exported).

## Test map (Wave 3 gate rows)

| Gate item | Tests |
|---|---|
| Resume read/write per episode | `PlayerControllerTest.W3R1_openResumesFromStoredPositionPerEpisode`, `RoomPlaybackStoreTest.W3D1_progressAndOutboxRoundTrip`; near-end rule: `W3R2_openRestartsWhenWatchedOrNearTheEnd`, `W3S2_progressPolicyBoundaries` |
| Progress → Room + Outbox row | `PlayerControllerTest.W3P1_tickWritesProgressAndOutboxRow`, `W3P3_tickWritesAreThrottledToTheWriteInterval`, `W3B1_backgroundPausesAndPersistsImmediately`, `W3B2_pauseToggleAndEndedReplay`; Room: `RoomPlaybackStoreTest.W3D1`, `W3D4_watchedFlagRoundTrips` |
| Auto-mark watched at 85% (84.9% / 85.0%, re-cross no duplicate) | `PlayerControllerTest.W3P2_autoMarkWatchedBoundaryExactlyAt85Percent`, `W3P5_tickClampsAndEngineEndMarksWatchedAtDuration`, `RoomPlaybackStoreTest.W3D2_outboxIdempotentByMediaIdEpisodeLastWriteWins`; `W3S2_progressPolicyBoundaries` |
| Outbox enqueue/dedupe on (mediaId, episode), last-write-wins, COMPLETED | `RoomPlaybackStoreTest.W3D2_outboxIdempotentByMediaIdEpisodeLastWriteWins`, `W3D4_watchedFlagRoundTrips`; `PlayerControllerTest.W3P4_watchedLastEpisodeWritesCompletedStatus` |
| Double-tap zones ±10 s, clamp 0/duration, middle nothing | `PlayerControllerTest.W3G1_doubleTapZonesJumpTenSecondsAndClamp`, `W3B3_seekByClampsToZeroAndDuration` |
| Hold for 2x: speed 2 while holding, release restores, reset on dispose | `PlayerControllerTest.W3G2_holdFor2xSetsSpeedAndReleaseRestoresPriorSpeed`, `W3G3_holdStateResetsOnRelease` |
| Swipe brightness/volume (zones, clamp) | `PlayerControllerTest.W3G4_swipeBrightnessVolumeClampedAndRoutedByScreenHalf` |
| Tap toggles UI | `PlayerControllerTest.W3G5_tapTogglesControls` |
| External subtitles | `PlayerControllerTest.W3S1_externalSubtitleAddedAndLabelled` |
| SAF file → mpv source (fd:// / copy fallback / file path) | `PlayerSourceResolverTest.W3F1_contentUriResolvesToFdProtocolAndKeepsDescriptorOpen`, `W3F2_fallsBackToLocalCopyWhenNoDescriptorIsAvailable`, `W3F3_openDescriptorFailureFallsBackToLocalCopy`, `W3F4_fileUriPlaysThePathDirectly` |
| Continue row carries file uri (library tap → player) | `RoomPlaybackStoreTest.W3D5_continueRowCarriesFileUri` |
| Wave 2 non-blocking notes closed | `Wave2NotesTest.W2N1_pickedMovieCandidateInReviewQueuePinsEpisodeOne`, `W2N2_malformedCandidatesJsonDecodesToEmptyList` |
| Build / parser gate | `:app:assembleDebug`, `parserEval` 71/71 `RESULT: PASS` on the head |

Device row (Tolu): real SAF playback, resume, gestures, notification, back — not run in this
environment; no emulator here.
