# Wave 4 — AniList OAuth, outbox sync, self-update (`feat/wave4-anilist-sync-update`)

Source of truth for behaviour: `docs/spec.md` (Sync, Self-update). QA gate plan:
`shared/katsumi-m3-qa/wave-3-4-gate-plan.md`.

## What shipped

- **AniList OAuth via Custom Tabs** (`AniListOAuth`, `LibraryViewModel.handleOAuthRedirect`,
  Settings → Account):
  - authorize URL `https://anilist.co/api/v2/oauth/authorize?client_id=60427&response_type=token`
    (implicit grant, public client — no secret in the app);
  - redirect `katsumi://oauth/anilist#access_token=…&expires_in=…` handled by MainActivity's
    View intent-filter (`katsumi://oauth/anilist`) and `onNewIntent`;
  - token + expiry stored in DataStore (`SettingsRepository`); the token value is encrypted at rest
    with AES-256-GCM under an AndroidKeyStore key (`TokenCipher`, `AesGcmTokenCipher`,
    `AniListTokenCipher`; stored as `enc:v1:<base64(iv||ciphertext)>`) — plaintext is never written.
    A plaintext token left by an older build still reads through (the reader accepts unprefixed
    values) and is rewritten encrypted in place on app open and before the drain
    (`SettingsRepository.migrateLegacyAniListToken`), so nobody is signed out. Sign-out clears
    everything.
- **First login pulls the list and seeds match state** (`AniListClient.viewer`,
  `AniListClient.mediaList`, `AniListSeeder`): one show row per list entry
  (title/cover/colour/format/episodes/year), episode rows 1..total, watched progress rows
  1..progress. Local progress wins (an episode with watched or position > 0 is untouched).
  Re-seeding is idempotent; duplicate mediaIds and entries without media are skipped.
  Settings → Account shows "Synced N shows"; `Sync now` re-pulls and kicks the outbox.
- **Outbox drain via WorkManager** (`OutboxSyncer`, `OutboxDrainWorker`, `OutboxScheduler`):
  - network constraint (`NetworkType.CONNECTED`), 15-minute unique periodic work + a
    one-time kick (KEEP, so kicks never stack), exponential backoff with 30 s base;
  - the kick fires after each playback progress write: `PlayerActivity` wraps the
    store in `KickingPlaybackStore`, which calls `OutboxScheduler.kick` once per
    successful `saveProgress` (the controller already throttles writes to 5 s);
    app open and `Sync now` kick as well;
  - `SaveMediaListEntry(mediaId, progress, status)` per outbox row; idempotent by
    `(mediaId, episode)` (row unique key; the mutation itself is idempotent) and
    last-write-wins (a newer progress write REPLACE-s the pending row before it is sent);
  - on failure the row's `attempts` increments and the drain stops for that run
    (`Result.retry()`), so there is never more than one request per row per drain;
  - rows at `MAX_ATTEMPTS = 8` are skipped until a fresh progress write resets attempts;
  - rows with `progress <= 0` (in-progress episode 1 reports 0 completed episodes) are
    dropped silently without an API call, so starting episode 1 never rolls back or
    removes an existing AniList entry;
  - signed out or offline: no crash, rows kept, no user-visible error.
  - Backoff schedule (seconds): 30, 60, 120, 240, 480, 960, 1920, 3840, capped 6 h.
- **Self-update** (`UpdateChecker`, `UpdateDownloader`, `UpdateController`, `UpdateInstaller`,
  `UpdateCheckWorker`, `UpdateScheduler`):
  - checks `https://api.github.com/repos/aor-rex/katsumi/releases/latest`; with the
    pre-release opt-in (Settings → About switch) reads `releases?per_page=10`;
  - compares `tagName` vs `VERSION_NAME` with `UpdateVersion` (`v` prefix, numeric
    `0.10 > 0.9`, pre-release older than release, build metadata ignored, malformed safe);
  - About shows an update card with release notes + "Download & install" (progress), then
    "Install update" via FileProvider URI + `ACTION_VIEW` APK mime; opens the
    unknown-sources settings screen when `REQUEST_INSTALL_PACKAGES` is not granted;
  - fingerprint gate (`ApkSignature.kt`: `ApkSigner`, `PackageManagerApkSigner`, `UpdateSignatureGate`):
    after download and again in `UpdateInstaller.install` before any installer intent, the
    APK's signer certificates are read with `PackageManager` and every cert SHA-256 must equal
    the release certificate `a2978368b47c6300154f267ba62731004a7386abe97f34857adc3e51355210a1`
    (`CN=Katsumi, OU=Release, O=aor-rex`, printed by the release workflow's
    `apksigner verify --print-certs`). Wrong key, unsigned or unreadable → the file is
    deleted, the update state stays Idle, no installer/settings intent starts, silent;
  - silent on failure: network/HTTP/parse errors and missing APK asset → no card/error;
  - daily WorkManager check (24 h, network constraint) stores an available update for the
    card; launch check is silent.
- **Room MIGRATION_1_2 test** (Wave 2 residual): `MigrationTest` builds a real v1 database
  file with the v1 DDL + rows, opens Room v2 with `MIGRATION_1_2`, checks every row survives,
  new columns are writable, schema validation + identity hash work on reopen, and FK cascade
  still holds.
- **Manifest**: `INTERNET`, `REQUEST_INSTALL_PACKAGES`, `FileProvider` (`dev.katsumi.fileprovider`,
  `res/xml/file_paths.xml` → `cache-path updates/`), MainActivity `katsumi://oauth/anilist`
  intent-filter.

## New dependencies

- `implementation androidx.browser:browser:1.8.0` — Custom Tabs for OAuth.
- `implementation androidx.work:work-runtime-ktx:2.10.0` — outbox drain + daily update check.
- No new Gradle plugins. `res/xml/file_paths.xml` added.

## Test map (Wave 4 gate rows)

| Gate item | Tests |
|---|---|
| Outbox drain idempotent by mediaId+episode, last-write-wins | `OutboxSyncerTest.W4S1_drainsEachRowAndDeletesIt`, `W4S2_deliveringTheSameEntryTwiceAppliesOnce`, `W4S5_lastWriteWinsNewerProgressReplacesPendingRowAndResetsAttempts` |
| Exponential backoff schedule on virtual time, no request storm | `OutboxSyncerTest.W4S3_failureStopsTheRunAndBackoffGrowsOnVirtualTime`, `W4S8_backoffScheduleIsExponentialAndCapped`, `W4S4_rowsAtMaxAttemptsAreSkippedButOtherRowsDrain` |
| Silent offline / signed out | `OutboxSyncerTest.W4S6_signedOutLeavesRowsUntouchedAndMakesNoCalls`, `W4S7_networkFailureIsSilentAndKeepsTheRow` |
| 90 req/min throttle still in force | `AniListSyncClientTest.W4A4_saveEntryRespectsTheThrottle` (+ Wave 1 `ThrottleTest` B1–B5, `AniListClientTest.B5`) |
| OAuth URL + redirect parsing + session expiry | `AniListOAuthTest.W4O1`–`W4O4` |
| Token encrypted at rest; legacy plaintext migrated without sign-out | `TokenEncryptionTest.W4E1`–`W4E5` |
| Authenticated viewer/list/save GraphQL + bearer header | `AniListSyncClientTest.W4A1`–`W4A3` |
| First login pulls list and seeds match state (local wins, idempotent) | `AniListSeederTest.W4L1`–`W4L4` |
| Version compare (v prefix, pre-release, numeric 0.10 > 0.9, equal/higher/lower, malformed) | `VersionCompareTest.W4V1`–`W4V3` |
| Update check: latest vs pre-release opt-in, asset pick, silent on failure | `UpdateCheckerTest.W4U1`–`W4U5`; download: `UpdateDownloaderTest.W4U6`–`W4U7`; state: `UpdateControllerTest.W4C1`–`W4C4` |
| Update APK fingerprint gate (release cert only, mismatch silent) | `UpdateFingerprintTest.W4F1`–`W4F7` |
| Room MIGRATION_1_2 test (carried residual) | `MigrationTest.W4M1_migratesV1ToV2PreservingAllRowsAndEnablingNewColumns`, `W4M2_migratedDatabaseKeepsForeignKeyCascade` |
| Build / parser gate / prior suites | `:app:assembleDebug`, `parserEval` 71/71, Wave 1 + Wave 2 suites unchanged |

## Not done / risks

- Custom Tabs, the real AniList OAuth round-trip, WorkManager scheduling and the APK
  install intent are wired but not exercised on a device/emulator here (no emulator).
- Downloader/HTTP paths are tested against a mocked engine; no live GitHub/AniList calls in tests.
- The fingerprint gate is unit-tested with fake signers plus a Robolectric installer-refusal test;
  reading real APK signers through `PackageManagerApkSigner` needs a device/emulator.
