package dev.katsumi.data.sync

import dev.katsumi.data.anilist.AniListListEntry
import dev.katsumi.data.db.EpisodeEntity
import dev.katsumi.data.db.LibraryDao
import dev.katsumi.data.db.ProgressEntity
import dev.katsumi.data.db.ShowEntity
import dev.katsumi.data.db.upsertEpisodesPreservingMeta
import dev.katsumi.data.db.upsertShowPreservingDetails

/**
 * First AniList login: pulls the user's anime list and seeds the local match
 * state — one show row per list entry (title/cover/format/episodes/year),
 * episode rows 1..total, and watched progress rows 1..progress.
 *
 * Local progress wins: an episode that already has local progress (watched or
 * position > 0) is left untouched. Re-running the seeder is idempotent.
 */
class AniListSeeder(
    private val dao: LibraryDao,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun seed(entries: List<AniListListEntry>, now: Long = clock()): Int {
        var seeded = 0
        val seen = mutableSetOf<Long>()
        for (entry in entries) {
            val media = entry.media ?: continue
            if (!seen.add(entry.mediaId)) continue
            val title = media.title.preferred() ?: "Untitled #${entry.mediaId}"
            dao.upsertShowPreservingDetails(
                ShowEntity(
                    mediaId = entry.mediaId,
                    title = title,
                    coverUrl = media.coverImage?.large,
                    coverColor = media.coverImage?.colorLong(),
                    format = media.format,
                    episodes = media.episodes,
                    updatedAt = now,
                    seasonYear = media.seasonYear,
                ),
            )
            val total = (media.episodes?.takeIf { it > 0 } ?: entry.progress.coerceAtLeast(1))
                .coerceIn(1, MAX_SEEDED_EPISODES)
            dao.upsertEpisodesPreservingMeta((1..total).map { EpisodeEntity(mediaId = entry.mediaId, number = it) })
            val watchedUpTo = entry.progress.coerceIn(0, total)
            for (episode in 1..watchedUpTo) {
                val existing = dao.progressFor(entry.mediaId, episode)
                if (existing != null && (existing.watched || existing.positionMs > 0L)) continue
                dao.upsertProgress(
                    ProgressEntity(
                        mediaId = entry.mediaId,
                        episode = episode,
                        positionMs = 0L,
                        durationMs = 0L,
                        watched = true,
                        updatedAt = now,
                    ),
                )
            }
            seeded++
        }
        return seeded
    }

    companion object {
        const val MAX_SEEDED_EPISODES = 2000
    }
}
