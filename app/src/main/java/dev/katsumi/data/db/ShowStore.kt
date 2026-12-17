package dev.katsumi.data.db

/**
 * Wave 5: writers that refresh show metadata (scan import, override match,
 * AniList list seed/refresh) must never wipe the cached AniList detail fields.
 * `upsertShow` REPLACE-s the row, so call this instead wherever the caller only
 * carries the base metadata.
 */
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
