package dev.katsumi.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.katsumi.data.anilist.AniListCover
import dev.katsumi.data.anilist.AniListError
import dev.katsumi.data.anilist.AniListListEntry
import dev.katsumi.data.anilist.AniListMedia
import dev.katsumi.data.anilist.AniListSyncApi
import dev.katsumi.data.anilist.AniListTitle
import dev.katsumi.data.anilist.AniListViewer
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.db.KatsumiDatabase
import dev.katsumi.data.db.LibraryDao
import dev.katsumi.data.db.OutboxDao
import dev.katsumi.data.db.OutboxEntity
import dev.katsumi.data.db.ProgressEntity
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
 * Wave 5 two-way sync (Robolectric SDK 33, in-memory Room): newest change wins.
 * Remote newer -> applied to Room (card / episode list / Continue), local newer
 * / tie / unknown time -> local kept; applying remote enqueues NO outbox row;
 * a pending outbox row older than remote is replaced and removed; offline pull
 * leaves local data intact.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TwoWaySyncTest {
    private lateinit var db: KatsumiDatabase
    private lateinit var dao: LibraryDao
    private lateinit var outbox: OutboxDao
    private lateinit var syncer: TwoWaySyncer
    private var now = 100_000L

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, KatsumiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.libraryDao()
        outbox = db.outboxDao()
        syncer = TwoWaySyncer(dao, outbox, clock = { now })
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seedShow(mediaId: Long = 154587L, episodes: Int = 12) {
        dao.upsertShow(
            ShowEntity(
                mediaId = mediaId,
                title = "Frieren",
                format = "TV",
                episodes = episodes,
                updatedAt = 1L,
            ),
        )
        dao.upsertEpisodes((1..episodes).map { dev.katsumi.data.db.EpisodeEntity(mediaId = mediaId, number = it) })
    }

    private suspend fun localProgress(mediaId: Long = 154587L, episode: Int, watched: Boolean, positionMs: Long = 0L, at: Long) {
        dao.upsertProgress(
            ProgressEntity(
                mediaId = mediaId,
                episode = episode,
                positionMs = positionMs,
                durationMs = 1_440_000L,
                watched = watched,
                updatedAt = at,
            ),
        )
    }

    private fun entry(
        mediaId: Long = 154587L,
        progress: Int,
        updatedAtSeconds: Long? = 50L,
        episodes: Int? = 12,
    ) = AniListListEntry(
        mediaId = mediaId,
        status = "CURRENT",
        progress = progress,
        updatedAt = updatedAtSeconds,
        media = AniListMedia(
            id = mediaId,
            title = AniListTitle(romaji = "Sousou no Frieren"),
            format = "TV",
            episodes = episodes,
            seasonYear = 2023,
            coverImage = AniListCover(large = "https://img/$mediaId.jpg", color = "#42275b"),
        ),
    )

    @Test
    fun W5T1_remoteNewerIsAppliedToRoomAndShowCard() = runBlocking {
        seedShow()
        localProgress(episode = 1, watched = true, at = 1_000L)
        localProgress(episode = 2, watched = true, at = 1_000L)

        val result = syncer.applyRemote(listOf(entry(progress = 5, updatedAtSeconds = 50L))) // 50_000 ms

        assertEquals(1, result.applied)
        assertEquals(0, result.keptLocal)
        for (n in 1..5) {
            val p = dao.progressFor(154587L, n)!!
            assertTrue("ep $n watched", p.watched)
            assertEquals(50_000L, p.updatedAt)
        }
        assertNull(dao.progressFor(154587L, 6))
        val card = dao.observeShowCards().first().single()
        assertEquals(5, card.watchedEpisodes)
        assertEquals(5, card.currentEpisode)
    }

    @Test
    fun W5T2_remoteNewerUpdatesEpisodeListAndContinue() = runBlocking {
        seedShow()
        localProgress(episode = 3, watched = false, positionMs = 300_000L, at = 1_000L)
        assertNotNull(dao.observeContinueRow().first()) // ep 3 in progress locally

        val result = syncer.applyRemote(listOf(entry(progress = 4, updatedAtSeconds = 50L)))
        assertEquals(1, result.applied)

        val ep3 = dao.progressFor(154587L, 3)!!
        assertTrue(ep3.watched)
        assertEquals(0L, ep3.positionMs)
        assertTrue(dao.progressFor(154587L, 4)!!.watched)
        // Continue tab no longer shows the remote-watched episode
        assertNull(dao.observeContinueRow().first())
    }

    @Test
    fun W5T3_localNewerIsKept() = runBlocking {
        seedShow()
        localProgress(episode = 1, watched = true, at = 60_000L)
        localProgress(episode = 2, watched = false, positionMs = 100_000L, at = 60_000L)

        val result = syncer.applyRemote(listOf(entry(progress = 5, updatedAtSeconds = 50L))) // remote 50_000 < local 60_000

        assertEquals(0, result.applied)
        assertEquals(1, result.keptLocal)
        assertEquals(false, dao.progressFor(154587L, 2)!!.watched)
        assertEquals(100_000L, dao.progressFor(154587L, 2)!!.positionMs)
        assertNull(dao.progressFor(154587L, 5))
    }

    @Test
    fun W5T4_tieKeepsLocal() = runBlocking {
        seedShow()
        localProgress(episode = 1, watched = true, at = 50_000L)
        localProgress(episode = 2, watched = false, positionMs = 1_000L, at = 50_000L)

        val result = syncer.applyRemote(listOf(entry(progress = 4, updatedAtSeconds = 50L))) // remote 50_000 == local 50_000

        assertEquals(0, result.applied)
        assertEquals(1, result.keptLocal)
        assertEquals(false, dao.progressFor(154587L, 2)!!.watched)
        assertNull(dao.progressFor(154587L, 4))
    }

    @Test
    fun W5T5_unknownRemoteTimeKeepsLocal() = runBlocking {
        seedShow()
        localProgress(episode = 1, watched = true, at = 1_000L)

        val result = syncer.applyRemote(listOf(entry(progress = 4, updatedAtSeconds = null)))

        assertEquals(0, result.applied)
        assertEquals(1, result.keptUnknownTime)
        assertEquals(1, dao.progressForMedia(154587L).count { it.watched })
        assertNull(dao.progressFor(154587L, 4))

        // updatedAt = 0 is treated as unknown too
        val zero = syncer.applyRemote(listOf(entry(progress = 4, updatedAtSeconds = 0L)))
        assertEquals(0, zero.applied)
        assertEquals(1, zero.keptUnknownTime)
    }

    @Test
    fun W5T6_applyingRemoteEnqueuesNoOutboxRow() = runBlocking {
        seedShow()
        assertEquals(0, outbox.count())

        val result = syncer.applyRemote(listOf(entry(progress = 6, updatedAtSeconds = 50L)))

        assertEquals(1, result.applied)
        assertEquals(0, result.outboxCleared)
        assertEquals(0, outbox.count())
        assertTrue(dao.progressFor(154587L, 6)!!.watched)
    }

    @Test
    fun W5T7_pendingOutboxOlderThanRemoteIsReplacedAndRemoved() = runBlocking {
        seedShow()
        localProgress(episode = 1, watched = true, at = 20_000L)
        localProgress(episode = 2, watched = false, positionMs = 500_000L, at = 20_000L)
        outbox.upsert(
            OutboxEntity(mediaId = 154587L, episode = 2, status = "CURRENT", progress = 1, updatedAt = 20_000L, attempts = 0),
        )

        val result = syncer.applyRemote(listOf(entry(progress = 4, updatedAtSeconds = 50L)))

        assertEquals(1, result.applied)
        assertEquals(1, result.outboxCleared)
        assertEquals(0, outbox.count())
        for (n in 1..4) assertTrue(dao.progressFor(154587L, n)!!.watched)
        assertEquals(0L, dao.progressFor(154587L, 2)!!.positionMs)
    }

    @Test
    fun W5T8_pendingOutboxNewerThanRemoteIsNotOverwritten() = runBlocking {
        seedShow()
        localProgress(episode = 1, watched = true, at = 80_000L)
        localProgress(episode = 2, watched = false, positionMs = 500_000L, at = 80_000L)
        outbox.upsert(
            OutboxEntity(mediaId = 154587L, episode = 2, status = "CURRENT", progress = 1, updatedAt = 80_000L, attempts = 0),
        )

        val result = syncer.applyRemote(listOf(entry(progress = 4, updatedAtSeconds = 50L))) // remote 50_000 < pending 80_000

        assertEquals(0, result.applied)
        assertEquals(1, result.keptLocal)
        assertEquals(1, outbox.count()) // pending local change stays queued for the drain
        assertEquals(80_000L, outbox.find(154587L, 2)!!.updatedAt)
        assertFalse(dao.progressFor(154587L, 2)!!.watched)
        assertEquals(500_000L, dao.progressFor(154587L, 2)!!.positionMs)
        assertNull(dao.progressFor(154587L, 4))
    }

    @Test
    fun W5T9_newShowFromRemoteIsAddedWithProgress() = runBlocking {
        val result = syncer.applyRemote(listOf(entry(mediaId = 21L, progress = 3, updatedAtSeconds = 50L, episodes = 12)))

        assertEquals(1, result.added)
        assertEquals(1, result.applied)
        assertEquals("Sousou no Frieren", dao.getShow(21L)!!.title)
        assertEquals(12, dao.episodesFor(21L).size)
        assertTrue(dao.progressFor(21L, 3)!!.watched)
        assertNull(dao.progressFor(21L, 4))
        assertEquals(0, outbox.count())
    }

    @Test
    fun W5T11_remoteWinKeepsPausedEpisodeResumeSpot() = runBlocking {
        seedShow()
        localProgress(episode = 1, watched = true, at = 20_000L)
        localProgress(episode = 3, watched = false, positionMs = 300_000L, at = 20_000L)
        outbox.upsert(
            OutboxEntity(mediaId = 154587L, episode = 3, status = "CURRENT", progress = 2, updatedAt = 20_000L),
        )

        // Remote wins with progress 2: eps 1-2 completed, ep 3 is beyond it and paused locally.
        val result = syncer.applyRemote(listOf(entry(progress = 2, updatedAtSeconds = 50L)))

        assertEquals(1, result.applied)
        assertEquals(1, result.outboxCleared)
        assertEquals(0, outbox.count())
        for (n in 1..2) {
            val p = dao.progressFor(154587L, n)!!
            assertTrue("ep $n watched", p.watched)
            assertEquals(0L, p.positionMs)
        }
        val ep3 = dao.progressFor(154587L, 3)!!
        assertFalse("paused ep 3 must stay unwatched", ep3.watched)
        assertEquals("resume position survives the remote win", 300_000L, ep3.positionMs)
        assertEquals(1_440_000L, ep3.durationMs)
        assertEquals(50_000L, ep3.updatedAt)
        assertNull(dao.progressFor(154587L, 4))

        // Card counts only completed episodes; Continue still offers the paused episode.
        val card = dao.observeShowCards().first().single()
        assertEquals(2, card.watchedEpisodes)
        assertEquals(3, card.currentEpisode)
        val cont = dao.observeContinueRow().first()!!
        assertEquals(3, cont.episode)
        assertEquals(300_000L, cont.positionMs)

        // Same remote entry again is a tie now: nothing re-applied, resume spot intact.
        val again = syncer.applyRemote(listOf(entry(progress = 2, updatedAtSeconds = 50L)))
        assertEquals(0, again.applied)
        assertEquals(1, again.keptLocal)
        assertEquals(300_000L, dao.progressFor(154587L, 3)!!.positionMs)
    }

    @Test
    fun W5T12_remoteWinClearsLocallyWatchedEpisodeBeyondProgress() = runBlocking {
        seedShow()
        localProgress(episode = 1, watched = true, at = 20_000L)
        localProgress(episode = 5, watched = true, positionMs = 0L, at = 20_000L)

        val result = syncer.applyRemote(listOf(entry(progress = 2, updatedAtSeconds = 50L)))

        assertEquals(1, result.applied)
        val ep5 = dao.progressFor(154587L, 5)!!
        assertFalse("remote progress wins for completed episodes", ep5.watched)
        assertEquals(0L, ep5.positionMs)
        assertEquals(2, dao.observeShowCards().first().single().watchedEpisodes)
        assertNull(dao.observeContinueRow().first())
    }

    @Test
    fun W5T13_slowDeviceClockDoesNotLetStaleRemoteWin() = runBlocking {
        val day = 24L * 60 * 60 * 1000
        val slow = TwoWaySyncer(dao, outbox, clock = { now }, serverOffsetMs = { day })
        seedShow()
        // Device clock 1 day slow: this local write really happened after the remote change.
        localProgress(episode = 1, watched = true, at = 1_000L)
        localProgress(episode = 2, watched = false, positionMs = 50_000L, at = 1_000L)

        val result = slow.applyRemote(listOf(entry(progress = 5, updatedAtSeconds = 50L)))

        assertEquals(0, result.applied)
        assertEquals(1, result.keptLocal)
        assertNull(dao.progressFor(154587L, 5))
        assertEquals(50_000L, dao.progressFor(154587L, 2)!!.positionMs)
    }

    @Test
    fun W5T14_fastDeviceClockStillAppliesNewerRemoteAndStampsDeviceTime() = runBlocking {
        val day = 24L * 60 * 60 * 1000
        val fast = TwoWaySyncer(dao, outbox, clock = { now }, serverOffsetMs = { -day })
        seedShow()
        // Device clock 1 day fast: local write at device 90_000_000 = server 3_600_000.
        localProgress(episode = 1, watched = true, at = 90_000_000L)

        // Remote change at server 3_650_000 (50 s after the local write) is newer.
        val result = fast.applyRemote(listOf(entry(progress = 4, updatedAtSeconds = 3_650L)))

        assertEquals(1, result.applied)
        for (n in 1..4) {
            val p = dao.progressFor(154587L, n)!!
            assertTrue("ep $n watched", p.watched)
            assertEquals(0L, p.positionMs)
            assertEquals("stored in device time", 3_650_000L + day, p.updatedAt)
        }
    }

    @Test
    fun W5T15_remoteWithinToleranceIsATieLocalKept() = runBlocking {
        seedShow()
        localProgress(episode = 1, watched = true, at = 50_000L)

        // Remote newer by 3 s (< 5 s tolerance): tie, local kept.
        val tie = syncer.applyRemote(listOf(entry(progress = 4, updatedAtSeconds = 53L)))
        assertEquals(0, tie.applied)
        assertEquals(1, tie.keptLocal)
        assertNull(dao.progressFor(154587L, 4))

        // Remote newer by 6 s (> tolerance): applied.
        val win = syncer.applyRemote(listOf(entry(progress = 4, updatedAtSeconds = 56L)))
        assertEquals(1, win.applied)
        assertTrue(dao.progressFor(154587L, 4)!!.watched)
    }

    @Test
    fun W5T10_offlinePullFailureLeavesLocalDataIntact() = runBlocking {
        seedShow()
        localProgress(episode = 1, watched = true, at = 1_000L)
        outbox.upsert(OutboxEntity(mediaId = 154587L, episode = 2, status = "CURRENT", progress = 1, updatedAt = 2_000L))

        val api = object : AniListSyncApi {
            override suspend fun viewer(token: String) = ApiResult.Success(AniListViewer(1L, "Rex"))
            override suspend fun mediaList(userId: Long, token: String): ApiResult<List<AniListListEntry>> =
                ApiResult.Failure(AniListError.Network("offline"))
            override suspend fun saveEntry(token: String, mediaId: Long, progress: Int, status: String) =
                ApiResult.Failure(AniListError.Network("offline"))
        }
        val repuller = ListRepuller(api, AniListSeeder(dao), syncer)

        val outcome = repuller.repull(1L, "token")

        assertTrue(outcome is RepullOutcome.Failed)
        assertEquals(1, dao.progressForMedia(154587L).size)
        assertTrue(dao.progressFor(154587L, 1)!!.watched)
        assertEquals(1, outbox.count())
        assertEquals(1, dao.showCount())
    }
}
