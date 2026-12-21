package dev.katsumi.data.sync

import dev.katsumi.data.anilist.AniListError
import dev.katsumi.data.anilist.AniListListEntry
import dev.katsumi.data.anilist.AniListSyncApi
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.db.EpisodeEntity
import dev.katsumi.data.db.LibraryDao
import dev.katsumi.data.db.OutboxDao
import dev.katsumi.data.db.ProgressEntity
import dev.katsumi.data.db.ShowEntity
import dev.katsumi.data.db.upsertEpisodesPreservingMeta
import dev.katsumi.data.db.upsertShowPreservingDetails

/**
 * Wave 5 two-way sync: apply the AniList list's remote progress to Room.
 *
 * Conflict rule (Rex, 17 Dec 2026): newest change wins.
 *  - times are compared in AniList's server clock: the local device timestamp is
 *    shifted by the measured server−device offset and a remote change within
 *    [SyncClock.TOLERANCE_MS] counts as a tie (QA follow-up 4: a wrong phone
 *    clock must not make one side always win);
 *  - remote `updatedAt` newer than the local change time -> remote wins: watched
 *    state is written to Room and the show's pending outbox rows (all older than
 *    the remote change) are removed;
 *  - local newer, tie, or remote time unknown -> keep local; the outbox pushes it;
 *  - applying a remote value never enqueues an outbox row (no push loop).
 *
 * A show the phone does not know yet is created from the entry (like the
 * first-login seed) and gets the remote progress.
 */
data class TwoWayResult(
    val applied: Int = 0,
    val keptLocal: Int = 0,
    val keptUnknownTime: Int = 0,
    val added: Int = 0,
    val outboxCleared: Int = 0,
)

class TwoWaySyncer(
    private val dao: LibraryDao,
    private val outboxDao: OutboxDao,
    private val clock: () -> Long = System::currentTimeMillis,
    /** `server − device` millis learned from AniList's HTTP Date header (see [SyncClock]). */
    private val serverOffsetMs: () -> Long = { 0L },
    private val toleranceMs: Long = SyncClock.TOLERANCE_MS,
) {
    suspend fun applyRemote(entries: List<AniListListEntry>): TwoWayResult {
        var result = TwoWayResult()
        val seen = mutableSetOf<Long>()
        for (entry in entries) {
            if (!seen.add(entry.mediaId)) continue
            val existing = dao.getShow(entry.mediaId)
            if (existing == null) {
                val media = entry.media ?: continue
                if (addShow(entry, media)) result = result.copy(added = result.added + 1)
            }
            val remoteAt = entry.updatedAt?.takeIf { it > 0L }?.times(1000L)
            val isNew = existing == null
            if (!isNew && remoteAt == null) {
                // Either side's time unknown: keep the phone's value.
                result = result.copy(keptUnknownTime = result.keptUnknownTime + 1)
                continue
            }
            val pending = outboxDao.allForMedia(entry.mediaId)
            val localAt = maxOf(
                dao.progressForMedia(entry.mediaId).maxOfOrNull { it.updatedAt } ?: 0L,
                pending.maxOfOrNull { it.updatedAt } ?: 0L,
            )
            val offset = serverOffsetMs()
            // Room/outbox rows stay in the device clock; compare and stamp in
            // server time so a skewed device clock cannot always win or lose.
            val stampDevice = remoteAt?.let { it - offset } ?: clock()
            if (isNew || SyncClock.remoteWins(remoteAt!!, localAt, offset, toleranceMs)) {
                applyProgress(entry, stampDevice)
                if (pending.isNotEmpty()) {
                    result = result.copy(outboxCleared = result.outboxCleared + outboxDao.deleteForMedia(entry.mediaId))
                }
                result = result.copy(applied = result.applied + 1)
            } else {
                result = result.copy(keptLocal = result.keptLocal + 1)
            }
        }
        return result
    }

    private suspend fun addShow(entry: AniListListEntry, media: dev.katsumi.data.anilist.AniListMedia): Boolean {
        val title = media.title.preferred() ?: "Untitled #${entry.mediaId}"
        val total = episodeTotal(media.episodes, entry.progress, emptyList())
        dao.upsertShowPreservingDetails(
            ShowEntity(
                mediaId = entry.mediaId,
                title = title,
                coverUrl = media.coverImage?.large,
                coverColor = media.coverImage?.colorLong(),
                format = media.format,
                episodes = media.episodes,
                updatedAt = clock(),
                seasonYear = media.seasonYear,
            ),
        )
        addMissingEpisodes(entry.mediaId, total)
        return true
    }

    private suspend fun applyProgress(entry: AniListListEntry, stampMs: Long) {
        val show = dao.getShow(entry.mediaId) ?: return
        val existing = dao.progressForMedia(entry.mediaId)
        val existingEpisodes = dao.episodesFor(entry.mediaId)
        val total = episodeTotal(show.episodes, entry.progress, existingEpisodes.map { it.number })
            .coerceIn(1, AniListSeeder.MAX_SEEDED_EPISODES)
        addMissingEpisodes(entry.mediaId, total)
        val progress = entry.progress.coerceAtLeast(0)
        val byEpisode = existing.associateBy { it.episode }
        val numbers = mutableSetOf<Int>()
        for (n in 1..progress) numbers += n
        for (p in existing) if (p.watched || p.positionMs > 0L) numbers += p.episode
        for (n in numbers) {
            val old = byEpisode[n]
            val watched = n <= progress
            // Remote progress decides which episodes are completed. A paused
            // episode beyond it keeps the phone's resume spot (position and
            // duration) and stays unwatched: completed progress and resume
            // position are separate meanings, so a remote win never throws
            // away where the user stopped watching.
            val keepResume = !watched && old != null && !old.watched && old.positionMs > 0L
            dao.upsertProgress(
                ProgressEntity(
                    mediaId = entry.mediaId,
                    episode = n,
                    positionMs = if (keepResume) old!!.positionMs else 0L,
                    durationMs = old?.durationMs ?: 0L,
                    watched = watched,
                    updatedAt = stampMs,
                ),
            )
        }
    }

    private suspend fun addMissingEpisodes(mediaId: Long, total: Int) {
        if (total <= 0) return
        val have = dao.episodesFor(mediaId).map { it.number }.toSet()
        val missing = (1..total).filter { it !in have }
        if (missing.isNotEmpty()) {
            dao.upsertEpisodesPreservingMeta(missing.map { EpisodeEntity(mediaId = mediaId, number = it) })
        }
    }

    private fun episodeTotal(anilist: Int?, progress: Int, existingNumbers: List<Int>): Int {
        val maxExisting = existingNumbers.maxOrNull() ?: 0
        return maxOf(anilist ?: 0, progress, maxExisting)
    }
}

sealed interface RepullOutcome {
    data class Applied(val result: TwoWayResult) : RepullOutcome

    /** Offline / HTTP / GraphQL failure: nothing changed, stay silent. */
    data class Failed(val error: AniListError) : RepullOutcome

    data object SignedOut : RepullOutcome
}

/**
 * The pull half of Wave 5 sync: first login seeds (Wave 4 rules, local wins);
 * every later re-pull applies remote progress with the newest-change-wins rule.
 */
class ListRepuller(
    private val api: AniListSyncApi,
    private val seeder: AniListSeeder,
    private val syncer: TwoWaySyncer,
) {
    suspend fun firstLogin(entries: List<AniListListEntry>): Int = seeder.seed(entries)

    suspend fun repull(viewerId: Long, token: String?, entries: List<AniListListEntry>? = null): RepullOutcome {
        if (entries != null) return RepullOutcome.Applied(syncer.applyRemote(entries))
        if (token.isNullOrBlank()) return RepullOutcome.SignedOut
        return when (val list = api.mediaList(viewerId, token)) {
            is ApiResult.Failure -> RepullOutcome.Failed(list.error)
            is ApiResult.Success -> RepullOutcome.Applied(syncer.applyRemote(list.value))
        }
    }
}
