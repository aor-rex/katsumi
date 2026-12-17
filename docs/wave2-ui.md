# Wave 2 — Review queue + Library UI (`feat/wave2-review-library`)

Source of truth for behaviour: `docs/spec.md`. QA gate: `shared/katsumi-m3-qa/wave-gates.md`
(Wave 2: review queue + library unit tests on a fake repository, build).
Mock references: `mock/01-library.html`, `mock/02-show.html`, `mock/04-review.html`.

## What shipped

- **Review tab** — unmatched files from `file_mappings` (`mediaId IS NULL`): file name, parse line
  (`title · ep · resolution · confidence`), two candidates with match %, tap a candidate → override
  saved → row leaves the queue; "neither? search manually →" opens an inline AniList search
  (query, loading, results with match %, error, cancel); footer card with the auto-matched file count.
- **Library tab** — "N shows · M need review" header, library search box, All / Watching / Completed
  filters, 3-column grid of show cards (cover via Coil with `coverColor` gradient fallback, title,
  `EP 14/28` / `EP 13/13 ✓`, progress bar). Tapping a card opens **Show detail**: hero cover with
  status pill (`WATCHING · EP 14/28`), title, `2023 · TV` meta, `Continue EP n` + `Rematch` buttons,
  episode list with file info, `UP NEXT` / `✓` / `RESUME` markers. Back works via the top-left
  back button and system back (`BackHandler`); system back on Settings pages unchanged.
- **Continue tab** — most recent in-progress episode (started, not watched) with show cover, title,
  episode, `% · position / duration`.
- **Review badge** — NavigationBar Review icon shows a badge with the unmatched count when > 0.
- **Settings → Library** — adds `X matched · Y unmatched (need review)`.
- **About** — unchanged from PR #2 (real `versionName` from the package manager).
- **Scan wiring** — after a scan (`Scanner.scan` / debug-path `Scanner.scanPath`), `LibraryViewModel`
  imports every parsed file into Room through `ScanImporter` on `Dispatchers.IO`:
  override → AniList match → show/episode/mapping or review row. Library and Review screens are
  pure Flows over Room, so they fill in as rows land.

Playback is **not** part of this wave: `Continue EP n` and the Continue card only announce that
playback opens with the player update; `Rematch` points to Settings → Library → Rescan.

## State rules (pure Kotlin controllers, `dev.katsumi.ui`)

Controllers take a `LibraryRepository` + `CoroutineScope`, so unit tests inject
`FakeLibraryRepository` and run on a plain JVM with virtual time.

### Review queue (`ReviewQueueController`, `ReviewQueueUiState`)

- `items` = Room `observeReviewMappings()` (`mediaId IS NULL ORDER BY fileName`) mapped to
  `ReviewItem(fileUri, fileName, title, season, episode, resolution, group, confidencePercent,
  reason, candidates)`.
- Parse line: `parsed: title "<title>" · ep <n> · <resolution> · <conf>% confident`;
  resolution is omitted when absent; confidence is `no candidates` when the top-candidate score is
  null (zero results / search failed).
- Candidates: `ScoreCandidate` snapshot capped to the **top 2** (`ReviewCandidateCodec.MAX_STORED`),
  stored as JSON on the mapping row; each carries `mediaId, title, year, coverUrl, coverColor,
  format, episodes, matchPercent` (`(score * 100).toInt()`).
- `pickCandidate(item, candidate)` → `repo.saveOverrideForFile(fileUri, mediaId, candidate)`:
  override saved for `OverridePatterns.fromFileName(fileName)`; mapping rematched
  (`mediaId`, `viaOverride = true`, `confidence = 1.0`, `reviewReason`/`candidatesJson` cleared);
  show upserted from the candidate metadata (movie → episode 1); episode upserted. The Room Flow
  re-emits without the row, so the row leaves the queue.
- Manual search: `openSearch(fileUri)` → `ManualSearchState.Open(query, loading, results, error,
  searched)`. Blank query never calls the tracker. `submitSearch()` calls `repo.search(query.trim())`;
  success fills `results` (match % scored against the query); `ApiResult.Failure` sets a readable
  `error` (`Offline — check your connection`, `AniList rate limit reached — try again in a minute`,
  `AniList error (<code>)`, `AniList rejected the search`, `Could not read AniList's answer`).
  `pickSearchResult(candidate)` hides the panel and saves the override; `cancelSearch()` hides it.
  The panel closes automatically if its row leaves the queue.
- Footer: `autoMatchedFiles` = `LibraryCounts.matchedFiles`; `count` = queue size; `isEmpty` when 0.

### Library (`LibraryController`, `LibraryUiState`)

- `shows` from `observeShowCards()`. Per show: `totalEpisodes = AniList episodes` when > 0, else
  `max(mapped episodes, highest mapped episode number, watched count, current episode)`;
  `watchedEpisodes` = progress rows with `watched = 1`; `currentEpisode` = highest episode with
  `watched = 1 OR positionMs > 0`; `isCompleted = total > 0 && watched >= total`;
  `progressFraction = watched / total` clamped 0..1.
- Label: `EP <current>/<total>`, plus ` ✓` when completed; `no episodes` when total is 0.
- Header subtitle: `<shows.size> shows · <reviewCount> need review`; `reviewCount` is
  `LibraryCounts.unmatchedFiles` (also drives the Review tab badge).
- Filters: `ALL`; `WATCHING` = not completed and `currentEpisode > 0`; `COMPLETED` = `isCompleted`.
  Library search is a case-insensitive substring match on the show title.
- `isEmpty` = no shows at all (empty-state copy shown); "No shows match this view" when filters hide all.

### Show detail (`ShowDetailController`, `ShowDetailUiState`)

- `Loading → Loaded(detail) | NotFound`, from `observeShowDetail(mediaId)` (combine of show,
  episodes, progress for the show, mappings for the show).
- `episodes` = Room episodes ordered by number, each with file (uri/fileName/group/resolution),
  `watched`, `inProgress` (not watched and positionMs > 0).
- `upNext` / `nextEpisode` = lowest-number episode not watched (first unwatched; if it is
  in-progress the button is `Continue EP n` to resume it).
- `currentEpisode` = highest episode with `watched = 1 OR positionMs > 0`;
  `status`: `COMPLETED` when `watched >= total`, `WATCHING` when current > 0 or any position > 0,
  else `NOT_STARTED`.
- Status pill: `WATCHING · EP c/t`, `COMPLETED · EP t/t`, `NOT STARTED · EP 0/t`; meta:
  `<year> · <format>` (parts omitted when null).

### Continue (`ContinueController`, `ContinueUiState`)

- `Loading → Empty | Item`, from `observeContinue()` = single SQL row over `progress JOIN shows`
  where `watched = 0 AND positionMs > 0 ORDER BY updatedAt DESC LIMIT 1` (most recently updated
  in-progress episode), with the show's title/cover and the episode's file name when mapped.
- Progress text: `32% · 7m 12s / 24m 00s` (position/duration; hours as `1h 02m`).

## Schema v2

`KatsumiDatabase` version 2 with `MIGRATION_1_2` (installs from Wave 1 debug builds migrate in
place; no destructive fallback):

- `shows.seasonYear INTEGER`
- `file_mappings.resolution TEXT`, `groupName TEXT`, `confidence REAL`, `reviewReason TEXT`,
  `candidatesJson TEXT`

`ScanImporter` now writes resolution/group for every file, plus (auto) `confidence = outcome.confidence`
or (review) `confidence = top candidate score`, `reviewReason = reason.name`, `candidatesJson = top 2`.
An override hit without AniList metadata no longer overwrites an existing show row (it stubs one
only when the show is unknown), so covers/episode counts from an earlier AniList match are kept.

## New dependencies

- `implementation io.coil-kt:coil-compose:2.7.0` — covers (spec stack lists Coil).
- `testImplementation org.graalvm.js:js-language:23.1.2` — test only: JVM JS engine so
  `ParseToImportIntegrationTest` can run the real `Parsium.parsePath` in a unit test (the device
  app still uses QuickJS; parser-eval already uses GraalJS). Not packaged in the APK.
- No new Gradle plugins. `seasonYear` added to the AniList search query + `AniListMedia`.

## Test map (Wave 2 gate rows)

| Gate item | Tests |
|---|---|
| Review queue state: unmatched rows + parse line (title/ep/resolution/confidence) | `ReviewQueueControllerTest.R1_reviewQueueExposesUnmatchedRowsWithParseFieldsAndConfidence`, `R10_noCandidateRowKeepsManualSearchPath`; `UiFormatTest.F1_parseLineShowsTitleEpisodeResolutionAndConfidence`, `F2_parseLineOmitsMissingResolutionAndHandlesNoConfidence` |
| Candidates with match % | `ReviewQueueControllerTest.R2_candidatesCarryTitleYearAndMatchPercent`; `RoomLibraryRepositoryTest.W2R1_reviewItemCarriesParseLineFieldsConfidenceAndCandidates` |
| Tap → override saved → row leaves queue | `ReviewQueueControllerTest.R3_tapCandidateSavesOverrideAndRowLeavesQueue`; `RoomLibraryRepositoryTest.W2R2_pickingCandidateSavesOverrideClearsReviewRowAndCreatesShow`, `W2R3_rescanAfterOverrideStaysMatchedWithNoDuplicateRowsAndNoTrackerCall` |
| Footer count | `ReviewQueueControllerTest.R4_footerCountShowsAutoMatchedFilesAndRemainingQueueCount`; `RoomLibraryRepositoryTest.W2R2_…` (counts) |
| Manual search state | `ReviewQueueControllerTest.R5_manualSearchStateLifecycleLoadingResultsAndError`, `R6_pickSearchResultSavesOverrideClosesSearchAndRowLeavesQueue`, `R7_cancelSearchHidesPanelWithoutSaving`, `R9_searchPanelClosesWhenItsRowLeavesTheQueue`; `RoomLibraryRepositoryTest.W2M3_manualSearchReturnsCandidatesWithMatchPercent` |
| Empty state | `ReviewQueueControllerTest.R8_emptyStateWhenEverythingIsMatched`; `LibraryControllerTest.L4_emptyLibraryState` |
| Library state: show cards with cover/title/episode progress | `LibraryControllerTest.L1_showCardsCarryCoverTitleAndEpisodeProgress`; `UiFormatTest.F3_episodeLabelShowsProgressAndCompletionTick`; `RoomLibraryRepositoryTest.W2L1_showCardsAggregateEpisodeProgress`, `W2L2_completedShowIsMarkedCompletedWithFullProgressBar` |
| Show detail episode list | `LibraryControllerTest.D1_showDetailLoadedFromRepositoryExposesEpisodeList`, `D2_unknownShowDetailGoesToNotFound`; `UiFormatTest.F4_showMetaAndStatusPill`, `F5_episodeSubtitleJoinsGroupResolutionAndFileName`; `RoomLibraryRepositoryTest.W2L3_showDetailListsEpisodesWithFilesProgressAndUpNext`, `W2L4_unknownShowDetailIsNullAndEmptyLibraryIsEmpty` |
| Continue = most recent in-progress episode | `LibraryControllerTest.C1_continueShowsMostRecentInProgressEpisode`, `C2_continueIsEmptyWhenNothingIsInProgress`, `C3_continueUpdatesWhenTheInProgressEpisodeChanges`; `UiFormatTest.F6_clockAndContinueProgress`; `RoomLibraryRepositoryTest.W2C1_continueIsMostRecentInProgressEpisode`, `W2C2_continueIsNullWhenOnlyWatchedOrUnstartedProgressExists` |
| Review badge | `LibraryControllerTest.L2_reviewBadgeAndHeaderSubtitleComeFromCounts` |
| Filters / library search | `LibraryControllerTest.L3_filtersAllWatchingCompletedAndLibrarySearch` |
| Parser → importer integration (Wave 1 note) | `ParseToImportIntegrationTest.W2P1_parsedFileReachesScanImporterAndLandsInReviewWithCandidates`, `W2P2_overrideSavedForInstanceReimportAppliesBeforeAniList` |
| Match path through repository | `RoomLibraryRepositoryTest.W2M1_unambiguousAniListHitStoresShowAndIsNotInReview`, `W2M2_moviePinsEpisodeOneThroughTheRepository`, `W2R4_searchFailureStaysPendingInReviewWithReadableReason` |
| Build / parser gate | `./gradlew :app:assembleDebug`, `./gradlew -p parser-eval parserEval` (71/71 `RESULT: PASS`) on the head |

Wave 1 regression suite (40 tests) is unchanged and still green.
