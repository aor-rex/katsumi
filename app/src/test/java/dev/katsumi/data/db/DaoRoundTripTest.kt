package dev.katsumi.data.db

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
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
import dev.katsumi.data.match.ScanImporter
import dev.katsumi.parser.ParsedMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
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
 * In-memory Room (Robolectric, no emulator) round-trips.
 * Rows C1-C8 plus A5, A9 and D1 of shared/katsumi-m3-qa/wave-gates.md.
 */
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

    private fun tracker(
        catalogue: List<AniListMedia>,
    ): Pair<AniListTracker, () -> Int> {
        var calls = 0
        val t = object : AniListTracker {
            override suspend fun search(query: String, perPage: Int): ApiResult<List<AniListMedia>> {
                calls++
                return ApiResult.Success(catalogue)
            }
        }
        return t to { calls }
    }

    private suspend fun waitUntil(timeoutMs: Long = 5_000L, cond: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!cond()) delay(10)
        }
    }

    @Test
    fun C1_showUpsertIsIdempotentOnMediaId() = runBlocking {
        val show = ShowEntity(
            mediaId = 154587,
            title = "Sousou no Frieren",
            coverUrl = "https://img/1.jpg",
            coverColor = 0xFFA1B2C3,
            format = "TV",
            episodes = 28,
            updatedAt = 100L,
        )
        dao.upsertShow(show)
        val stored = dao.getShow(154587)
        assertNotNull(stored)
        assertEquals(show, stored)
        assertEquals(1, dao.showCount())

        // Upsert again with the same mediaId: replaces, never duplicates.
        dao.upsertShow(show.copy(title = "Frieren (renamed)", updatedAt = 200L))
        assertEquals(1, dao.showCount())
        assertEquals("Frieren (renamed)", dao.getShow(154587)!!.title)
    }

    @Test
    fun C2_episodesAreOrderedAndUniquePerShowAndNumber() = runBlocking {
        dao.upsertShow(ShowEntity(mediaId = 154587, title = "Sousou no Frieren"))
        dao.upsertEpisodes(
            listOf(
                EpisodeEntity(154587, 3, "Ep 3"),
                EpisodeEntity(154587, 1, "The Journey's End"),
                EpisodeEntity(154587, 2, "The Blue Moonweed"),
            ),
        )
        assertEquals(listOf(1, 2, 3), dao.episodesFor(154587).map { it.number })
        assertEquals("The Journey's End", dao.observeEpisodes(154587).first().first().title)

        // Unique key is (mediaId, number) — mediaId is the show id. Re-insert replaces.
        dao.upsertEpisodes(listOf(EpisodeEntity(154587, 2, "The Blue Moonweed (revised)")))
        assertEquals(3, dao.episodeCount(154587))
        assertEquals("The Blue Moonweed (revised)", dao.episodesFor(154587)[1].title)

        // Same number under a different show is a separate row.
        dao.upsertShow(ShowEntity(mediaId = 2, title = "Other Show"))
        dao.upsertEpisodes(listOf(EpisodeEntity(2, 1, "Other Ep 1")))
        assertEquals(1, dao.episodeCount(2))
        assertEquals(3, dao.episodeCount(154587))
    }

    @Test
    fun C3_fileMappingRoundTripUniqueUriAndCleanRemap() = runBlocking {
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

        // Rematch updates the same row in place.
        assertEquals(1, dao.rematch("content://tree/Show/ep01.mkv", 43L, true, 30L))
        val rematched = dao.mappingForUri("content://tree/Show/ep01.mkv")!!
        assertEquals(43L, rematched.mediaId)
        assertTrue(rematched.viaOverride)
        assertEquals(30L, rematched.updatedAt)
        assertEquals(1, dao.observeMappings().first().size)
    }

    @Test
    fun C4_matchOverridePersistsAndIsFoundByNormalisedKey() = runBlocking {
        val store = OverrideStore(dao, clock = { 5L })
        store.save("[G] Show - 01 [1080p].mkv", mediaId = 77L)

        assertEquals(77L, store.lookup("[G] Show - 01 [1080p].mkv"))
        assertEquals(77L, store.lookup("Show - 01.mkv"))
        assertEquals(77L, store.lookup("SHOW_01.mp4"))
        assertEquals("show 01", dao.allOverrides().single().pattern)
        assertNull(store.lookup("Other Show - 01.mkv"))

        // Saving the same normalised key with a new mediaId replaces.
        store.save("show 01.mkv", mediaId = 88L)
        assertEquals(88L, store.lookup("[X] Show 01 (720p).mkv"))
        assertEquals(1, dao.allOverrides().size)

        store.remove("SHOW_01.mp4")
        assertNull(store.lookup("Show - 01.mkv"))
    }

    @Test
    fun C5_progressWriteReadOverwriteAndWatchedFlag() = runBlocking {
        dao.upsertProgress(
            ProgressEntity(mediaId = 154587, episode = 3, positionMs = 60_000, durationMs = 1_440_000, watched = false, updatedAt = 1L),
        )
        val first = dao.progressFor(154587, 3)!!
        assertEquals(60_000, first.positionMs)
        assertFalse(first.watched)

        // Update overwrites the same (mediaId, episode) row and flips watched.
        dao.upsertProgress(
            ProgressEntity(mediaId = 154587, episode = 3, positionMs = 1_300_000, durationMs = 1_440_000, watched = true, updatedAt = 2L),
        )
        val stored = dao.progressFor(154587, 3)!!
        assertEquals(1_300_000, stored.positionMs)
        assertTrue(stored.watched)
        assertEquals(1, dao.progressForMedia(154587).size)
        assertNull(dao.progressFor(154587, 4))
    }

    @Test
    fun C6_outboxDedupesLastWriteWinsAndDeletesAfterDrain() = runBlocking {
        outbox.upsert(OutboxEntity(mediaId = 154587, episode = 3, progress = 3, updatedAt = 1L))
        outbox.upsert(OutboxEntity(mediaId = 154587, episode = 3, progress = 10, updatedAt = 2L))
        outbox.upsert(OutboxEntity(mediaId = 154587, episode = 4, progress = 4, updatedAt = 3L))
        assertEquals(2, outbox.count())

        // Last write wins on (mediaId, episode).
        val ep3 = outbox.find(154587, 3)!!
        assertEquals(2L, ep3.updatedAt)
        assertEquals(10, ep3.progress)
        assertEquals(listOf(2L, 3L), outbox.all().map { it.updatedAt })

        // Drain: deleting the sent rows empties the queue.
        outbox.all().forEach { outbox.deleteById(it.id) }
        assertEquals(0, outbox.count())
        assertNull(outbox.find(154587, 3))
    }

    @Test
    fun C7_flowReEmitsOnInsertAndUpdate() = runBlocking {
        val seen = mutableListOf<List<ShowEntity>>()
        val job = launch(Dispatchers.IO) {
            dao.observeShows().collect { seen += it }
        }
        try {
            waitUntil { seen.isNotEmpty() }
            assertEquals(0, seen.first().size)

            dao.upsertShow(ShowEntity(mediaId = 1, title = "First"))
            waitUntil { seen.any { it.size == 1 && it[0].title == "First" } }

            dao.upsertShow(ShowEntity(mediaId = 1, title = "Renamed"))
            waitUntil { seen.any { it.size == 1 && it[0].title == "Renamed" } }
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun C8_deletingShowCascadesToEpisodes() = runBlocking {
        dao.upsertShow(ShowEntity(mediaId = 154587, title = "Sousou no Frieren"))
        dao.upsertEpisodes(listOf(EpisodeEntity(154587, 1), EpisodeEntity(154587, 2)))
        assertEquals(2, dao.episodeCount(154587))

        // Schema states onDelete = CASCADE: deleting the show deletes its episodes.
        assertEquals(1, dao.deleteShow(154587))
        assertEquals(0, dao.episodeCount(154587))
        assertNull(dao.getShow(154587))

        // Enforced: an episode without its show is rejected.
        var threw = false
        try {
            dao.upsertEpisodes(listOf(EpisodeEntity(mediaId = 999, number = 1)))
        } catch (e: SQLiteConstraintException) {
            threw = true
        }
        assertTrue("expected FK violation", threw)
    }

    @Test
    fun A5_overrideHitWinsBeforeAniListAndPersistsAcrossRescans() = runBlocking {
        val store = OverrideStore(dao, clock = { 1_000L })
        store.save("Show - 01.mkv", mediaId = 555L)
        val (t, calls) = tracker(listOf(AniListMedia(999, AniListTitle(romaji = "Show"))))
        val resolver = MatchResolver(store, t, Matcher())
        val parsed = ParsedMedia("Show", season = 1, episode = 1, resolution = null, group = null)

        val first = resolver.resolve("Show - 01.mkv", parsed)
        val second = resolver.resolve("[G] SHOW_01 [1080p].mkv", parsed) // next rescan, variant name

        assertTrue(first is MatchOutcome.AutoMatched)
        assertTrue(second is MatchOutcome.AutoMatched)
        assertEquals(555L, (first as MatchOutcome.AutoMatched).mediaId)
        assertTrue(first.viaOverride)
        assertNull(first.media)
        assertEquals(555L, (second as MatchOutcome.AutoMatched).mediaId)
        assertTrue(second.viaOverride)
        assertEquals(0, calls())
    }

    @Test
    fun A9_rescanReappliesOverrideWithoutDuplicateRows() = runBlocking {
        val store = OverrideStore(dao, clock = { 1_000L })
        store.save("Frieren - 07.mkv", mediaId = 154587L)
        val (t, calls) = tracker(emptyList())
        val importer = ScanImporter(dao, MatchResolver(store, t, Matcher()), clock = { 2_000L })
        val parsed = ParsedMedia("Frieren", season = 1, episode = 7, resolution = "1080p", group = "SubsPlease")
        val uri = "content://tree/Frieren/Frieren - 07.mkv"

        val first = importer.import(uri, "Frieren - 07.mkv", parsed)
        val second = importer.import(uri, "Frieren - 07.mkv", parsed) // rescan

        listOf(first, second).forEach { out ->
            assertTrue(out is MatchOutcome.AutoMatched)
            out as MatchOutcome.AutoMatched
            assertEquals(154587L, out.mediaId)
            assertTrue(out.viaOverride)
            assertEquals(7, out.episode)
        }
        assertEquals(0, calls()) // override hit both times -> no AniList call
        assertEquals(1, dao.observeMappings().first().size)
        assertEquals(1, dao.observeShows().first().size)
        assertEquals(1, dao.episodeCount(154587))
        val mapping = dao.mappingForUri(uri)!!
        assertEquals(154587L, mapping.mediaId)
        assertTrue(mapping.viaOverride)
        assertEquals(7, mapping.episode)
    }

    @Test
    fun D1_scanImporterStoresParsedFieldsAndAniListMatch() = runBlocking {
        val store = OverrideStore(dao, clock = { 1L })
        val (t, calls) = tracker(listOf(AniListMedia(154587, AniListTitle(romaji = "Sousou no Frieren"), format = "TV", episodes = 28)))
        val importer = ScanImporter(
            dao,
            MatchResolver(store, t, Matcher()),
            clock = { 3_000L },
        )
        val parsed = ParsedMedia("Frieren", season = 2, episode = 7, resolution = "1080p", group = "SubsPlease")
        val uri = "content://tree/Frieren/[SubsPlease] Frieren S2 - 07 [1080p].mkv"

        val out = importer.import(uri, "[SubsPlease] Frieren S2 - 07 [1080p].mkv", parsed)

        assertTrue(out is MatchOutcome.AutoMatched)
        out as MatchOutcome.AutoMatched
        assertEquals(154587L, out.mediaId)
        assertEquals(7, out.episode)
        assertEquals(1, calls())
        val mapping = dao.mappingForUri(uri)!!
        assertEquals("Frieren", mapping.parsedTitle)
        assertEquals(2, mapping.season)
        assertEquals(7, mapping.episode)
        assertEquals("Frieren", parsed.title)
        assertEquals("1080p", parsed.resolution)
        assertEquals("SubsPlease", parsed.group)
        val show = dao.getShow(154587)!!
        assertEquals("Sousou no Frieren", show.title)
        assertEquals(1, dao.episodeCount(154587))
        assertEquals(7, dao.episodesFor(154587).single().number)
    }

    @Test
    fun A4_unmatchedFileStaysPendingInMappings() = runBlocking {
        val store = OverrideStore(dao, clock = { 1L })
        val (t, calls) = tracker(emptyList())
        val importer = ScanImporter(dao, MatchResolver(store, t, Matcher()), clock = { 4_000L })
        val parsed = ParsedMedia("Unknown Show", season = 1, episode = 2, resolution = null, group = null)
        val uri = "content://tree/Unknown/Unknown Show - 02.mkv"

        val out = importer.import(uri, "Unknown Show - 02.mkv", parsed)

        assertTrue(out is MatchOutcome.Review)
        assertEquals(MatchOutcome.Review.Reason.NO_RESULTS, (out as MatchOutcome.Review).reason)
        assertEquals(1, calls())
        val mapping = dao.mappingForUri(uri)
        assertNotNull("file must not be dropped", mapping)
        assertNull(mapping!!.mediaId)
        assertEquals("Unknown Show", mapping.parsedTitle)
        assertEquals(0, dao.showCount())
    }
}
