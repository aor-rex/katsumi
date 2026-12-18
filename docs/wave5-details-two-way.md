# Wave 5 — AniList details page (cached offline) + two-way sync (`feat/wave5-details-two-way`)

Spec: `shared/…/katsumi-wave5-spec.md` (Rex decisions 17 Dec 2026 18:52 WAT).
Gate plan: `shared/katsumi-m3-qa/wave-5-gate-plan.md`.
Branch base: the Wave 4 head (`feat/wave4-anilist-sync-update`), rebased on `main` once Wave 4 merges.

## A — Show detail: six AniList fields, cached in Room

- `ShowEntity` (Room v3) gains: `synopsis`, `genres` (comma-separated), `score` (meanScore
  0..100), `airingStatus`, `studio`, `detailFetchedAt` (epoch ms). `MIGRATION_2_3` = six
  plain `ALTER TABLE shows ADD COLUMN …`; registered next to `MIGRATION_1_2`; no destructive
  fallback.
- `ShowDetail` (pure model) carries `synopsis`, `genres: List<String>`, `score`,
  `airingStatus`, `studio`; `totalEpisodes` was already there.
- Fetch: `AniListClient.mediaDetail(id)` → GraphQL
  `Media(id) { id description(asHtml: false) genres meanScore status episodes studios(isMain: true) { nodes { name } } }`
  through the same throttled `post()` path (90 req/min) and the same `AniListError` type.
  No new libraries.
- Sync: `cleanSynopsis()` strips HTML (`<br>`→newline, tags removed, entities decoded,
  blank lines dropped); `score()` = meanScore when > 0, else null (hidden);
  `mainStudio()` = first main studio node.
- Cache policy (`DetailsPolicy.REFRESH_AFTER_MS = 7 days`):
  - `detailFetchedAt == null` or `now - detailFetchedAt >= 7d` → stale → fetch;
  - fresh cache → `DetailsOutcome.Fresh`, **zero network calls**;
  - fetch success → six fields + `detailFetchedAt = now` written to `shows`
    (`episodes` updated when AniList has a count);
  - fetch failure (offline/HTTP/429/GraphQL/parse) → `DetailsOutcome.Failed`, cached copy
    untouched, silent.
- `ShowDetailsRepository` (`DetailsRefresher`) is injected into `RoomLibraryRepository`; the
  repository exposes `refreshDetailsIfStale(mediaId)` and `refreshDetails(mediaId)` (force).
- `ShowDetailController`: on init (first open) calls `refreshDetailsIfStale(mediaId)`;
  `refresh()` force-refreshes details and calls the optional `onRefresh` hook (list re-pull).
- UI (`ShowDetailContent`): one `AniListDetailsBlock` item between the action row and the
  episode list — facts line (`84% · Madhouse · FINISHED`), genres (`Adventure · Drama`), and
  synopsis (3-line collapsed with a `more`/`less` toggle when long). When nothing is cached
  the block is omitted entirely: no banner, no skeleton, the rest of the page renders.
  The hero has a refresh icon (manual refresh) and the Library header a `↻ Refresh` button.
- Writers that only carry base metadata (`ScanImporter`, override matching,
  `RoomLibraryRepository.saveOverrideForFile`, `AniListSeeder`, new-show add in
  `TwoWaySyncer`) go through `LibraryDao.upsertShowPreservingDetails`, so the cached detail
  fields are never wiped by a rescan / re-seed.

## B — Two-way sync: newest change wins

- `AniListListEntry.updatedAt` (AniList `MediaList.updatedAt`, Unix seconds) is now selected
  by the list query; null/0 = unknown.
- `TwoWaySyncer.applyRemote(entries)` (per unique mediaId):
  - local change time = max(`progress.updatedAt` for the show, pending outbox `updatedAt` for
    the show); all local rows stay in the device clock;
  - remote time = `updatedAt * 1000` (AniList server clock); unknown → keep local (local data
    never overwritten);
  - clock skew (QA follow-up 4): `SyncClock` learns `server − device` from the HTTP `Date`
    header of every AniList response (`AniListClient(onServerTime=…)`, wired in
    `LibraryViewModel` and `OutboxDrainWorker`). Local time is shifted into server time before
    comparing, the winning remote time is shifted back into device time before it is stamped
    on Room rows, and a remote change newer by at most `TOLERANCE_MS` (5 s) is a tie (local
    kept). A device clock set hours or days wrong can no longer make one side always win;
    with no `Date` header the offset stays 0 (previous behaviour);
  - remote newer → apply: for every episode 1..remote progress write `watched = true`,
    `positionMs = 0`, `updatedAt = remote time`; for every episode beyond the remote
    progress that was watched locally write `watched = false`, `positionMs = 0`; a paused
    episode beyond the remote progress (locally unwatched with `positionMs > 0`) keeps its
    local `positionMs` and `durationMs` and stays `watched = false` — completed progress and
    the resume spot are separate meanings, so a remote win never throws away where the user
    stopped watching (QA follow-up 3). All touched rows take `updatedAt = remote time`.
    Missing episode rows 1..total are added (never overwriting an existing episode title).
    Pending outbox rows for the show (all older than the remote change) are deleted;
  - local newer, tie, or unknown time → keep local; the outbox still pushes;
  - applying a remote value never inserts an outbox row (no push loop).
  - a show the phone does not know yet is created from the list entry (like the first-login
    seed) and gets the remote progress.
- `ListRepuller`: `firstLogin(entries)` = Wave 4 `AniListSeeder` (local wins, unchanged);
  `repull(viewerId, token)` = fetch list + `applyRemote`; API failure → `RepullOutcome.Failed`,
  nothing touched.
- When it runs:
  - app open (after login) — `LibraryViewModel.init` → `repullSilently()` (silent when
    signed out / offline / failure);
  - manual refresh — Library header `↻ Refresh` (`refreshFromAniList`) and Show detail
    refresh icon (`ShowDetailController.refresh()` → details force + list re-pull);
  - Settings → Account `Sync now` re-pulls two-way (message on failure);
  - background drain (`OutboxDrainWorker`): outbox drains first; when the drain did not ask
    for a retry and a viewer id is stored, the list is re-pulled and applied (silent).
- `OutboxDao.allForMedia(mediaId)` / `deleteForMedia(mediaId)` added for the conflict rule.

## Gate map (tests)

| Row | Test |
|-----|------|
| fresh cache skips network (call-count assert) | `ShowDetailsSyncTest.W5D1_freshCacheSkipsNetwork` |
| stale boundary 7d (6d23h no fetch / 7d1h fetch) | `ShowDetailsSyncTest.W5D2_staleBoundaryAtSevenDays` |
| all six fields persisted + stamped | `ShowDetailsSyncTest.W5D3_successPersistsAllSixFieldsAndStampsCache` |
| score 0 / missing studio stored as absent | `ShowDetailsSyncTest.W5D3b_zeroScoreAndMissingStudioAreStoredAsAbsent` |
| offline + cache renders cached fields silently | `ShowDetailsSyncTest.W5D4_offlineKeepsCachedFieldsAndRendersThem` |
| offline + no cache renders without the six fields | `ShowDetailsSyncTest.W5D5_offlineWithoutCacheRendersPageWithoutExtraFields` |
| force refresh bypasses fresh cache | `ShowDetailsSyncTest.W5D6_forceRefreshBypassesFreshCache` |
| unknown show id → no call | `ShowDetailsSyncTest.W5D7_unknownShowDoesNothing` |
| cached details survive re-seed/scan metadata write | `ShowDetailsSyncTest.W5D8_detailRefreshNeverWipesCacheWhenSeedReruns` |
| MIGRATION_2_3 v2→v3 rows survive, columns usable, page renders, reopen identity | `Migration23Test.W5M1_…` |
| MIGRATION v1→v3 chain | `Migration23Test.W5M2_…` |
| synopsis HTML strip / preview / score / studio | `AniListDetailTest.W5A1`–`W5A3` |
| client detail query + parse, network error mapping | `AniListDetailTest.W5A4`, `W5A5` |
| first open triggers stale check, manual refresh forces + re-pulls, no-cache page, labels | `Wave5DetailsControllerTest.W5C1`–`W5C4` |
| remote newer applied to Room + show card | `TwoWaySyncTest.W5T1` |
| remote newer updates episode list + Continue | `TwoWaySyncTest.W5T2` |
| remote win keeps a paused episode's local resume spot beyond remote progress | `TwoWaySyncTest.W5T11` |
| remote win clears a locally watched episode beyond remote progress | `TwoWaySyncTest.W5T12` |
| skewed slow device does not let a stale remote win | `TwoWaySyncTest.W5T13` |
| skewed fast device still applies a newer remote, stamped in device time | `TwoWaySyncTest.W5T14` |
| remote within the 5 s tolerance is a tie, beyond it wins | `TwoWaySyncTest.W5T15` |
| HTTP Date parsed, offset mapped both ways, tolerance boundary, client reports Date header | `ClockSkewTest.W5K1`–`W5K5` |
| local newer kept | `TwoWaySyncTest.W5T3` |
| tie keeps local | `TwoWaySyncTest.W5T4` |
| unknown remote time keeps local (null and 0) | `TwoWaySyncTest.W5T5` |
| applying remote enqueues NO outbox row (count assert) | `TwoWaySyncTest.W5T6` |
| pending outbox older than remote replaced + removed | `TwoWaySyncTest.W5T7` |
| pending outbox newer than remote not overwritten | `TwoWaySyncTest.W5T8` |
| new show from remote added with progress | `TwoWaySyncTest.W5T9` |
| offline pull failure leaves local data intact | `TwoWaySyncTest.W5T10` |

## Not in this wave / known limits

- Device test stays paused (Rex). Custom Tabs round trip, WorkManager runs, the refresh icon
  and `more`/`less` toggle are wired and logic-tested, not exercised on a device here.
- No new Gradle dependencies or plugins.
- Detail fetch does not create episode rows beyond the stored total (only `shows.episodes`
  is refreshed); the episode list keeps coming from the seed/scan rows.
- `MIGRATION_2_3` is verified by committed tests (`Migration23Test`), no
  `fallbackToDestructiveMigration`.
