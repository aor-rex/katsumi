package dev.katsumi.data.sync

import dev.katsumi.data.anilist.AniListSyncApi
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.db.OutboxDao
import dev.katsumi.data.db.OutboxEntity

/** Outbox persistence seam used by [OutboxSyncer] (Room in the app, in-memory in tests). */
interface OutboxQueue {
    suspend fun all(): List<OutboxEntity>
    suspend fun deleteById(id: Long)
    suspend fun upsert(entry: OutboxEntity): Long
}

class RoomOutboxQueue(private val dao: OutboxDao) : OutboxQueue {
    override suspend fun all(): List<OutboxEntity> = dao.all()
    override suspend fun deleteById(id: Long) = dao.deleteById(id)
    override suspend fun upsert(entry: OutboxEntity): Long = dao.upsert(entry)
}

/**
 * Exponential backoff schedule (seconds): 30, 60, 120, 240, 480, 960, 1920, 3840,
 * capped at 6 hours. A row is skipped after [MAX_ATTEMPTS] failures until a fresh
 * progress write replaces it (which resets attempts to 0) — no request storm.
 */
object OutboxBackoff {
    const val BASE_SECONDS = 30L
    const val MAX_SECONDS = 6L * 60 * 60
    const val MAX_ATTEMPTS = 8

    fun delaySeconds(attempt: Int): Long {
        var delay = BASE_SECONDS
        repeat(attempt.coerceIn(0, 20)) {
            delay = if (delay >= MAX_SECONDS) MAX_SECONDS else delay * 2
        }
        return delay.coerceAtMost(MAX_SECONDS)
    }

    fun nextAttemptAtMs(nowMs: Long, attempt: Int): Long = nowMs + delaySeconds(attempt) * 1000L
}

enum class DrainOutcome { EMPTY, DONE, RETRY }

data class DrainResult(
    val outcome: DrainOutcome,
    val sent: Int,
    val failed: Int,
    val remaining: Int,
)

/**
 * Drains the outbox to AniList (Wave 4):
 *  - one SaveMediaListEntry per row, idempotent by (mediaId, episode): the
 *    entry row is unique per key and SaveMediaListEntry itself is idempotent,
 *    so delivering the same row twice leaves the same server state;
 *  - last-write-wins: a newer progress write replaces the pending row (REPLACE)
 *    before it is ever sent;
 *  - on failure the row's attempts increases, the drain stops for this run and
 *    returns [DrainOutcome.RETRY] (the worker reschedules with backoff);
 *  - rows at [OutboxBackoff.MAX_ATTEMPTS] are skipped, others still drain;
 *  - rows with progress <= 0 (in-progress episode 1 reports 0 completed) are
 *    dropped silently without an API call: there is nothing completed to report,
 *    and a progress 0 save could roll back an existing AniList entry (e.g. a
 *    completed show started again from episode 1);
 *  - signed out (no token) or network failure is silent: no crash, rows kept.
 */
class OutboxSyncer(
    private val queue: OutboxQueue,
    private val api: AniListSyncApi,
    private val tokenProvider: suspend () -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun drain(): DrainResult {
        val rows = queue.all()
        if (rows.isEmpty()) return DrainResult(DrainOutcome.EMPTY, 0, 0, 0)
        val token = tokenProvider()?.takeIf { it.isNotBlank() }
            ?: return DrainResult(DrainOutcome.EMPTY, 0, 0, rows.count { it.attempts < OutboxBackoff.MAX_ATTEMPTS })
        var sent = 0
        for (row in rows) {
            if (row.attempts >= OutboxBackoff.MAX_ATTEMPTS) continue
            if (row.progress <= 0) {
                queue.deleteById(row.id)
                continue
            }
            when (api.saveEntry(token, row.mediaId, row.progress, row.status)) {
                is ApiResult.Success -> {
                    queue.deleteById(row.id)
                    sent++
                }
                is ApiResult.Failure -> {
                    queue.upsert(row.copy(id = 0L, attempts = row.attempts + 1, updatedAt = clock()))
                    val remaining = queue.all().count { it.attempts < OutboxBackoff.MAX_ATTEMPTS }
                    return DrainResult(DrainOutcome.RETRY, sent, 1, remaining)
                }
            }
        }
        val remaining = queue.all().count { it.attempts < OutboxBackoff.MAX_ATTEMPTS }
        return DrainResult(DrainOutcome.DONE, sent, 0, remaining)
    }
}

/** Schedules/reads the delay for one outbox row in pure form (tests use virtual time). */
class OutboxRetrySchedule(private val clock: () -> Long = System::currentTimeMillis) {
    fun retryAt(attempts: Int): Long = OutboxBackoff.nextAttemptAtMs(clock(), attempts)
}
