package dev.katsumi.data.playback

import dev.katsumi.data.db.LibraryDao
import dev.katsumi.data.db.OutboxDao
import dev.katsumi.data.db.OutboxEntity
import dev.katsumi.data.db.ProgressEntity

/**
 * Pure playback rules (Wave 3). No Android types so the player controller
 * and its tests run on a plain JVM.
 */
object PlaybackPolicy {
    /** docs/spec.md: auto-mark watched at 85%. */
    const val WATCHED_FRACTION = 0.85

    /** Reopening an episode stored this close to the end starts over. */
    const val NEAR_END_FRACTION = 0.95

    fun fraction(positionMs: Long, durationMs: Long): Double =
        if (durationMs <= 0L) 0.0 else (positionMs.toDouble() / durationMs).coerceIn(0.0, 1.0)

    /** 84.9% is not watched, 85.0% is watched. Duration must be known. */
    fun isWatched(positionMs: Long, durationMs: Long): Boolean =
        durationMs > 0L && positionMs > 0L && fraction(positionMs, durationMs) >= WATCHED_FRACTION

    /**
     * Resume rule: a watched episode restarts at 0, and an unwatched episode
     * stored in the last 5% also restarts at 0 (credits are not worth resuming).
     */
    fun resumePosition(progress: EpisodeProgress?): Long {
        if (progress == null || progress.watched) return 0L
        val duration = progress.durationMs
        if (duration > 0L && progress.positionMs.toDouble() / duration >= NEAR_END_FRACTION) return 0L
        return progress.positionMs.coerceAtLeast(0L)
    }

    /**
     * Outbox row for one episode update. AniList progress = completed episodes:
     * in-progress in episode N reports N-1, watched reports N. Status is
     * COMPLETED only when the watched episode is the last one (episode total known).
     */
    fun outboxFor(progress: EpisodeProgress, episodeTotal: Int?): OutboxEntity {
        val completed = if (progress.watched) progress.episode else (progress.episode - 1).coerceAtLeast(0)
        val lastEpisode = progress.watched && episodeTotal != null && episodeTotal > 0 && progress.episode >= episodeTotal
        return OutboxEntity(
            mediaId = progress.mediaId,
            episode = progress.episode,
            status = if (lastEpisode) STATUS_COMPLETED else STATUS_CURRENT,
            progress = completed,
            updatedAt = progress.updatedAt,
            attempts = 0,
        )
    }

    const val STATUS_CURRENT = "CURRENT"
    const val STATUS_COMPLETED = "COMPLETED"
}

/** One episode's stored playback progress (pure form of the Room row). */
data class EpisodeProgress(
    val mediaId: Long,
    val episode: Int,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val watched: Boolean = false,
    val updatedAt: Long = 0L,
)

/** Storage seam the player writes through; Room in the app, in-memory in tests. */
interface PlaybackStore {
    suspend fun getProgress(mediaId: Long, episode: Int): EpisodeProgress?

    /** Writes progress and the matching outbox row (outbox is REPLACE by mediaId+episode). */
    suspend fun saveProgress(progress: EpisodeProgress, outbox: OutboxEntity)

    /** AniList episode count for the show, when known. */
    suspend fun totalEpisodes(mediaId: Long): Int?
}

/** Room-backed [PlaybackStore]: progress table + outbox table. */
class RoomPlaybackStore(
    private val dao: LibraryDao,
    private val outboxDao: OutboxDao,
) : PlaybackStore {

    override suspend fun getProgress(mediaId: Long, episode: Int): EpisodeProgress? =
        dao.progressFor(mediaId, episode)?.let { row ->
            EpisodeProgress(
                mediaId = row.mediaId,
                episode = row.episode,
                positionMs = row.positionMs,
                durationMs = row.durationMs,
                watched = row.watched,
                updatedAt = row.updatedAt,
            )
        }

    override suspend fun saveProgress(progress: EpisodeProgress, outbox: OutboxEntity) {
        dao.upsertProgress(
            ProgressEntity(
                mediaId = progress.mediaId,
                episode = progress.episode,
                positionMs = progress.positionMs,
                durationMs = progress.durationMs,
                watched = progress.watched,
                updatedAt = progress.updatedAt,
            ),
        )
        outboxDao.upsert(outbox)
    }

    override suspend fun totalEpisodes(mediaId: Long): Int? = dao.getShow(mediaId)?.episodes
}

/**
 * [PlaybackStore] decorator that runs [onSaved] after every successful
 * progress write. Wave 4 uses it to kick the outbox drain so a signed-in
 * user syncs right after watching; reads and failed writes do not call it.
 */
class KickingPlaybackStore(
    private val delegate: PlaybackStore,
    private val onSaved: () -> Unit,
) : PlaybackStore by delegate {

    override suspend fun saveProgress(progress: EpisodeProgress, outbox: OutboxEntity) {
        delegate.saveProgress(progress, outbox)
        onSaved()
    }
}
