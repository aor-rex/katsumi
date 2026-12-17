package dev.katsumi.data.sync

import dev.katsumi.data.anilist.AniListListEntry
import dev.katsumi.data.anilist.AniListSyncApi
import dev.katsumi.data.anilist.AniListViewer
import dev.katsumi.data.anilist.AniListError
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.db.OutboxEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeOutboxQueue : OutboxQueue {
    private val rows = mutableListOf<OutboxEntity>()
    private var nextId = 1L

    override suspend fun all(): List<OutboxEntity> = rows.sortedBy { it.updatedAt }

    override suspend fun deleteById(id: Long) {
        rows.removeAll { it.id == id }
    }

    override suspend fun upsert(entry: OutboxEntity): Long {
        rows.removeAll { it.mediaId == entry.mediaId && it.episode == entry.episode }
        val id = if (entry.id != 0L) entry.id else nextId++
        rows += entry.copy(id = id)
        return id
    }

    fun rows(): List<OutboxEntity> = rows.toList()
}

private class FakeSyncApi(private val failures: Int = 0) : AniListSyncApi {
    val calls = mutableListOf<Triple<Long, Int, String>>()
    val applied = mutableMapOf<Long, Pair<Int, String>>()
    private var failuresLeft = failures

    override suspend fun saveEntry(token: String, mediaId: Long, progress: Int, status: String): ApiResult<Unit> {
        calls += Triple(mediaId, progress, status)
        if (failuresLeft > 0) {
            failuresLeft--
            return ApiResult.Failure(AniListError.Network("offline"))
        }
        applied[mediaId] = progress to status
        return ApiResult.Success(Unit)
    }

    override suspend fun viewer(token: String): ApiResult<AniListViewer> =
        ApiResult.Failure(AniListError.Network("offline"))

    override suspend fun mediaList(userId: Long, token: String): ApiResult<List<AniListListEntry>> =
        ApiResult.Failure(AniListError.Network("offline"))
}

/**
 * Wave 4 outbox drain (wave-3-4-gate-plan.md): idempotent by mediaId+episode,
 * last-write-wins, exponential backoff on virtual time, no request storm,
 * silent when signed out or offline.
 */
class OutboxSyncerTest {
    private var now = 1_700_000_000_000L

    private fun syncer(queue: FakeOutboxQueue, api: FakeSyncApi, token: String? = "tok") =
        OutboxSyncer(queue = queue, api = api, tokenProvider = { token }, clock = { now })

    @Test
    fun W4S1_drainsEachRowAndDeletesIt() = runTest {
        val queue = FakeOutboxQueue()
        queue.upsert(OutboxEntity(mediaId = 154587, episode = 5, status = "CURRENT", progress = 5, updatedAt = 1L))
        queue.upsert(OutboxEntity(mediaId = 154587, episode = 6, status = "CURRENT", progress = 6, updatedAt = 2L))
        val api = FakeSyncApi()
        val result = syncer(queue, api).drain()
        assertEquals(DrainOutcome.DONE, result.outcome)
        assertEquals(2, result.sent)
        assertEquals(0, result.remaining)
        assertTrue(queue.rows().isEmpty())
        assertEquals(listOf(Triple(154587L, 5, "CURRENT"), Triple(154587L, 6, "CURRENT")), api.calls)
        assertEquals(6 to "CURRENT", api.applied[154587L])
    }

    @Test
    fun W4S2_deliveringTheSameEntryTwiceAppliesOnce() = runTest {
        val queue = FakeOutboxQueue()
        val api = FakeSyncApi()
        val entry = OutboxEntity(mediaId = 154587, episode = 5, status = "CURRENT", progress = 5, updatedAt = 1L)
        queue.upsert(entry)
        syncer(queue, api).drain()
        assertEquals(1, api.applied.size)
        assertEquals(5 to "CURRENT", api.applied[154587L])

        // Simulate a crash after the server applied the entry but before the row was deleted:
        // the same outbox entry is delivered again.
        queue.upsert(entry)
        syncer(queue, api).drain()
        assertEquals(2, api.calls.size)
        assertEquals(1, api.applied.size) // one server-side list entry, same state
        assertEquals(5 to "CURRENT", api.applied[154587L])
        assertTrue(queue.rows().isEmpty())
    }

    @Test
    fun W4S3_failureStopsTheRunAndBackoffGrowsOnVirtualTime() = runTest {
        // Multiple rows: one failure stops the run, later rows are untouched this time (no storm)
        val queue = FakeOutboxQueue()
        queue.upsert(OutboxEntity(mediaId = 1, episode = 1, progress = 1, updatedAt = 1L))
        queue.upsert(OutboxEntity(mediaId = 2, episode = 1, progress = 1, updatedAt = 2L))
        queue.upsert(OutboxEntity(mediaId = 3, episode = 1, progress = 1, updatedAt = 3L))
        val api = FakeSyncApi(failures = 100)
        val r1 = syncer(queue, api).drain()
        assertEquals(DrainOutcome.RETRY, r1.outcome)
        assertEquals(1, api.calls.size) // stops after the first failure: no storm
        assertEquals(1, queue.rows().first { it.mediaId == 1L }.attempts)
        assertEquals(0, queue.rows().first { it.mediaId == 2L }.attempts)
        assertEquals(0, queue.rows().first { it.mediaId == 3L }.attempts)

        // Single row: repeated failures happen only when the backoff says so (virtual time)
        val base = 1_700_000_000_000L
        val single = FakeOutboxQueue()
        single.upsert(OutboxEntity(mediaId = 9, episode = 1, progress = 1, updatedAt = 1L))
        val failApi = FakeSyncApi(failures = 100)
        val backoff = syncer(single, failApi)

        val first = backoff.drain()
        assertEquals(DrainOutcome.RETRY, first.outcome)
        assertEquals(1, failApi.calls.size)
        assertEquals(1, single.rows().single().attempts)
        val retryAt1 = OutboxBackoff.nextAttemptAtMs(now, 0) // first retry waits 30 s

        now = retryAt1
        val second = backoff.drain()
        assertEquals(DrainOutcome.RETRY, second.outcome)
        assertEquals(2, failApi.calls.size)
        assertEquals(2, single.rows().single().attempts)
        val retryAt2 = OutboxBackoff.nextAttemptAtMs(now, 1) // second retry waits 60 s

        now = retryAt2
        val third = backoff.drain()
        assertEquals(DrainOutcome.RETRY, third.outcome)
        assertEquals(3, failApi.calls.size)
        assertEquals(3, single.rows().single().attempts)
        assertTrue(failApi.calls.size <= 4) // never more than one request per drain

        // Backoff schedule on the virtual clock: 30 s, 60 s, 120 s
        assertEquals(base + 30_000L, retryAt1)
        assertEquals(base + 30_000L + 60_000L, retryAt2)
        assertEquals(base + 30_000L + 60_000L + 120_000L, OutboxBackoff.nextAttemptAtMs(now, 2)) // third retry waits 120 s
    }

    @Test
    fun W4S4_rowsAtMaxAttemptsAreSkippedButOtherRowsDrain() = runTest {
        val queue = FakeOutboxQueue()
        queue.upsert(
            OutboxEntity(
                mediaId = 1,
                episode = 1,
                progress = 1,
                updatedAt = 1L,
                attempts = OutboxBackoff.MAX_ATTEMPTS,
            ),
        )
        queue.upsert(OutboxEntity(mediaId = 2, episode = 1, progress = 1, updatedAt = 2L))
        val api = FakeSyncApi()
        val result = syncer(queue, api).drain()
        assertEquals(DrainOutcome.DONE, result.outcome)
        assertEquals(listOf(Triple(2L, 1, "CURRENT")), api.calls)
        assertEquals(1, queue.rows().size)
        assertEquals(1L, queue.rows().single().mediaId)
        assertEquals(0, result.remaining)
    }

    @Test
    fun W4S5_lastWriteWinsNewerProgressReplacesPendingRowAndResetsAttempts() = runTest {
        val queue = FakeOutboxQueue()
        queue.upsert(OutboxEntity(mediaId = 154587, episode = 5, progress = 4, updatedAt = 1L, attempts = 2))
        // Newer write from playback: same (mediaId, episode), newer progress, fresh attempts
        queue.upsert(OutboxEntity(mediaId = 154587, episode = 5, progress = 5, updatedAt = 2L, attempts = 0))
        assertEquals(1, queue.rows().size)

        val api = FakeSyncApi()
        val result = syncer(queue, api).drain()
        assertEquals(DrainOutcome.DONE, result.outcome)
        assertEquals(listOf(Triple(154587L, 5, "CURRENT")), api.calls)
        assertEquals(5 to "CURRENT", api.applied[154587L])
        assertTrue(queue.rows().isEmpty())
    }

    @Test
    fun W4S6_signedOutLeavesRowsUntouchedAndMakesNoCalls() = runTest {
        val queue = FakeOutboxQueue()
        queue.upsert(OutboxEntity(mediaId = 1, episode = 1, progress = 1, updatedAt = 1L))
        val api = FakeSyncApi()
        val result = OutboxSyncer(queue, api, tokenProvider = { null }, clock = { now }).drain()
        assertEquals(DrainOutcome.EMPTY, result.outcome)
        assertTrue(api.calls.isEmpty())
        assertEquals(1, queue.rows().size)
        assertEquals(0, queue.rows().single().attempts)
    }

    @Test
    fun W4S7_networkFailureIsSilentAndKeepsTheRow() = runTest {
        val queue = FakeOutboxQueue()
        queue.upsert(OutboxEntity(mediaId = 1, episode = 1, progress = 1, updatedAt = 1L))
        val api = FakeSyncApi(failures = 1)
        val result = syncer(queue, api).drain()
        assertEquals(DrainOutcome.RETRY, result.outcome)
        assertEquals(1, result.failed)
        val row = queue.rows().single()
        assertEquals(1, row.attempts)
        assertEquals(1L, row.mediaId)
        // next drain succeeds and clears it
        val apiOk = FakeSyncApi()
        val ok = syncer(queue, apiOk).drain()
        assertEquals(DrainOutcome.DONE, ok.outcome)
        assertTrue(queue.rows().isEmpty())
        assertNotNull(apiOk.applied[1L])
        assertNull(apiOk.applied[999L])
    }

    @Test
    fun W4S8_backoffScheduleIsExponentialAndCapped() {
        assertEquals(30L, OutboxBackoff.delaySeconds(0))
        assertEquals(60L, OutboxBackoff.delaySeconds(1))
        assertEquals(120L, OutboxBackoff.delaySeconds(2))
        assertEquals(240L, OutboxBackoff.delaySeconds(3))
        assertEquals(480L, OutboxBackoff.delaySeconds(4))
        assertEquals(960L, OutboxBackoff.delaySeconds(5))
        assertEquals(1920L, OutboxBackoff.delaySeconds(6))
        assertEquals(3840L, OutboxBackoff.delaySeconds(7))
        assertEquals(OutboxBackoff.MAX_SECONDS, OutboxBackoff.delaySeconds(20))
        assertEquals(21_600L, OutboxBackoff.MAX_SECONDS)
        assertEquals(30_000L, OutboxBackoff.nextAttemptAtMs(0L, 0))
        assertEquals(1_000L + 120_000L, OutboxBackoff.nextAttemptAtMs(1_000L, 2))
    }

    @Test
    fun W4S9_zeroProgressRowIsDroppedWithoutApiCall() = runTest {
        val queue = FakeOutboxQueue()
        queue.upsert(OutboxEntity(mediaId = 154587, episode = 1, status = "CURRENT", progress = 0, updatedAt = 1L))
        queue.upsert(OutboxEntity(mediaId = 154587, episode = 6, status = "CURRENT", progress = 6, updatedAt = 2L))
        val api = FakeSyncApi()
        val result = syncer(queue, api).drain()
        assertEquals(DrainOutcome.DONE, result.outcome)
        assertEquals(1, result.sent)
        assertEquals(0, result.remaining)
        assertEquals(listOf(Triple(154587L, 6, "CURRENT")), api.calls)
        assertNull(api.applied[154587L]?.takeIf { it.first == 0 })
        assertTrue(queue.rows().isEmpty())
    }

    @Test
    fun W4S10_inProgressEpisodeOneRowFromPlaybackPolicyNeverReachesAniList() = runTest {
        val queue = FakeOutboxQueue()
        val row = dev.katsumi.data.playback.PlaybackPolicy.outboxFor(
            dev.katsumi.data.playback.EpisodeProgress(mediaId = 154587, episode = 1, positionMs = 60_000L, durationMs = 1_440_000L, updatedAt = 7L),
            episodeTotal = 12,
        )
        assertEquals(0, row.progress)
        queue.upsert(row)
        val api = FakeSyncApi()
        val result = syncer(queue, api).drain()
        assertEquals(DrainOutcome.DONE, result.outcome)
        assertEquals(0, result.sent)
        assertTrue(api.calls.isEmpty())
        assertTrue(queue.rows().isEmpty())
    }
}
