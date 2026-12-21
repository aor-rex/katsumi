package dev.katsumi.data.db

/**
 * Wave 5: writers that refresh show metadata (scan import, override match,
 * AniList list seed/refresh) must never wipe the cached AniList detail fields.
 * `upsertShow` REPLACE-s the row, so call this instead wherever the caller only
 * carries the base metadata.
 */
/**
 * Upserts episodes without losing metadata the incoming rows do not carry: a
 * null title/bannerUrl/synopsis keeps the stored value. Scan imports, list
 * seeds and override picks write bare rows while the AniList/Kitsu fetches
 * fill the metadata, so a REPLACE from either side must not wipe the other.
 */
suspend fun LibraryDao.upsertEpisodesPreservingMeta(episodes: List<EpisodeEntity>) {
    if (episodes.isEmpty()) return
    val existing = episodes.map { it.mediaId }.distinct()
        .flatMap { episodesFor(it) }
        .associateBy { it.mediaId to it.number }
    upsertEpisodes(
        episodes.map { ep ->
            val old = existing[ep.mediaId to ep.number] ?: return@map ep
            ep.copy(
                title = ep.title ?: old.title,
                bannerUrl = ep.bannerUrl ?: old.bannerUrl,
                synopsis = ep.synopsis ?: old.synopsis,
            )
        },
    )
}

suspend fun LibraryDao.upsertShowPreservingDetails(show: ShowEntity) {
    val existing = getShow(show.mediaId)
    upsertShow(
        if (existing == null) {
            show
        } else {
            show.copy(
                synopsis = existing.synopsis,
                genres = existing.genres,
                score = existing.score,
                airingStatus = existing.airingStatus,
                studio = existing.studio,
                detailFetchedAt = existing.detailFetchedAt,
            )
        },
    )
}
