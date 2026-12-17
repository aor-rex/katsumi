package dev.katsumi.data.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.katsumi.data.anilist.AniListMedia
import dev.katsumi.data.anilist.AniListTracker
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.db.FileMappingEntity
import dev.katsumi.data.db.KatsumiDatabase
import dev.katsumi.data.db.LibraryDao
import dev.katsumi.data.match.Matcher
import dev.katsumi.data.match.MatchResolver
import dev.katsumi.data.match.OverrideStore
import dev.katsumi.data.match.ScanImporter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Wave 2 non-blocking notes closed in Wave 3 (wave-3-4-gate-plan.md):
 *  - picked-candidate path for a MOVIE in the review queue pins episode 1;
 *  - malformed candidates JSON falls back to an empty candidate list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Wave2NotesTest {
    private lateinit var db: KatsumiDatabase
    private lateinit var dao: LibraryDao
    private var now = 1_000L

    private val noTracker = object : AniListTracker {
        override suspend fun search(query: String, perPage: Int): ApiResult<List<AniListMedia>> =
            ApiResult.Success(emptyList())
    }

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

    private fun repo(): RoomLibraryRepository {
        val overrides = OverrideStore(dao, clock = { now })
        val matcher = Matcher()
        val importer = ScanImporter(dao, MatchResolver(overrides, noTracker, matcher), clock = { now })
        return RoomLibraryRepository(dao, overrides, importer, noTracker, matcher, clock = { now })
    }

    @Test
    fun W2N1_pickedMovieCandidateInReviewQueuePinsEpisodeOne() = runBlocking {
        val movie = MatchCandidate(
            mediaId = 47L,
            title = "A Silent Voice",
            year = 2016,
            format = "MOVIE",
            episodes = 1,
            matchPercent = 64,
        )
        dao.upsertMapping(
            FileMappingEntity(
                fileUri = "content://docs/koe-no-katachi.mkv",
                fileName = "Koe no Katachi (2016).mkv",
                parsedTitle = "Koe no Katachi",
                season = 1,
                episode = 3, // parsed as some episode number; a movie must pin 1
                updatedAt = now,
                candidatesJson = ReviewCandidateCodec.encode(listOf(movie)),
            ),
        )
        val repo = repo()
        val item = repo.observeReviewItems().first().single()
        repo.saveOverrideForFile(item.fileUri, movie.mediaId, movie)

        val mapping = dao.mappingForUri(item.fileUri)!!
        assertEquals(47L, mapping.mediaId)
        assertEquals(1, mapping.episode)
        assertTrue(mapping.viaOverride)
        val show = dao.getShow(47L)!!
        assertEquals("MOVIE", show.format)
        assertEquals(listOf(1), dao.episodesFor(47L).map { it.number })
        assertEquals(0, repo.observeReviewItems().first().size)
    }

    @Test
    fun W2N2_malformedCandidatesJsonDecodesToEmptyList() = runBlocking {
        assertEquals(emptyList<MatchCandidate>(), ReviewCandidateCodec.decode("{not valid json"))
        assertEquals(emptyList<MatchCandidate>(), ReviewCandidateCodec.decode("\"just a string\""))
        assertEquals(emptyList<MatchCandidate>(), ReviewCandidateCodec.decode(""))
        assertEquals(emptyList<MatchCandidate>(), ReviewCandidateCodec.decode(null))

        dao.upsertMapping(
            FileMappingEntity(
                fileUri = "content://docs/broken.mkv",
                fileName = "broken.mkv",
                parsedTitle = "Broken",
                season = 1,
                episode = 1,
                updatedAt = now,
                candidatesJson = "{\"mediaId\": oops",
            ),
        )
        val item = repo().observeReviewItems().first().single()
        assertNotNull(item)
        assertEquals("broken.mkv", item.fileName)
        assertTrue(item.candidates.isEmpty())
    }
}
