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

/** One studio node of an AniList media entry (Wave 5 detail fetch). */
@Serializable
data class AniListStudioNode(val name: String? = null)

/** `studios(isMain: true) { nodes { name } }` payload. */
@Serializable
data class AniListStudios(val nodes: List<AniListStudioNode> = emptyList())

/** One AniList streaming episode: a per-episode title and thumbnail when the show has them. */
@Serializable
data class AniListStreamingEpisode(
    val title: String? = null,
    val thumbnail: String? = null,
    val url: String? = null,
    val site: String? = null,
)

/** AniList media detail payload (Wave 5): the six fields the Show page shows. */
@Serializable
data class AniListMediaDetail(
    val id: Long = 0L,
    val description: String? = null,
    val genres: List<String> = emptyList(),
    val meanScore: Int? = null,
    val status: String? = null,
    val episodes: Int? = null,
    val studios: AniListStudios? = null,
    /** Per-episode titles + thumbnails, when AniList has streaming links for the show. */
    val streamingEpisodes: List<AniListStreamingEpisode> = emptyList(),
) {
    /** Main studio name, or null when AniList returned none. */
    fun mainStudio(): String? = studios?.nodes?.firstOrNull()?.name?.trim()?.takeIf { it.isNotEmpty() }

    /** meanScore 0..100; 0/null means "not scored" and is hidden. */
    fun score(): Int? = meanScore?.takeIf { it > 0 }
}

/** Plain-text synopsis: HTML tags stripped, entities decoded, whitespace collapsed. */
fun cleanSynopsis(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    var text = raw
    text = text.replace(Regex("(?i)<br\\s*/?>"), "\n")
    text = text.replace(Regex("(?i)</p>"), "\n")
    text = text.replace(Regex("<[^>]+>"), "")
    text = text
        .replace("&nbsp;", " ")
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
    text = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    return text.trim().takeIf { it.isNotEmpty() }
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
