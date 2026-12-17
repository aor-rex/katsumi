package dev.katsumi.data.playback

import dev.katsumi.data.db.OutboxEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Wave 4: the "sync right after a new progress save" hook. [KickingPlaybackStore]
 * runs the kick callback once per successful saveProgress and never on reads or
 * on a failed write, so the player kicks the outbox drain after each write.
 */
class PlaybackKickHookTest {

    private class RecordingStore(private val failWrites: Boolean = false) : PlaybackStore {
        val saved = mutableListOf<Pair<EpisodeProgress, OutboxEntity>>()
        var reads = 0

        override suspend fun getProgress(mediaId: Long, episode: Int): EpisodeProgress? {
            reads++
            return null
        }

        override suspend fun saveProgress(progress: EpisodeProgress, outbox: OutboxEntity) {
            if (failWrites) error("disk full")
            saved += progress to outbox
        }

        override suspend fun totalEpisodes(mediaId: Long): Int? {
            reads++
            return 12
        }
    }

    private fun progress(episode: Int = 3) =
        EpisodeProgress(154587L, episode, 300_000L, 1_440_000L, watched = false, updatedAt = 7L)

    @Test
    fun W4K1_saveProgressWritesThroughAndKicksOnce() = runBlocking {
        val delegate = RecordingStore()
        var kicks = 0
        val store = KickingPlaybackStore(delegate) { kicks++ }
        val p = progress()
        val row = PlaybackPolicy.outboxFor(p, episodeTotal = 12)

        store.saveProgress(p, row)

        assertEquals(1, kicks)
        assertEquals(1, delegate.saved.size)
        assertEquals(p, delegate.saved.single().first)
        assertEquals(row, delegate.saved.single().second)
    }

    @Test
    fun W4K2_readsDoNotKick() = runBlocking {
        val delegate = RecordingStore()
        var kicks = 0
        val store = KickingPlaybackStore(delegate) { kicks++ }

        store.getProgress(154587L, 3)
        store.totalEpisodes(154587L)
        store.getProgress(154587L, 4)

        assertEquals(0, kicks)
        assertEquals(3, delegate.reads)
    }

    @Test
    fun W4K3_failedSaveDoesNotKick() = runBlocking {
        val delegate = RecordingStore(failWrites = true)
        var kicks = 0
        val store = KickingPlaybackStore(delegate) { kicks++ }
        val p = progress()

        val error = runCatching { store.saveProgress(p, PlaybackPolicy.outboxFor(p, 12)) }.exceptionOrNull()

        assertEquals("disk full", error?.message)
        assertEquals(0, kicks)
    }
}
