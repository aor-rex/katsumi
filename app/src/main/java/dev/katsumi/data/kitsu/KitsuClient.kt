package dev.katsumi.data.kitsu

import dev.katsumi.data.anilist.Throttle
import dev.katsumi.data.episodes.EpisodeSynopsisSource
import dev.katsumi.data.match.Matcher
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Episode synopses from Kitsu (https://kitsu.io/api/edge) - free, keyless and
 * anime-focused. AniList stays the source of truth for the library; this only
 * fills the per-episode synopsis text AniList does not expose.
 *
 * Offline-safe by contract: any network/HTTP/parse failure returns an empty map.
 * Kitsu allows ~60 requests/minute, so every request goes through a [Throttle].
 * One show costs 1 search + one request per 20 episodes.
 */
class KitsuClient(
    private val http: HttpClient = defaultHttpClient(),
    private val throttle: Throttle = Throttle(limit = DEFAULT_LIMIT, windowMs = 60_000),
    private val matcher: Matcher = Matcher(),
) : EpisodeSynopsisSource {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    override suspend fun synopsesFor(title: String, totalEpisodes: Int?): Map<Int, String> {
        if (title.isBlank()) return emptyMap()
        val showId = searchShow(title) ?: return emptyMap()
        return episodes(showId, totalEpisodes)
    }

    /** Best title match above [MATCH_THRESHOLD], or null. */
    private suspend fun searchShow(title: String): String? {
        val body = getJson("$BASE/anime?filter%5Btext%5D=${encodeQuery(title)}&page%5Blimit%5D=5") ?: return null
        val page = runCatching { json.decodeFromString(KitsuAnimePage.serializer(), body) }.getOrNull()
            ?: return null
        return page.data.mapNotNull { anime ->
            val titles = anime.attributes.titles.values.filterNotNull() +
                listOfNotNull(anime.attributes.canonicalTitle)
            val score = titles.maxOfOrNull { matcher.similarity(title, it) } ?: 0.0
            anime.id.takeIf { score >= MATCH_THRESHOLD }?.let { it to score }
        }.maxByOrNull { it.second }?.first
    }

    /** Follows Kitsu's `links.next` pagination (20 entries per page, capped). */
    private suspend fun episodes(showId: String, totalEpisodes: Int?): Map<Int, String> {
        val out = mutableMapOf<Int, String>()
        val maxPages = totalEpisodes?.takeIf { it > 0 }
            ?.let { (it + PAGE_SIZE - 1) / PAGE_SIZE + 1 }
            ?.coerceAtMost(MAX_PAGES) ?: MAX_PAGES
        var url: String? = "$BASE/anime/$showId/episodes?page%5Blimit%5D=$PAGE_SIZE"
        var pages = 0
        while (url != null && pages < maxPages) {
            val body = getJson(url) ?: break
            val page = runCatching { json.decodeFromString(KitsuEpisodePage.serializer(), body) }.getOrNull()
                ?: break
            for (episode in page.data) {
                val number = episode.attributes.number ?: continue
                val synopsis = episode.attributes.synopsis?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                out[number] = synopsis
            }
            url = page.links?.next
            pages++
        }
        return out
    }

    private suspend fun getJson(url: String): String? {
        throttle.acquire()
        val response = try {
            http.get(url) {
                header(HttpHeaders.Accept, "application/vnd.api+json")
                header(HttpHeaders.UserAgent, "Katsumi")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        if (!response.status.isSuccess()) return null
        return try {
            response.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private fun encodeQuery(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8")

    @Serializable
    private data class KitsuAnimePage(val data: List<KitsuAnime> = emptyList())

    @Serializable
    private data class KitsuAnime(
        val id: String = "",
        val attributes: KitsuAnimeAttributes = KitsuAnimeAttributes(),
    )

    @Serializable
    private data class KitsuAnimeAttributes(
        val canonicalTitle: String? = null,
        val titles: Map<String, String?> = emptyMap(),
    )

    @Serializable
    private data class KitsuEpisodePage(
        val data: List<KitsuEpisode> = emptyList(),
        val links: KitsuLinks? = null,
    )

    @Serializable
    private data class KitsuLinks(val next: String? = null)

    @Serializable
    private data class KitsuEpisode(
        val attributes: KitsuEpisodeAttributes = KitsuEpisodeAttributes(),
    )

    @Serializable
    private data class KitsuEpisodeAttributes(
        val number: Int? = null,
        val canonicalTitle: String? = null,
        val synopsis: String? = null,
    )

    companion object {
        const val BASE = "https://kitsu.io/api/edge"

        /** Kitsu's documented ceiling is 60 requests per minute. */
        const val DEFAULT_LIMIT = 60

        /** Kitsu caps page size at 20. */
        private const val PAGE_SIZE = 20

        /** Safety cap for very long shows (2000 episodes max like the seeder). */
        private const val MAX_PAGES = 100

        /** Minimum title similarity to accept a Kitsu show (titles differ across sites). */
        const val MATCH_THRESHOLD = 0.6

        fun defaultHttpClient(): HttpClient = HttpClient(OkHttp) {
            expectSuccess = false
        }
    }
}
