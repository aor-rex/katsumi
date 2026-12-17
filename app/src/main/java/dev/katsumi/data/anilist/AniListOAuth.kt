package dev.katsumi.data.anilist

import java.net.URLDecoder

/**
 * AniList OAuth (implicit grant, public client — no secret shipped).
 * The Custom Tab opens [authorizeUrl]; AniList redirects to
 * `katsumi://oauth/anilist#access_token=…&token_type=Bearer&expires_in=…`
 * and MainActivity hands that URI to [parseRedirect].
 */
object AniListOAuth {
    const val CLIENT_ID = "60427"
    const val REDIRECT_URI = "katsumi://oauth/anilist"

    fun authorizeUrl(): String =
        "https://anilist.co/api/v2/oauth/authorize?client_id=$CLIENT_ID&response_type=token"

    sealed interface Redirect {
        data class Token(val accessToken: String, val expiresInSeconds: Long?) : Redirect
        data object Denied : Redirect
        data object Invalid : Redirect
    }

    /** Parses the full redirect URI (fragment or query) into a token or an outcome. */
    fun parseRedirect(uri: String): Redirect {
        if (uri.isBlank()) return Redirect.Invalid
        val fragment = uri.substringAfter('#', "")
        val query = uri.substringAfter('?', "").substringBefore('#')
        val params = when {
            fragment.isNotBlank() -> parseParams(fragment)
            query.isNotBlank() -> parseParams(query)
            else -> emptyMap()
        }
        return fromParams(params)
    }

    private fun parseParams(raw: String): Map<String, String> =
        raw.split('&').mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val key = decode(part.substring(0, idx))
            val value = decode(part.substring(idx + 1))
            key to value
        }.toMap()

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    private fun fromParams(params: Map<String, String>): Redirect {
        val token = params["access_token"]
        if (!token.isNullOrBlank()) {
            val expires = params["expires_in"]?.toLongOrNull()
            return Redirect.Token(token, expires)
        }
        return when (params["error"]) {
            "access_denied", "denied" -> Redirect.Denied
            else -> Redirect.Invalid
        }
    }
}

/** Stored AniList session: access token plus absolute expiry (millis since epoch). */
data class AniListSession(
    val accessToken: String,
    val expiresAtMs: Long?,
) {
    /** A session without an expiry never expires; otherwise expired at/after expiresAtMs. */
    fun isExpired(nowMs: Long): Boolean = expiresAtMs != null && nowMs >= expiresAtMs
}
