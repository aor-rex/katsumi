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
)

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
