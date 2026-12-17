package dev.katsumi.data.anilist

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Search seam so the matcher can be tested without a network client. */
interface AniListTracker {
    suspend fun search(query: String, perPage: Int = DEFAULT_PER_PAGE): ApiResult<List<AniListMedia>>

    companion object {
        const val DEFAULT_PER_PAGE = 10
    }
}

/**
 * Raw GraphQL client for AniList (https://graphql.anilist.co).
 * Every request passes through [throttle] (90 req/min).
 */
class AniListClient(
    private val http: HttpClient = defaultHttpClient(),
    private val endpoint: String = DEFAULT_ENDPOINT,
    private val throttle: Throttle = Throttle(),
) : AniListTracker {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    override suspend fun search(query: String, perPage: Int): ApiResult<List<AniListMedia>> {
        val variables = buildJsonObject {
            put("search", JsonPrimitive(query))
            put("perPage", JsonPrimitive(perPage))
        }
        val body = json.encodeToString(
            GraphQlRequest.serializer(),
            GraphQlRequest(SEARCH_QUERY, variables),
        )
        return execute(body) { response ->
            val data = response.data?.Page?.media ?: emptyList()
            if (response.errors.isNullOrEmpty()) {
                ApiResult.Success(data)
            } else {
                ApiResult.Failure(AniListError.GraphQl(response.errors.map { it.message ?: "Unknown GraphQL error" }))
            }
        }
    }

    private suspend fun <T> execute(
        body: String,
        decode: (SearchResponse) -> ApiResult<T>,
    ): ApiResult<T> {
        throttle.acquire()
        val response = try {
            http.post(endpoint) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ApiResult.Failure(AniListError.Network(e.message ?: "network error"))
        }
        val code = response.status.value
        val text = response.bodyAsText()
        return when {
            code == 429 -> ApiResult.Failure(
                AniListError.RateLimited(response.headers["Retry-After"]?.toLongOrNull()),
            )
            !response.status.isSuccess() -> ApiResult.Failure(
                AniListError.Http(code, text.take(200).ifBlank { null }),
            )
            else -> {
                val parsed = try {
                    json.decodeFromString(SearchResponse.serializer(), text)
                } catch (e: Exception) {
                    return ApiResult.Failure(AniListError.Parse(e.message ?: "unparseable response"))
                }
                decode(parsed)
            }
        }
    }

    @Serializable
    private data class GraphQlRequest(val query: String, val variables: JsonObject)

    @Serializable
    private data class SearchResponse(
        val data: SearchData? = null,
        val errors: List<GraphQlError>? = null,
    )

    @Serializable
    private data class SearchData(val Page: PagePayload? = null)

    @Serializable
    private data class PagePayload(val media: List<AniListMedia>? = null)

    @Serializable
    private data class GraphQlError(val message: String? = null)

    companion object {
        const val DEFAULT_ENDPOINT = "https://graphql.anilist.co"

        private const val SEARCH_QUERY =
            "query (\$search: String, \$perPage: Int) { Page(perPage: \$perPage) { media(search: \$search, type: ANIME) { " +
                "id title { romaji english native userPreferred } format episodes seasonYear coverImage { large color } } } }"

        fun defaultHttpClient(): HttpClient = HttpClient(OkHttp) {
            expectSuccess = false
        }
    }
}
