package dev.katsumi.data.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.katsumi.data.anilist.AniListCover
import dev.katsumi.data.anilist.AniListError
import dev.katsumi.data.anilist.AniListMedia
import dev.katsumi.data.anilist.AniListTitle
import dev.katsumi.data.anilist.AniListTracker
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.db.EpisodeEntity
import dev.katsumi.data.db.FileMappingEntity
import dev.katsumi.data.db.KatsumiDatabase
import dev.katsumi.data.db.LibraryDao
import dev.katsumi.data.db.ProgressEntity
import dev.katsumi.data.db.ShowEntity
import dev.katsumi.data.match.MatchOutcome
import dev.katsumi.data.match.MatchResolver
import dev.katsumi.data.match.Matcher
import dev.katsumi.data.match.OverrideStore
import dev.katsumi.data.match.ScanImporter
import dev.katsumi.parser.ParsedMedia
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Wave 2 repository state over in-memory Room (Robolectric SDK 33, no emulator):
 * review rows with parse line + candidates, picking a candidate (override saved,
 * row leaves queue, rescan stays matched), library cards, show detail, Continue
 * (most recent in-progress episode), counts, manual search.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RoomLibraryRepositoryTest {
    private lateinit var db: KatsumiDatabase
    private lateinit var dao: LibraryDao
    private var now = 1_000L

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, KatsumiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.libraryDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private class FakeTracker(
        private val respond: suspend (String) -> ApiResult<List<AniListMedia>>,
    ) : AniListTracker {
        var calls = 0
            private set
        val queries = mutableListOf<String>()

        override suspend fun search(query: String, perPage: Int): ApiResult<List<AniListMedia>> {
            calls++
            queries += query
            return respond(query)
        }
    }

    private fun media(
        id: Long,
        romaji: String,
        year: Int? = null,
        format: String = "TV",
        episodes: Int? = 12,
    ) = AniListMedia(
        id = id,
        title = AniListTitle(romaji = romaji),
        format = format,
        episodes = episodes,
        coverImage = AniListCover(large = "https://img/$id.jpg", color = "#42275b"),
        seasonYear = year,
    )

    private fun buildRepo(tracker: AniListTracker): RoomLibraryRepository {
        val overrides = OverrideStore(dao, clock = { now })
        val matcher = Matcher()
        val importer = ScanImporter(dao, MatchResolver(overrides, tracker, matcher), clock = { now })
        return RoomLibraryRepository(
            dao = dao,
            overrides = overrides,
            importer = importer,
            tracker = tracker,
            matcher = matcher,
            clock = { now },
            outboxDao = db.outboxDao(),
        )
    }

    /** Two identical-title shows: an ambiguous tie -> review with two candidates. */
    private fun tieTracker() = FakeTracker {
        ApiResult.Success(
            listOf(
                media(154587, "Frieren", 2023, episodes = 28),
                media(900, "Frieren", 2024, episodes = 12),
            ),
        )
    }

    private fun parsed(
        title: String = "Frieren",
        season: Int = 2,
        episode: Int = 15,
        resolution: String? = "1080p",
        group: String? = "SubPlease",
    ) = ParsedMedia(title, season, episode, resolution, group)

    // ------------------------------------------------------------ Review queue

    @Test
    fun W2R1_reviewItemCarriesParseLineFieldsConfidenceAndCandidates() = runBlocking {
        val tracker = tieTracker()
        val repo = buildRepo(tracker)
        val fileName = "[SubPlease] Frieren - 15 (1080p).mkv"
        val uri = "content://tree/Frieren/$fileName"

        val outcome = ScanImporter(dao, MatchResolver(OverrideStore(dao), tracker, Matcher()), clock = { now })
            .import(uri, fileName, parsed())
        assertEquals(MatchOutcome.Review.Reason.AMBIGUOUS, (outcome as MatchOutcome.Review).reason)

        val items = repo.observeReviewItems().first()
        assertEquals(1, items.size)
        val item = items.single()
        assertEquals(uri, item.fileUri)
        assertEquals(fileName, item.fileName)
        assertEquals("Frieren", item.title)
        assertEquals(15, item.episode)
        assertEquals("1080p", item.resolution)
        assertEquals("SubPlease", item.group)
        assertEquals(100, item.confidencePercent)
        assertEquals(ReviewReason.AMBIGUOUS, item.reason)
        assertEquals(2, item.candidates.size)
        assertEquals(setOf(154587L, 900L), item.candidates.map { it.mediaId }.toSet())
        assertEquals(setOf(2023, 2024), item.candidates.map { it.year }.toSet())
        assertEquals(listOf(100, 100), item.candidates.map { it.matchPercent })
        assertEquals("https://img/154587.jpg", item.candidates.first { it.mediaId == 154587L }.coverUrl)
        assertEquals(28, item.candidates.first { it.mediaId == 154587L }.episodes)

        val counts = repo.observeCounts().first()
        assertEquals(1, counts.unmatchedFiles)
        assertEquals(0, counts.matchedFiles)
        assertEquals(0, counts.shows)
        assertEquals("parsed: title \"Frieren\" · S2 · ep 15 · 1080p · 100% confident", dev.katsumi.ui.UiFormat.parseLine(item))
    }

    @Test
    fun W2R2_pickingCandidateSavesOverrideClearsReviewRowAndCreatesShow() = runBlocking {
        val tracker = tieTracker()
        val repo = buildRepo(tracker)
        val fileName = "[SubPlease] Frieren - 15 (1080p).mkv"
        val uri = "content://tree/Frieren/$fileName"
        repo.importScan(listOf(ScannedFile(uri, fileName, parsed())))
        val item = repo.observeReviewItems().first().single()
        val picked = item.candidates.first { it.mediaId == 154587L }

        now = 2_000L
        repo.saveOverrideForFile(item.fileUri, picked.mediaId, picked)

        assertTrue("row must leave the queue", repo.observeReviewItems().first().isEmpty())
        val overrides = OverrideStore(dao, clock = { now })
        assertEquals(154587L, overrides.lookup(fileName))
        assertEquals(154587L, overrides.lookup("Frieren - 15.mkv")) // same normalised pattern
        val mapping = dao.mappingForUri(uri)!!
        assertEquals(154587L, mapping.mediaId)
        assertTrue(mapping.viaOverride)
        assertNull(mapping.reviewReason)
        assertNull(mapping.candidatesJson)
        assertEquals(1.0, mapping.confidence!!, 0.0)
        assertEquals(2_000L, mapping.updatedAt)

        val show = dao.getShow(154587L)!!
        assertEquals("Frieren", show.title)
        assertEquals(2023, show.seasonYear)
        assertEquals("https://img/154587.jpg", show.coverUrl)
        assertEquals("TV", show.format)
        assertEquals(28, show.episodes)
        assertEquals(listOf(15), dao.episodesFor(154587L).map { it.number })

        val counts = repo.observeCounts().first()
        assertEquals(1, counts.shows)
        assertEquals(1, counts.matchedFiles)
        assertEquals(0, counts.unmatchedFiles)
    }

    @Test
    fun W2R3_rescanAfterOverrideStaysMatchedWithNoDuplicateRowsAndNoTrackerCall() = runBlocking {
        val tracker = tieTracker()
        val repo = buildRepo(tracker)
        val fileName = "[SubPlease] Frieren - 15 (1080p).mkv"
        val uri = "content://tree/Frieren/$fileName"
        repo.importScan(listOf(ScannedFile(uri, fileName, parsed())))
        assertEquals(1, tracker.calls)
        val item = repo.observeReviewItems().first().single()
        val picked = item.candidates.first { it.mediaId == 154587L }
        repo.saveOverrideForFile(item.fileUri, picked.mediaId, picked)

        now = 3_000L
        repo.importScan(listOf(ScannedFile(uri, fileName, parsed())))

        assertEquals("override hit must not call AniList again", 1, tracker.calls)
        assertTrue(repo.observeReviewItems().first().isEmpty())
        assertEquals(1, dao.observeMappings().first().size)
        assertEquals(1, dao.showCount())
        assertEquals(1, dao.episodeCount(154587L))
        val mapping = dao.mappingForUri(uri)!!
        assertEquals(154587L, mapping.mediaId)
        assertTrue(mapping.viaOverride)
    }

    @Test
    fun W2R4_searchFailureStaysPendingInReviewWithReadableReason() = runBlocking {
        val tracker = FakeTracker { ApiResult.Failure(AniListError.Network("offline")) }
        val repo = buildRepo(tracker)
        val uri = "content://tree/Offline/Offline Show - 04.mkv"
        repo.importScan(listOf(ScannedFile(uri, "Offline Show - 04.mkv", parsed(title = "Offline Show", episode = 4, resolution = "720p", group = null))))

        val item = repo.observeReviewItems().first().single()
        assertEquals("Offline Show", item.title)
        assertEquals(4, item.episode)
        assertEquals("720p", item.resolution)
        assertEquals(ReviewReason.SEARCH_FAILED, item.reason)
        assertNull(item.confidencePercent)
        assertTrue(item.candidates.isEmpty())
        assertEquals(uri, dao.mappingForUri(uri)!!.fileUri)
        assertNull(dao.mappingForUri(uri)!!.mediaId)
        assertEquals(0, dao.showCount())
    }

    // --------------------------------------------------------------- Library

    @Test
    fun W2L1_showCardsAggregateEpisodeProgress() = runBlocking {
        val repo = buildRepo(tieTracker())
        dao.upsertShow(
            ShowEntity(
                mediaId = 154587,
                title = "Sousou no Frieren",
                coverUrl = "https://img/f.jpg",
                coverColor = 0xFF42275BL,
                format = "TV",
                episodes = 28,
            ),
        )
        dao.upsertEpisodes(listOf(EpisodeEntity(154587, 1), EpisodeEntity(154587, 2), EpisodeEntity(154587, 3)))
        dao.upsertProgress(ProgressEntity(154587, 1, 1_440_000, 1_440_000, watched = true, updatedAt = 1))
        dao.upsertProgress(ProgressEntity(154587, 2, 1_440_000, 1_440_000, watched = true, updatedAt = 2))
        dao.upsertProgress(ProgressEntity(154587, 3, 7_000, 1_440_000, watched = false, updatedAt = 3))

        val card = repo.observeShowCards().first().single()
        assertEquals(154587L, card.mediaId)
        assertEquals("Sousou no Frieren", card.title)
        assertEquals("https://img/f.jpg", card.coverUrl)
        assertEquals(0xFF42275BL, card.coverColor)
        assertEquals("TV", card.format)
        assertEquals(28, card.totalEpisodes)
        assertEquals(2, card.watchedEpisodes)
        assertEquals(3, card.currentEpisode)
        assertFalse(card.isCompleted)
        assertEquals(2f / 28f, card.progressFraction, 0.0001f)
        assertEquals("EP 3/28", dev.katsumi.ui.UiFormat.episodeLabel(card))
    }

    @Test
    fun W2L2_completedShowIsMarkedCompletedWithFullProgressBar() = runBlocking {
        val repo = buildRepo(tieTracker())
        dao.upsertShow(ShowEntity(mediaId = 2, title = "Fate/Zero", format = "TV", episodes = 3))
        dao.upsertEpisodes(listOf(EpisodeEntity(2, 1), EpisodeEntity(2, 2), EpisodeEntity(2, 3)))
        for (ep in 1..3) {
            dao.upsertProgress(ProgressEntity(2, ep, 1_440_000, 1_440_000, watched = true, updatedAt = ep.toLong()))
        }

        val card = repo.observeShowCards().first().single()
        assertTrue(card.isCompleted)
        assertEquals(3, card.watchedEpisodes)
        assertEquals(3, card.currentEpisode)
        assertEquals(1f, card.progressFraction, 0.0001f)
        assertEquals("EP 3/3 ✓", dev.katsumi.ui.UiFormat.episodeLabel(card))
    }

    @Test
    fun W2L3_showDetailListsEpisodesWithFilesProgressAndUpNext() = runBlocking {
        val repo = buildRepo(tieTracker())
        dao.upsertShow(ShowEntity(mediaId = 154587, title = "Sousou no Frieren", format = "TV", episodes = 28, seasonYear = 2023))
        dao.upsertEpisodes(listOf(EpisodeEntity(154587, 1), EpisodeEntity(154587, 2), EpisodeEntity(154587, 3)))
        dao.upsertMapping(FileMappingEntity(fileUri = "u1", fileName = "Frieren - 01.mkv", parsedTitle = "Frieren", season = 1, episode = 1, mediaId = 154587, resolution = "1080p", groupName = "SubPlease"))
        dao.upsertMapping(FileMappingEntity(fileUri = "u2", fileName = "Frieren - 02.mkv", parsedTitle = "Frieren", season = 1, episode = 2, mediaId = 154587, resolution = "1080p", groupName = "SubPlease"))
        dao.upsertMapping(FileMappingEntity(fileUri = "u3", fileName = "Frieren - 03.mkv", parsedTitle = "Frieren", season = 1, episode = 3, mediaId = 154587, resolution = "1080p", groupName = "SubPlease"))
        dao.upsertProgress(ProgressEntity(154587, 1, 1_440_000, 1_440_000, watched = true, updatedAt = 1))
        dao.upsertProgress(ProgressEntity(154587, 2, 60_000, 1_440_000, watched = false, updatedAt = 2))

        val detail = repo.observeShowDetail(154587).first()!!
        assertEquals("Sousou no Frieren", detail.title)
        assertEquals(2023, detail.year)
        assertEquals("TV", detail.format)
        assertEquals(28, detail.totalEpisodes)
        assertEquals(1, detail.watchedEpisodes)
        assertEquals(WatchStatus.WATCHING, detail.status)
        assertEquals(2, detail.currentEpisode)
        assertEquals(listOf(1, 2, 3), detail.episodes.map { it.number })

        val ep1 = detail.episodes[0]
        assertTrue(ep1.watched)
        assertFalse(ep1.upNext)
        assertFalse(ep1.inProgress)

        val ep2 = detail.episodes[1]
        assertTrue(ep2.inProgress)
        assertTrue(ep2.upNext) // first unwatched episode
        assertEquals("Frieren - 02.mkv", ep2.fileName)
        assertEquals("SubPlease", ep2.group)
        assertEquals("1080p", ep2.resolution)
        assertEquals("u2", ep2.fileUri)

        val ep3 = detail.episodes[2]
        assertFalse(ep3.upNext)
        assertEquals(2, detail.nextEpisode!!.number)
    }

    @Test
    fun W2L4_unknownShowDetailIsNullAndEmptyLibraryIsEmpty() = runBlocking {
        val repo = buildRepo(tieTracker())
        assertNull(repo.observeShowDetail(42).first())
        assertTrue(repo.observeShowCards().first().isEmpty())
        assertNull(repo.observeContinue().first())
        val counts = repo.observeCounts().first()
        assertEquals(0, counts.shows)
        assertEquals(0, counts.matchedFiles)
        assertEquals(0, counts.unmatchedFiles)
    }

    // -------------------------------------------------------------- Continue

    @Test
    fun W2C1_continueIsMostRecentInProgressEpisode() = runBlocking {
        val repo = buildRepo(tieTracker())
        dao.upsertShow(ShowEntity(mediaId = 154587, title = "Sousou no Frieren", coverUrl = "https://img/f.jpg"))
        dao.upsertEpisodes((3..7).map { EpisodeEntity(154587, it) })
        dao.upsertMapping(FileMappingEntity(fileUri = "u5", fileName = "Frieren - 05.mkv", parsedTitle = "Frieren", season = 1, episode = 5, mediaId = 154587))
        dao.upsertProgress(ProgressEntity(154587, 3, 1_440_000, 1_440_000, watched = true, updatedAt = 100))
        dao.upsertProgress(ProgressEntity(154587, 4, 5_000, 24_000, watched = false, updatedAt = 100))
        dao.upsertProgress(ProgressEntity(154587, 5, 6_000, 24_000, watched = false, updatedAt = 300))
        dao.upsertProgress(ProgressEntity(154587, 6, 0, 24_000, watched = false, updatedAt = 400)) // not started
        dao.upsertProgress(ProgressEntity(154587, 7, 9_000, 24_000, watched = false, updatedAt = 200))

        val item = repo.observeContinue().first()!!
        assertEquals(154587L, item.mediaId)
        assertEquals("Sousou no Frieren", item.showTitle)
        assertEquals(5, item.episode)
        assertEquals(6_000L, item.positionMs)
        assertEquals(24_000L, item.durationMs)
        assertEquals(300L, item.updatedAt)
        assertEquals("https://img/f.jpg", item.coverUrl)
        assertEquals("Frieren - 05.mkv", item.fileName)
    }

    @Test
    fun W2C2_continueIsNullWhenOnlyWatchedOrUnstartedProgressExists() = runBlocking {
        val repo = buildRepo(tieTracker())
        dao.upsertShow(ShowEntity(mediaId = 1, title = "Watched Show"))
        dao.upsertProgress(ProgressEntity(1, 1, 1_440_000, 1_440_000, watched = true, updatedAt = 10))
        dao.upsertProgress(ProgressEntity(1, 2, 0, 1_440_000, watched = false, updatedAt = 20))
        assertNull(repo.observeContinue().first())

        // Starting episode 2 makes it the Continue item.
        dao.upsertProgress(ProgressEntity(1, 2, 30_000, 1_440_000, watched = false, updatedAt = 30))
        assertEquals(2, repo.observeContinue().first()!!.episode)
    }

    // --------------------------------------------------------- Match + search

    @Test
    fun W2M1_unambiguousAniListHitStoresShowAndIsNotInReview() = runBlocking {
        val tracker = FakeTracker {
            ApiResult.Success(listOf(media(154587, "Frieren", 2023, episodes = 28)))
        }
        val repo = buildRepo(tracker)
        val fileName = "Frieren - 15.mkv"
        val uri = "content://tree/Frieren/$fileName"
        repo.importScan(listOf(ScannedFile(uri, fileName, parsed(title = "Frieren", episode = 15, resolution = null, group = null))))

        assertTrue(repo.observeReviewItems().first().isEmpty())
        val mapping = dao.mappingForUri(uri)!!
        assertEquals(154587L, mapping.mediaId)
        assertFalse(mapping.viaOverride)
        assertNull(mapping.reviewReason)
        val show = dao.getShow(154587L)!!
        assertEquals("Frieren", show.title)
        assertEquals(2023, show.seasonYear)
        assertEquals(28, show.episodes)
        assertEquals(listOf(15), dao.episodesFor(154587L).map { it.number })
        val card = repo.observeShowCards().first().single()
        assertEquals(154587L, card.mediaId)
        val counts = repo.observeCounts().first()
        assertEquals(1, counts.matchedFiles)
        assertEquals(0, counts.unmatchedFiles)
    }

    @Test
    fun W2M2_moviePinsEpisodeOneThroughTheRepository() = runBlocking {
        val tracker = FakeTracker {
            ApiResult.Success(listOf(media(7, "Frieren", 2023, format = "MOVIE", episodes = 1)))
        }
        val repo = buildRepo(tracker)
        val uri = "content://tree/Movies/Frieren.mkv"
        repo.importScan(listOf(ScannedFile(uri, "Frieren.mkv", parsed(title = "Frieren", episode = 1, resolution = null, group = null))))

        assertTrue(repo.observeReviewItems().first().isEmpty())
        assertEquals(listOf(1), dao.episodesFor(7L).map { it.number })
        assertEquals("MOVIE", dao.getShow(7L)!!.format)
    }

    @Test
    fun W2M3_manualSearchReturnsCandidatesWithMatchPercent() = runBlocking {
        val tracker = FakeTracker { query ->
            ApiResult.Success(
                listOf(
                    media(10, query, 1999, episodes = 1000),
                    media(11, "Something Else", 2001),
                ),
            )
        }
        val repo = buildRepo(tracker)
        val result = repo.search("  One Piece ")
        assertTrue(result is ApiResult.Success)
        val candidates = (result as ApiResult.Success).value
        assertEquals(2, candidates.size)
        assertEquals("One Piece", candidates[0].title)
        assertEquals(100, candidates[0].matchPercent)
        assertEquals(1999, candidates[0].year)
        assertEquals(listOf("One Piece"), tracker.queries) // trimmed
        assertTrue(candidates[1].matchPercent < 100)

        // Blank query never reaches the tracker.
        val before = tracker.calls
        assertEquals(emptyList<MatchCandidate>(), (repo.search("   ") as ApiResult.Success).value)
        assertEquals(before, tracker.calls)
    }

    @Test
    fun W6S1_manualWatchedToggleWritesProgressOutboxAndStats() = runBlocking {
        val repo = buildRepo(FakeTracker { ApiResult.Success(emptyList()) })
        dao.upsertShow(ShowEntity(mediaId = 154587L, title = "Frieren", episodes = 28, updatedAt = 1L))
        dao.upsertEpisodes(listOf(EpisodeEntity(154587L, 5)))

        repo.setEpisodeWatched(154587L, 5, true)

        val progress = dao.progressFor(154587L, 5)!!
        assertTrue(progress.watched)
        assertEquals(now, progress.updatedAt)
        val outbox = db.outboxDao().find(154587L, 5)!!
        assertEquals(5, outbox.progress)
        assertEquals("CURRENT", outbox.status)

        val stats = repo.observeStats().first()
        assertEquals(1, stats.shows)
        assertEquals(1, stats.watchedEpisodes)
        assertEquals(0, stats.inProgressEpisodes)

        // Unticking clears watched and queues the corrected AniList progress.
        repo.setEpisodeWatched(154587L, 5, false)
        assertFalse(dao.progressFor(154587L, 5)!!.watched)
        assertEquals(4, db.outboxDao().find(154587L, 5)!!.progress)
    }
}
