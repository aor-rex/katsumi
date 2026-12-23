package dev.katsumi.data.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.katsumi.data.SettingsRepository
import dev.katsumi.data.anilist.AniListClient
import dev.katsumi.data.db.KatsumiDatabase
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * WorkManager drain of the outbox (Wave 4): network constraint, exponential
 * backoff (30 s base), 15-minute periodic plus a one-time kick after each
 * progress write. Idempotent by (mediaId, episode); silent when signed out or
 * offline (the work simply does not run without network).
 */
class OutboxDrainWorker(
    ctx: Context,
    params: WorkerParameters,
) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val settings = SettingsRepository(app)
        // Local-only library: never drain or pull, even if work was scheduled.
        if (settings.localOnly.first()) return Result.success()
        // QA follow-up: encrypt a legacy plaintext token before using it.
        runCatching { settings.migrateLegacyAniListToken() }
        val token = settings.anilistToken.first()
        if (token.isNullOrBlank()) return Result.success()
        val db = KatsumiDatabase.get(app)
        val syncClock = SyncClock()
        val client = AniListClient(onServerTime = { syncClock.observeServerTime(it) })
        val syncer = OutboxSyncer(
            queue = RoomOutboxQueue(db.outboxDao()),
            api = client,
            tokenProvider = { token },
        )
        return when (syncer.drain().outcome) {
            DrainOutcome.RETRY -> Result.retry()
            else -> {
                // Wave 5: outbox drains first; then re-pull the list (two-way,
                // newest-change-wins). Silent on failure/offline.
                val viewerId = settings.anilistViewerId.first()
                if (viewerId != null) {
                    runCatching {
                        val twoWay = TwoWaySyncer(
                            db.libraryDao(),
                            db.outboxDao(),
                            serverOffsetMs = { syncClock.offsetMs },
                        )
                        ListRepuller(client, AniListSeeder(db.libraryDao()), twoWay).repull(viewerId, token)
                    }
                }
                Result.success()
            }
        }
    }
}

object OutboxScheduler {
    const val PERIODIC_WORK = "katsumi-outbox-periodic"
    const val KICK_WORK = "katsumi-outbox-kick"

    private val networkConstraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    fun schedule(ctx: Context) {
        val periodic = PeriodicWorkRequestBuilder<OutboxDrainWorker>(15, TimeUnit.MINUTES)
            .setConstraints(networkConstraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, OutboxBackoff.BASE_SECONDS, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx)
            .enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, periodic)
    }

    /** Called after a progress write so a signed-in user syncs promptly. */
    fun kick(ctx: Context) {
        val oneTime = OneTimeWorkRequestBuilder<OutboxDrainWorker>()
            .setConstraints(networkConstraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, OutboxBackoff.BASE_SECONDS, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx)
            .enqueueUniqueWork(KICK_WORK, ExistingWorkPolicy.KEEP, oneTime)
    }
}
