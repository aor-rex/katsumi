package dev.katsumi.data.episodes

import dev.katsumi.data.db.LibraryDao

/**
 * Secondary source of per-episode synopses (AniList has none). Implementations
 * must be offline-safe: return an empty map on any failure, never throw.
 */
interface EpisodeSynopsisSource {
    /** Episode number -> synopsis for the show best matching [title]. */
    suspend fun synopsesFor(title: String, totalEpisodes: Int?): Map<Int, String>
}

/**
 * Fills episode rows that have no synopsis yet from [source]. Existing
 * synopses are never overwritten, and the source is not called at all when
 * every mapped episode already has one.
 */
class EpisodeSynopsisFiller(
    private val dao: LibraryDao,
    private val source: EpisodeSynopsisSource,
    /** Local-only library: when false, the source is never called. */
    private val enabled: () -> Boolean = { true },
) {
    /** Returns how many episode rows were written. */
    suspend fun fill(mediaId: Long): Int {
        if (!enabled()) return 0
        val show = dao.getShow(mediaId) ?: return 0
        val episodes = dao.episodesFor(mediaId)
        if (episodes.isEmpty() || episodes.none { it.synopsis.isNullOrBlank() }) return 0
        val synopses = source.synopsesFor(show.title, show.episodes)
        if (synopses.isEmpty()) return 0
        var written = 0
        val filled = episodes.mapNotNull { ep ->
            if (!ep.synopsis.isNullOrBlank()) return@mapNotNull null
            val text = synopses[ep.number]?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            written++
            ep.copy(synopsis = text)
        }
        if (filled.isNotEmpty()) dao.upsertEpisodes(filled)
        return written
    }
}
