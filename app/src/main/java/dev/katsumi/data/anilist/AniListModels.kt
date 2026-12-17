package dev.katsumi.data.anilist

import kotlinx.serialization.Serializable

@Serializable
data class AniListTitle(
    val romaji: String? = null,
    val english: String? = null,
    val native: String? = null,
    val userPreferred: String? = null,
) {
    /** All non-blank titles, preferred first. */
    fun all(): List<String> =
        listOfNotNull(userPreferred, romaji, english, native).filter { it.isNotBlank() }

    fun preferred(): String? = all().firstOrNull()
}

@Serializable
data class AniListCover(
    val large: String? = null,
    val color: String? = null,
) {
    /** Parses "#RRGGBB" into an ARGB long, or null when absent/malformed. */
    fun colorLong(): Long? {
        val hex = color?.trim()?.removePrefix("#") ?: return null
        if (hex.length != 6 || hex.any { it.digitToIntOrNull(16) == null }) return null
        return 0xFF000000L or hex.toLong(16)
    }
}

@Serializable
data class AniListMedia(
    val id: Long,
    val title: AniListTitle = AniListTitle(),
    val format: String? = null,
    val episodes: Int? = null,
    val coverImage: AniListCover? = null,
    val seasonYear: Int? = null,
) {
    val isMovie: Boolean get() = format.equals("MOVIE", ignoreCase = true)
}

sealed interface ApiResult<out T> {
    data class Success<T>(val value: T) : ApiResult<T>
    data class Failure(val error: AniListError) : ApiResult<Nothing>
}

sealed interface AniListError {
    /** Transport-level failure: offline, DNS, timeout. */
    data class Network(val message: String) : AniListError

    /** Non-2xx HTTP status (other than 429). */
    data class Http(val code: Int, val message: String?) : AniListError

    /** HTTP 429; [retryAfterSeconds] is the Retry-After header when present. */
    data class RateLimited(val retryAfterSeconds: Long?) : AniListError

    /** HTTP 200 with a GraphQL `errors` array. */
    data class GraphQl(val messages: List<String>) : AniListError

    /** Response body could not be parsed. */
    data class Parse(val message: String) : AniListError
}
