package dev.katsumi.data.anilist

import kotlinx.serialization.Serializable

/** Signed-in AniList user. */
data class AniListViewer(val id: Long, val name: String)

/** One entry of the user's AniList anime list. */
@Serializable
data class AniListListEntry(
    val mediaId: Long,
    val status: String? = null,
    val progress: Int = 0,
    val media: AniListMedia? = null,
    /** AniList MediaList.updatedAt, Unix seconds; null when the client did not read it. */
    val updatedAt: Long? = null,
)

/** Show detail fetch (Wave 5): unauthenticated Media(id) query. */
interface AniListDetailApi {
    suspend fun mediaDetail(mediaId: Long): ApiResult<AniListMediaDetail>
}

/**
 * Authenticated AniList operations (Wave 4): viewer lookup, first-login list
 * pull and SaveMediaListEntry for the outbox drain. Implemented by
 * [AniListClient]; unit tests fake it.
 */
interface AniListSyncApi {
    suspend fun viewer(token: String): ApiResult<AniListViewer>
    suspend fun mediaList(userId: Long, token: String): ApiResult<List<AniListListEntry>>
    suspend fun saveEntry(token: String, mediaId: Long, progress: Int, status: String): ApiResult<Unit>
}
