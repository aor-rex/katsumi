package dev.katsumi.data.details

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.katsumi.data.anilist.AniListDetailApi
import dev.katsumi.data.anilist.AniListError
import dev.katsumi.data.anilist.AniListMediaDetail
import dev.katsumi.data.anilist.AniListStreamingEpisode
import dev.katsumi.data.anilist.AniListStudioNode
import dev.katsumi.data.anilist.AniListStudios
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.db.EpisodeEntity
import dev.katsumi.data.db.KatsumiDatabase
import dev.katsumi.data.db.LibraryDao
import dev.katsumi.data.db.ShowEntity
import dev.katsumi.data.db.upsertShowPreservingDetails
import dev.katsumi.data.library.RoomLibraryRepository
import dev.katsumi.data.match.Matcher
import dev.katsumi.data.match.OverrideStore
import dev.katsumi.data.match.ScanImporter
import dev.katsumi.data.match.MatchResolver
import dev.katsumi.data.anilist.AniListTracker
import dev.katsumi.data.anilist.AniListMedia
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Wave 5 detail cache (Robolectric SDK 33, in-memory Room):
 * fresh cache = zero network calls; stale boundary at 7 days; six fields
 * persisted on success; offline keeps cache; offline without cache renders
 * the page without the extra fields.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ShowDetailsSyncTest {
    private lateinit var db: KatsumiDatabase
    private lateinit var dao: LibraryDao
    private var now = 1_000_000_000L

    private class FakeDetailApi(
        var result: ApiResult<AniListMediaDetail> = ApiResult.Failure(AniListError.Network("offline")),
    ) : AniListDetailApi {
        var calls = 0
        val ids = mutableListOf<Long>()
        override suspend fun mediaDetail(mediaId: Long): ApiResult<AniListMediaDetail> {
            calls++
            ids += mediaId
            return result
        }
    }

    private val api = FakeDetailApi()
    private lateinit var repo: ShowDetailsRepository

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, KatsumiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.libraryDao()
        repo = ShowDetailsRepository(dao, api, clock = { now })
    }

    @After
    fun tearDown() {
        db.close()
    }

    private val day = 24L * 60 * 60 * 1000

    private suspend fun seedShow(
        mediaId: Long = 154587L,
        fetchedAt: Long? = null,
        synopsis: String? = null,
        genres: String? = null,
        score: Int? = null,
        airingStatus: String? = null,
        studio: String? = null,
    ) {
        dao.upsertShow(
            ShowEntity(
                mediaId = mediaId,
                title = "Frieren",
                format = "TV",
                episodes = 28,
                updatedAt = 1L,
                seasonYear = 2023,
                synopsis = synopsis,
                genres = genres,
                score = score,
                airingStatus = airingStatus,
                studio = studio,
                detailFetchedAt = fetchedAt,
            ),
        )
    }

    private fun detail(
        description: String? = "<p>An elf mage travels.<br>She remembers.</p>",
        genres: List<String> = listOf("Adventure", "Drama", "Fantasy"),
        meanScore: Int? = 84,
        status: String? = "FINISHED",
        episodes: Int? = 28,
        studio: String? = "Madhouse",
        streaming: List<AniListStreamingEpisode> = emptyList(),
    ) = AniListMediaDetail(
        id = 154587L,
        description = description,
        genres = genres,
        meanScore = meanScore,
        status = status,
        episodes = episodes,
        studios = studio?.let { AniListStudios(listOf(AniListStudioNode(it))) },
        streamingEpisodes = streaming,
    )

    @Test
    fun W5D1_freshCacheSkipsNetwork() = runBlocking {
        seedShow(fetchedAt = now - day, synopsis = "cached", score = 84, studio = "Madhouse")
        api.result = ApiResult.Success(detail())

        val outcome = repo.refreshIfStale(154587L)

        assertEquals(DetailsOutcome.Fresh, outcome)
        assertEquals(0, api.calls)
        val show = dao.getShow(154587L)!!
        assertEquals("cached", show.synopsis)
        assertEquals(84, show.score)
        assertEquals(now - day, show.detailFetchedAt)
    }

    @Test
    fun W5D2_staleBoundaryAtSevenDays() = runBlocking {
        api.result = ApiResult.Success(detail())

        seedShow(fetchedAt = now - (7 * day - 60 * 60 * 1000), synopsis = "old")
        assertEquals(DetailsOutcome.Fresh, repo.refreshIfStale(154587L))
        assertEquals(0, api.calls)

        dao.upsertShow(dao.getShow(154587L)!!.copy(detailFetchedAt = now - (7 * day + 60 * 60 * 1000)))
        assertEquals(DetailsOutcome.Updated, repo.refreshIfStale(154587L))
        assertEquals(1, api.calls)
    }

    @Test
    fun W5D3_successPersistsAllSixFieldsAndStampsCache() = runBlocking {
        seedShow()
        api.result = ApiResult.Success(detail())

        assertEquals(DetailsOutcome.Updated, repo.refreshIfStale(154587L))

        val show = dao.getShow(154587L)!!
        assertEquals("An elf mage travels.\nShe remembers.", show.synopsis)
        assertEquals("Adventure,Drama,Fantasy", show.genres)
        assertEquals(84, show.score)
        assertEquals("FINISHED", show.airingStatus)
        assertEquals("Madhouse", show.studio)
        assertEquals(28, show.episodes)
        assertEquals(now, show.detailFetchedAt)
        assertEquals(listOf(154587L), api.ids)
    }

    @Test
    fun W5D3b_zeroScoreAndMissingStudioAreStoredAsAbsent() = runBlocking {
        seedShow()
        api.result = ApiResult.Success(
            detail(description = null, genres = emptyList(), meanScore = 0, status = null, episodes = null, studio = null),
        )

        assertEquals(DetailsOutcome.Updated, repo.refreshIfStale(154587L))

        val show = dao.getShow(154587L)!!
        assertNull(show.synopsis)
        assertNull(show.genres)
        assertNull(show.score) // 0 = not scored -> hidden
        assertNull(show.airingStatus)
        assertNull(show.studio)
        assertEquals(now, show.detailFetchedAt)
    }

    @Test
    fun W5D4_offlineKeepsCachedFieldsAndRendersThem() = runBlocking {
        seedShow(
            fetchedAt = now - 10 * day,
            synopsis = "Cached synopsis",
            genres = "Adventure,Drama",
            score = 84,
            airingStatus = "FINISHED",
            studio = "Madhouse",
        )
        api.result = ApiResult.Failure(AniListError.Network("offline"))

        val outcome = repo.refreshIfStale(154587L)
        assertTrue(outcome is DetailsOutcome.Failed)
        assertEquals(1, api.calls) // stale -> tried, failed silently

        val detail = repository().observeShowDetail(154587L).first()!!
        assertEquals("Cached synopsis", detail.synopsis)
        assertEquals(listOf("Adventure", "Drama"), detail.genres)
        assertEquals(84, detail.score)
        assertEquals("FINISHED", detail.airingStatus)
        assertEquals("Madhouse", detail.studio)
        assertEquals(28, detail.totalEpisodes)
        assertEquals(now - 10 * day, dao.getShow(154587L)!!.detailFetchedAt)
    }

    @Test
    fun W5D5_offlineWithoutCacheRendersPageWithoutExtraFields() = runBlocking {
        seedShow(fetchedAt = null)
        api.result = ApiResult.Failure(AniListError.Network("offline"))

        assertTrue(repo.refreshIfStale(154587L) is DetailsOutcome.Failed)

        val detail = repository().observeShowDetail(154587L).first()!!
        assertEquals("Frieren", detail.title)
        assertNull(detail.synopsis)
        assertTrue(detail.genres.isEmpty())
        assertNull(detail.score)
        assertNull(detail.airingStatus)
        assertNull(detail.studio)
        assertEquals(28, detail.totalEpisodes)
    }

    @Test
    fun W5D6_forceRefreshBypassesFreshCache() = runBlocking {
        seedShow(fetchedAt = now - 60_000L, synopsis = "old")
        api.result = ApiResult.Success(detail(description = "<p>new text</p>"))

        val outcome = repo.refreshIfStale(154587L, force = true)

        assertEquals(DetailsOutcome.Updated, outcome)
        assertEquals(1, api.calls)
        assertEquals("new text", dao.getShow(154587L)!!.synopsis)
    }

    @Test
    fun W5D7_unknownShowDoesNothing() = runBlocking {
        assertEquals(DetailsOutcome.NoShow, repo.refreshIfStale(42L))
        assertEquals(0, api.calls)
    }

    @Test
    fun W5D8_detailRefreshNeverWipesCacheWhenSeedReruns() = runBlocking {
        seedShow(fetchedAt = now - day, synopsis = "kept", score = 84, studio = "Madhouse")
        // A re-seed / scan writer carrying only base metadata must preserve the cached details.
        dao.upsertShowPreservingDetails(ShowEntity(mediaId = 154587L, title = "Frieren (renamed)", updatedAt = 2L))
        val show = dao.getShow(154587L)!!
        assertEquals("Frieren (renamed)", show.title)
        assertEquals("kept", show.synopsis)
        assertEquals(84, show.score)
        assertEquals("Madhouse", show.studio)
        assertEquals(now - day, show.detailFetchedAt)
    }

    @Test
    fun W5D9_streamingEpisodesFillEpisodeTitlesAndBanners() = runBlocking {
        seedShow(fetchedAt = null)
        dao.upsertEpisodes(listOf(EpisodeEntity(mediaId = 154587L, number = 1, title = null)))
        api.result = ApiResult.Success(
            detail(
                streaming = listOf(
                    AniListStreamingEpisode(title = "Episode 1 - The Journey Begins", thumbnail = "https://img/1.jpg"),
                    AniListStreamingEpisode(title = "Episode 2 - Magic Lessons", thumbnail = "https://img/2.jpg"),
                ),
            ),
        )

        repo.refreshIfStale(154587L)

        val eps = dao.episodesFor(154587L).associateBy { it.number }
        assertEquals("Episode 1 - The Journey Begins", eps[1]?.title)
        assertEquals("https://img/1.jpg", eps[1]?.bannerUrl)
        // Numbered titles create the episode row even beyond what the scan mapped.
        assertEquals("Episode 2 - Magic Lessons", eps[2]?.title)
        assertEquals("https://img/2.jpg", eps[2]?.bannerUrl)
    }

    private fun repository(): RoomLibraryRepository {
        val overrides = OverrideStore(dao)
        val tracker = object : AniListTracker {
            override suspend fun search(query: String, perPage: Int): ApiResult<List<AniListMedia>> =
                ApiResult.Success(emptyList())
        }
        return RoomLibraryRepository(
            dao = dao,
            overrides = overrides,
            importer = ScanImporter(dao, MatchResolver(overrides, tracker, Matcher())),
            tracker = tracker,
            matcher = Matcher(),
            details = repo,
        )
    }
}
