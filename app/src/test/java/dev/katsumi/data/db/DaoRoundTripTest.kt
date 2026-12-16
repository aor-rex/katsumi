package dev.katsumi.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.katsumi.data.anilist.AniListMedia
import dev.katsumi.data.anilist.AniListTitle
import dev.katsumi.data.anilist.AniListTracker
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.match.MatchOutcome
import dev.katsumi.data.match.MatchResolver
import dev.katsumi.data.match.Matcher
import dev.katsumi.data.match.OverrideStore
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DaoRoundTripTest {
    private lateinit var db: KatsumiDatabase
    private lateinit var dao: LibraryDao
    private lateinit var outbox: OutboxDao

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, KatsumiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.libraryDao()
        outbox = db.outboxDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun showAndEpisodesRoundTrip() = runBlocking {
        dao.upsertShow(
            ShowEntity(
                mediaId = 154587,
                title = "Sousou no Frieren",
                coverUrl = "https://img/1.jpg",
                coverColor = 0xFFA1B2C3,
                format = "TV",
                episodes = 28,
                updatedAt = 100L,
            ),
        )
        dao.upsertEpisodes(
            listOf(
                EpisodeEntity(154587, 1, "The Journey's End"),
                EpisodeEntity(154587, 2, "The Blue Moonweed"),
            ),
        )
        val show = dao.getShow(154587)
        assertNotNull(show)
        assertEquals("Sousou no Frieren", show!!.title)
        assertEquals(28, show.episodes)
        assertEquals(2, dao.episodesFor(154587).size)
        assertEquals("The Journey's End", dao.observeEpisodes(154587).first().first().title)
        assertEquals(1, dao.observeShows().first().size)
        assertEquals(1, dao.showCount())
    }

    @Test
    fun fileMappingRoundTripAndRematch() = runBlocking {
        val id = dao.upsertMapping(
            FileMappingEntity(
                fileUri = "content://tree/Show/ep01.mkv",
                fileName = "ep01.mkv",
                parsedTitle = "Show",
                season = 1,
                episode = 1,
                mediaId = null,
                updatedAt = 10L,
            ),
        )
        val stored = dao.mappingForUri("content://tree/Show/ep01.mkv")
        assertNotNull(stored)
        assertNull(stored!!.mediaId)
        assertTrue(id > 0)

        // Re-insert same URI replaces rather than duplicates.
        dao.upsertMapping(stored.copy(mediaId = 42L, updatedAt = 20L))
        assertEquals(1, dao.observeMappings().first().size)
        assertEquals(42L, dao.mappingForUri("content://tree/Show/ep01.mkv")!!.mediaId)

        assertEquals(1, dao.rematch("content://tree/Show/ep01.mkv", 43L, true, 30L))
        val rematched = dao.mappingForUri("content://tree/Show/ep01.mkv")!!
        assertEquals(43L, rematched.mediaId)
        assertTrue(rematched.viaOverride)
        assertEquals(30L, rematched.updatedAt)
    }

    @Test
    fun overrideRoundTrip() = runBlocking {
        dao.insertOverride(MatchOverrideEntity(pattern = "show 01", mediaId = 77L, createdAt = 5L))
        assertEquals(77L, dao.overrideFor("show 01")?.mediaId)
        assertEquals(1, dao.allOverrides().size)
        assertNull(dao.overrideFor("nope"))

        // Same pattern replaces.
        dao.insertOverride(MatchOverrideEntity(pattern = "show 01", mediaId = 88L, createdAt = 6L))
        assertEquals(88L, dao.overrideFor("show 01")?.mediaId)
        assertEquals(1, dao.allOverrides().size)

        dao.deleteOverride("show 01")
        assertNull(dao.overrideFor("show 01"))
    }

    @Test
    fun progressRoundTrip() = runBlocking {
        dao.upsertProgress(
            ProgressEntity(mediaId = 154587, episode = 3, positionMs = 60_000, durationMs = 1_440_000, watched = false, updatedAt = 1L),
        )
        dao.upsertProgress(
            ProgressEntity(mediaId = 154587, episode = 3, positionMs = 1_300_000, durationMs = 1_440_000, watched = true, updatedAt = 2L),
        )
        val stored = dao.progressFor(154587, 3)!!
        assertEquals(1_300_000, stored.positionMs)
        assertTrue(stored.watched)
        assertEquals(1, dao.progressForMedia(154587).size)
    }

    @Test
    fun outboxIsIdempotentByMediaAndEpisode() = runBlocking {
        outbox.upsert(OutboxEntity(mediaId = 154587, episode = 3, progress = 3, updatedAt = 1L))
        outbox.upsert(OutboxEntity(mediaId = 154587, episode = 3, progress = 3, updatedAt = 2L))
        outbox.upsert(OutboxEntity(mediaId = 154587, episode = 4, progress = 4, updatedAt = 3L))
        assertEquals(2, outbox.count())
        val ep3 = outbox.find(154587, 3)!!
        assertEquals(2L, ep3.updatedAt)
        val all = outbox.all()
        assertEquals(listOf(2L, 3L), all.map { it.updatedAt })
        outbox.deleteById(ep3.id)
        assertEquals(1, outbox.count())
    }

    @Test
    fun overrideHitWinsBeforeAniListAndPersistsAcrossRescans() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db2 = Room.inMemoryDatabaseBuilder(ctx, KatsumiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val store = OverrideStore(db2.libraryDao(), clock = { 1_000L })
            store.save("Show - 01.mkv", mediaId = 555L)
            assertEquals(555L, store.lookup("SHOW_01.mp4"))

            val tracker = object : AniListTracker {
                var calls = 0
                override suspend fun search(query: String, perPage: Int): ApiResult<List<AniListMedia>> {
                    calls++
                    return ApiResult.Success(listOf(AniListMedia(999, AniListTitle(romaji = query))))
                }
            }
            val resolver = MatchResolver(store, tracker, Matcher())
            val parsed = ParsedMedia("Show", season = 1, episode = 1, resolution = null, group = null)

            val first = resolver.resolve("Show - 01.mkv", parsed)
            val second = resolver.resolve("Show - 01.mkv", parsed) // next rescan

            assertTrue(first is MatchOutcome.AutoMatched)
            assertTrue(second is MatchOutcome.AutoMatched)
            assertEquals(555L, (first as MatchOutcome.AutoMatched).mediaId)
            assertTrue(first.viaOverride)
            assertNull(first.media)
            assertEquals(555L, (second as MatchOutcome.AutoMatched).mediaId)
            assertEquals(0, tracker.calls)
        } finally {
            db2.close()
        }
    }

    @Test
    fun noOverrideFallsThroughToAniList() = runBlocking {
        val store = OverrideStore(dao, clock = { 1L })
        val tracker = object : AniListTracker {
            var calls = 0
            override suspend fun search(query: String, perPage: Int): ApiResult<List<AniListMedia>> {
                calls++
                return ApiResult.Success(
                    listOf(AniListMedia(154587, AniListTitle(romaji = "Sousou no Frieren"), format = "TV")),
                )
            }
        }
        val resolver = MatchResolver(store, tracker, Matcher())
        val parsed = ParsedMedia("Frieren", season = 1, episode = 7, resolution = null, group = null)
        val out = resolver.resolve("Frieren - 07.mkv", parsed)
        assertTrue(out is MatchOutcome.AutoMatched)
        assertEquals(154587L, (out as MatchOutcome.AutoMatched).mediaId)
        assertFalse(out.viaOverride)
        assertEquals(7, out.episode)
        assertEquals(1, tracker.calls)
    }
}
