package dev.katsumi.data.playback

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.katsumi.data.db.FileMappingEntity
import dev.katsumi.data.db.KatsumiDatabase
import dev.katsumi.data.db.LibraryDao
import dev.katsumi.data.db.OutboxDao
import dev.katsumi.data.db.ShowEntity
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
 * Wave 3 Room round-trips (Robolectric SDK 33, in-memory Room):
 * progress + outbox rows written by playback, outbox idempotency by
 * (mediaId, episode) with last-write-wins, Continue row carries the file uri.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RoomPlaybackStoreTest {
    private lateinit var db: KatsumiDatabase
    private lateinit var dao: LibraryDao
    private lateinit var outbox: OutboxDao
    private lateinit var store: RoomPlaybackStore

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, KatsumiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.libraryDao()
        outbox = db.outboxDao()
        store = RoomPlaybackStore(dao, outbox)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun W3D1_progressAndOutboxRoundTrip() = runBlocking {
        val progress = EpisodeProgress(154587L, 5, 120_000L, 1_440_000L, watched = false, updatedAt = 10L)
        val row = PlaybackPolicy.outboxFor(progress, episodeTotal = 12)
        store.saveProgress(progress, row)

        val read = store.getProgress(154587L, 5)
        assertEquals(progress, read)
        val o = outbox.find(154587L, 5)
        assertNotNull(o)
        assertEquals("CURRENT", o!!.status)
        assertEquals(4, o.progress)
        assertEquals(10L, o.updatedAt)
    }

    @Test
    fun W3D2_outboxIdempotentByMediaIdEpisodeLastWriteWins() = runBlocking {
        val first = EpisodeProgress(154587L, 5, 100_000L, 1_440_000L, watched = false, updatedAt = 1L)
        val second = EpisodeProgress(154587L, 5, 1_300_000L, 1_440_000L, watched = true, updatedAt = 2L)
        store.saveProgress(first, PlaybackPolicy.outboxFor(first, 12))
        store.saveProgress(second, PlaybackPolicy.outboxFor(second, 12))
        store.saveProgress(
            EpisodeProgress(154587L, 6, 50_000L, 1_440_000L, watched = false, updatedAt = 3L),
            PlaybackPolicy.outboxFor(EpisodeProgress(154587L, 6, 50_000L, 1_440_000L, updatedAt = 3L), 12),
        )

        assertEquals(2, outbox.count())
        val ep5 = outbox.find(154587L, 5)!!
        assertEquals(5, ep5.progress)
        assertEquals(2L, ep5.updatedAt)
        assertEquals("CURRENT", ep5.status)
        val stored = store.getProgress(154587L, 5)!!
        assertTrue(stored.watched)
        assertEquals(1_300_000L, stored.positionMs)
        assertEquals(5, outbox.find(154587L, 6)!!.progress)
    }

    @Test
    fun W3D3_totalEpisodesComesFromTheShowRow() = runBlocking {
        assertNull(store.totalEpisodes(77L))
        dao.upsertShow(ShowEntity(mediaId = 77L, title = "Some Show", episodes = 24, updatedAt = 1L))
        assertEquals(24, store.totalEpisodes(77L))
    }

    @Test
    fun W3D4_watchedFlagRoundTrips() = runBlocking {
        val p = EpisodeProgress(9L, 1, 1_440_000L, 1_440_000L, watched = true, updatedAt = 5L)
        store.saveProgress(p, PlaybackPolicy.outboxFor(p, 1))
        assertTrue(store.getProgress(9L, 1)!!.watched)
        assertEquals("COMPLETED", outbox.find(9L, 1)!!.status)
        assertEquals(1, outbox.find(9L, 1)!!.progress)
    }

    @Test
    fun W3D5_continueRowCarriesFileUri() = runBlocking {
        dao.upsertShow(ShowEntity(mediaId = 154587L, title = "Frieren", episodes = 28, updatedAt = 1L))
        dao.upsertMapping(
            FileMappingEntity(
                fileUri = "content://docs/frieren-15.mkv",
                fileName = "frieren-15.mkv",
                parsedTitle = "Frieren",
                season = 1,
                episode = 15,
                mediaId = 154587L,
                updatedAt = 1L,
            ),
        )
        val p = EpisodeProgress(154587L, 15, 300_000L, 1_440_000L, watched = false, updatedAt = 2L)
        store.saveProgress(p, PlaybackPolicy.outboxFor(p, 28))

        val row = dao.observeContinueRow().first()
        assertNotNull(row)
        assertEquals("content://docs/frieren-15.mkv", row!!.fileUri)
        assertEquals("frieren-15.mkv", row.fileName)
        assertFalse(row.durationMs == 0L)
    }
}
