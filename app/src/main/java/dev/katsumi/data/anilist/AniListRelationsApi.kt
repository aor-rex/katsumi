package dev.katsumi.data.anilist

/**
 * One relation edge of an AniList media entry. [relationType] is AniList's
 * MediaRelation (SEQUEL, PREQUEL, SIDE_STORY, ALTERNATIVE, ...); only
 * SEQUEL/PREQUEL edges carry episode continuity.
 */
data class RelatedEdge(
    val relationType: String,
    val mediaId: Long,
    val episodes: Int?,
    val format: String? = null,
    val title: AniListTitle = AniListTitle(),
    val coverImage: AniListCover? = null,
    val seasonYear: Int? = null,
) {
    /** The related entry as a search hit, so a remapped match can be persisted. */
    fun toMedia(): AniListMedia = AniListMedia(
        id = mediaId,
        title = title,
        format = format,
        episodes = episodes,
        coverImage = coverImage,
        seasonYear = seasonYear,
    )
}

/** Seam for AniList relation lookups (implemented by [AniListClient], faked in tests). */
interface AniListRelationsApi {
    suspend fun mediaRelations(mediaId: Long): ApiResult<List<RelatedEdge>>
}
