# Wave 1 data core (`feat/data-core`)

Source of truth for behaviour: `docs/spec.md`. QA gate: `shared/katsumi-m3-qa/wave-gates.md` (Wave 1 rows A1–A9, B1–B5, C1–C8, D1).

## Parser engine decision (D1)

- **QuickJS** (spec line 17), not GraalJS. The M3 evaluation spike used GraalJS on the JVM oracle; the app embeds QuickJS through `app.cash.quickjs:quickjs-android:0.9.2` (`libquickjs.so` ships in the APK).
- `Scanner` opens one `QuickJs` instance per scan, builds `Parsium { script -> qjs.evaluate(script) }` and calls `parsePath` per video file (`mkv`, `mp4`, `webm`, `avi`, `m4v`). Parser-core is wired into the app `Scanner`; parsed `title / season / episode / resolution / group` are the matcher input.
- Parser gate (`./gradlew -p parser-eval parserEval --no-daemon`) stays 71/71 `RESULT: PASS` on this branch (Wave 0 rebase `8ef37b0`).

## Matcher rule (A1–A4, A7)

`Matcher(threshold = 0.85, margin = 0.05)`:

1. Score every AniList candidate: best similarity across `userPreferred / romaji / english / native` titles.
   - Normalised equality → `1.0`; one title contains the other → `0.8 + 0.2 * shorter/longer`; otherwise token overlap `0.8 * common / max(tokens)`.
2. **Auto-match** only when the top candidate scores `>= 0.85`, every other candidate scores `< 0.85`, and the top leads the runner-up by `>= 0.05`. Movies (`format == MOVIE`) pin the episode to `1`; TV keeps the parsed episode.
3. Otherwise → `Review`:
   - `NO_RESULTS` — zero candidates.
   - `AMBIGUOUS` — tie, runner-up at/above threshold, inside the margin, or top below threshold. Carries every candidate as `ScoredCandidate(media, score)` with `matchPercent` (0–100).
   - `SEARCH_FAILED` — tracker returned a sealed `AniListError` (`Network`, `Http`, `RateLimited`, `GraphQl`, `Parse`). No crash; the file is still written to `file_mappings` with `mediaId = null` (pending), never dropped.

## Override rule (A5, A6, A9)

- An override is stored in `match_overrides` as `pattern -> mediaId`, where `pattern = OverridePatterns.fromFileName(fileName)`:
  1. drop the extension;
  2. drop every bracketed group `[...]` and `(...)` (fansub group, resolution, checksum);
  3. lowercase, collapse every run of non-letter/non-digit characters to one space, trim;
  4. drop standalone release tags (`480p 576p 720p 1080p 1440p 2160p 4k 8k x264 x265 h264 h265 hevc avc av1 vp9 aac ac3 flac opus dts 10bit 8bit hdr hdr10 webrip webdl web bluray bdrip dvdrip hdtv remux`).
- So `[G] Show - 01 [1080p].mkv`, `Show - 01.mkv`, `SHOW_01.mp4` and `[Group] Show 01 (720p x264).mkv` all give `show 01`.
- `MatchResolver` checks the override **before** any AniList call (a hit makes zero tracker requests) and on **every** rescan. The override always wins over AniList results.
- Rescanning the same URI re-imports through `ScanImporter`: `file_mappings.fileUri` is unique so the mapping is replaced, and `shows.mediaId` / `episodes (mediaId, number)` upserts are idempotent — no duplicate rows.

## AniList client + throttle (B1–B5)

- Ktor (`ktor-client-okhttp`) GraphQL POST to `https://graphql.anilist.co`, query `Page(perPage) { media(search, type: ANIME) { id title { romaji english native userPreferred } format episodes coverImage { large color } } }`.
- `Throttle(limit = 90, windowMs = 60_000)` sliding window, injectable `clock`/`sleeper`. All requests — including ones that return errors — pass through `acquire()` first and count against the budget. Cancelling a waiting caller does not record a stamp, so the limiter is not wedged.
- Errors map to sealed `AniListError`: 429 → `RateLimited(retryAfterSeconds)`, other non-2xx → `Http(code)`, GraphQL `errors` → `GraphQl`, transport failure → `Network`, bad JSON → `Parse`.

## Room schema (C1–C8)

Database `katsumi.db` v1, `exportSchema = false`.

| Entity | Key | Notes |
|---|---|---|
| `ShowEntity` (`shows`) | `mediaId` | AniList media id; upsert is idempotent. |
| `EpisodeEntity` (`episodes`) | `(mediaId, number)` | `mediaId` is the show id. Ordered by `number`. FK to `shows`, **`onDelete = CASCADE`** (deleting a show deletes its episodes; an episode without its show is rejected). |
| `FileMappingEntity` (`file_mappings`) | `id` + **unique `fileUri`** | Always written, pending (`mediaId = null`) when unmatched. Re-import replaces; `rematch` updates in place. |
| `MatchOverrideEntity` (`match_overrides`) | `id` + **unique `pattern`** | Normalised key above; same key replaces. |
| `ProgressEntity` (`progress`) | `(mediaId, episode)` | `positionMs`, `durationMs`, `watched` flag; upsert overwrites. |
| `OutboxEntity` (`outbox`) | `id` + **unique `(mediaId, episode)`** | Insert replaces (last write wins); row deleted after drain. |

DAO round-trip tests run on in-memory Room under Robolectric SDK 33 — no emulator.

## Test dependencies added to `:app` (Wave 1)

`testImplementation`: `junit:4.13.2`, `kotlinx-coroutines-test:1.10.2`, `ktor-client-mock:3.3.3`, `room-testing:2.8.5` (transitive Room test artifact), `robolectric:4.18.1`, `androidx.test:core:1.6.1`.
`implementation`: `room-runtime`, `room-ktx:2.8.5`, `ktor-client-core`, `ktor-client-okhttp`, `kotlinx-serialization-json:1.9.0`; `ksp`: `room-compiler:2.8.5`. Plugins added in this branch: `kotlin-serialization` (org.jetbrains.kotlin.plugin.serialization, for `@Serializable` AniList DTOs) and `ksp` (com.google.devtools.ksp 2.2.21-2.0.5, for the Room compiler); both applied in `:app` and declared `apply false` at the root.

## Test map (QA rows)

| Row | Test |
|---|---|
| A1 | `MatcherTest.A1_unambiguousSingleHitAutoMatches`, `A1_exactTitleMatchScoresOne` |
| A2 | `MatcherTest.A2_tieGoesToReviewWithBothCandidatesAndPercent` |
| A3 | `MatcherTest.A3_closeRunnerUpInsideMarginGoesToReview`, `A3_runnerUpAboveThresholdIsAmbiguousEvenWithWideGap` |
| A4 | `MatcherTest.A4_zeroResultsGoesToReviewNoResults`, `A4_belowThresholdGoesToReview`, `DaoRoundTripTest.A4_unmatchedFileStaysPendingInMappings` |
| A5 | `MatchResolverTest.A5_overrideHitAppliesBeforeAniListWithZeroTrackerCalls`, `DaoRoundTripTest.A5_overrideHitWinsBeforeAniListAndPersistsAcrossRescans` |
| A6 | `MatcherTest.A6_overridePatternNormalisesCaseSeparatorsGroupAndResolution`, `MatchResolverTest.A6_overrideVariantsShareOneKeyAndAllHit` |
| A7 | `MatcherTest.A7_moviePinsEpisodeOne`, `A7_tvKeepsParsedEpisode` |
| A8 | `MatchResolverTest.A8_trackerFailuresMapToReviewSearchFailedWithoutCrash` + `AniListClientTest` error mapping (`maps429…`, `maps500…`, `mapsGraphQlErrors`, `mapsMalformedBodyToParseError`) |
| A9 | `DaoRoundTripTest.A9_rescanReappliesOverrideWithoutDuplicateRows` |
| B1 | `ThrottleTest.B1_allows90RequestsInWindowWithoutWaiting` |
| B2 | `ThrottleTest.B2_request91WaitsForTheWindow`, `B2_smallLimitWindowSlidesWithVirtualTime` |
| B3 | `ThrottleTest.B3_270RequestsTakeAtLeastTwoMinutesAndNeverExceed90PerWindow`, `B3_sustainedThousandRequestsRespectCeiling` |
| B4 | `ThrottleTest.B4_parallelCallersRespectCapAndAllComplete` |
| B5 | `ThrottleTest.B5_cancellationDoesNotWedgeTheLimiter`, `AniListClientTest.B5_errorResponsesStillCountAgainstTheThrottleBudget` |
| C1 | `DaoRoundTripTest.C1_showUpsertIsIdempotentOnMediaId` |
| C2 | `DaoRoundTripTest.C2_episodesAreOrderedAndUniquePerShowAndNumber` |
| C3 | `DaoRoundTripTest.C3_fileMappingRoundTripUniqueUriAndCleanRemap` |
| C4 | `DaoRoundTripTest.C4_matchOverridePersistsAndIsFoundByNormalisedKey` |
| C5 | `DaoRoundTripTest.C5_progressWriteReadOverwriteAndWatchedFlag` |
| C6 | `DaoRoundTripTest.C6_outboxDedupesLastWriteWinsAndDeletesAfterDrain` |
| C7 | `DaoRoundTripTest.C7_flowReEmitsOnInsertAndUpdate` |
| C8 | `DaoRoundTripTest.C8_deletingShowCascadesToEpisodes` |
| D1 | `MatchResolverTest.D1_parsedFieldsReachMatcherInput`, `DaoRoundTripTest.D1_scanImporterStoresParsedFieldsAndAniListMatch`; engine decision above |
| D2 | parser-eval gate on this head (71/71) |
| D3 | `:app:assembleDebug` on this head |
