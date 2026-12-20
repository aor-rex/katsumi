package dev.katsumi.data.anilist

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject

/** Parses an HTTP-date header (RFC 1123, e.g. `Thu, 17 Dec 2026 21:26:54 GMT`) to epoch millis, or null. */
fun parseHttpDate(value: String?): Long? {
    if (value.isNullOrBlank()) return null
    return runCatching {
        ZonedDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrNull()
}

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
 * Search is unauthenticated; viewer/list/SaveMediaListEntry send `Authorization: Bearer <token>`.
 */
class AniListClient(
    private val http: HttpClient = defaultHttpClient(),
    private val endpoint: String = DEFAULT_ENDPOINT,
    private val throttle: Throttle = Throttle(),
    /** Receives the server time from each response's HTTP Date header (epoch ms). */
    private val onServerTime: (Long) -> Unit = {},
) : AniListTracker, AniListSyncApi, AniListDetailApi, AniListRelationsApi {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    override suspend fun search(query: String, perPage: Int): ApiResult<List<AniListMedia>> {
        val variables = buildJsonObject {
            put("search", JsonPrimitive(query))
            put("perPage", JsonPrimitive(perPage))
        }
        return post(SEARCH_QUERY, variables, token = null) { data ->
            val page = json.decodeFromJsonElement(SearchData.serializer(), data)
            ApiResult.Success(page.Page?.media ?: emptyList())
        }
    }

    override suspend fun viewer(token: String): ApiResult<AniListViewer> =
        post(VIEWER_QUERY, buildJsonObject { }, token) { data ->
            val viewer = json.decodeFromJsonElement(ViewerData.serializer(), data).Viewer
            if (viewer == null) {
                ApiResult.Failure(AniListError.Parse("missing Viewer"))
            } else {
                ApiResult.Success(AniListViewer(id = viewer.id, name = viewer.name.orEmpty()))
            }
        }

    override suspend fun mediaList(userId: Long, token: String): ApiResult<List<AniListListEntry>> {
        val variables = buildJsonObject { put("userId", JsonPrimitive(userId)) }
        return post(LIST_QUERY, variables, token) { data ->
            val collection = json.decodeFromJsonElement(ListData.serializer(), data).MediaListCollection
            val entries = collection?.lists?.flatMap { it.entries ?: emptyList() } ?: emptyList()
            ApiResult.Success(entries)
        }
    }

    override suspend fun mediaDetail(mediaId: Long): ApiResult<AniListMediaDetail> {
        val variables = buildJsonObject { put("id", JsonPrimitive(mediaId)) }
        return post(DETAIL_QUERY, variables, token = null) { data ->
            val media = json.decodeFromJsonElement(DetailData.serializer(), data).Media
            if (media == null) ApiResult.Failure(AniListError.Parse("missing Media"))
            else ApiResult.Success(media)
        }
    }

    override suspend fun mediaRelations(mediaId: Long): ApiResult<List<RelatedEdge>> {
        val variables = buildJsonObject { put("id", JsonPrimitive(mediaId)) }
        return post(RELATIONS_QUERY, variables, token = null) { data ->
            val media = json.decodeFromJsonElement(RelationsData.serializer(), data).Media
                ?: return@post ApiResult.Failure(AniListError.Parse("missing Media"))
            ApiResult.Success(
                media.relations?.edges.orEmpty().mapNotNull { edge ->
                    val node = edge.node ?: return@mapNotNull null
                    RelatedEdge(
                        relationType = edge.relationType.orEmpty(),
                        mediaId = node.id,
                        episodes = node.episodes,
                        format = node.format,
                        title = node.title ?: AniListTitle(),
                        coverImage = node.coverImage,
                        seasonYear = node.seasonYear,
                    )
                },
            )
        }
    }

    override suspend fun saveEntry(token: String, mediaId: Long, progress: Int, status: String): ApiResult<Unit> {
        val variables = buildJsonObject {
            put("mediaId", JsonPrimitive(mediaId))
            put("progress", JsonPrimitive(progress))
            put("status", JsonPrimitive(status))
        }
        return post(SAVE_MUTATION, variables, token) { data ->
            val saved = json.decodeFromJsonElement(SaveData.serializer(), data).SaveMediaListEntry
            if (saved == null) ApiResult.Failure(AniListError.Parse("missing SaveMediaListEntry"))
            else ApiResult.Success(Unit)
        }
    }

    private suspend fun <T> post(
        query: String,
        variables: JsonObject,
        token: String?,
        decode: (JsonObject) -> ApiResult<T>,
    ): ApiResult<T> {
        val body = json.encodeToString(GraphQlRequest.serializer(), GraphQlRequest(query, variables))
        throttle.acquire()
        val response = try {
            http.post(endpoint) {
                contentType(ContentType.Application.Json)
                if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
                setBody(body)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ApiResult.Failure(AniListError.Network(e.message ?: "network error"))
        }
        parseHttpDate(response.headers[HttpHeaders.Date])?.let(onServerTime)
        val code = response.status.value
        val text = try {
            response.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ApiResult.Failure(AniListError.Network(e.message ?: "network error"))
        }
        if (code == 429) {
            return ApiResult.Failure(AniListError.RateLimited(response.headers["Retry-After"]?.toLongOrNull()))
        }
        if (!response.status.isSuccess()) {
            return ApiResult.Failure(AniListError.Http(code, text.take(200).ifBlank { null }))
        }
        val root = try {
            json.parseToJsonElement(text).jsonObject
        } catch (e: Exception) {
            return ApiResult.Failure(AniListError.Parse(e.message ?: "unparseable response"))
        }
        val errors = root["errors"]?.let { element ->
            runCatching {
                json.decodeFromJsonElement(ListSerializer(GraphQlError.serializer()), element)
            }.getOrNull()
        }
        if (!errors.isNullOrEmpty()) {
            return ApiResult.Failure(AniListError.GraphQl(errors.map { it.message ?: "Unknown GraphQL error" }))
        }
        val data = root["data"] as? JsonObject ?: JsonObject(emptyMap())
        return try {
            decode(data)
        } catch (e: Exception) {
            ApiResult.Failure(AniListError.Parse(e.message ?: "unparseable response"))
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

    @Serializable
    private data class ViewerData(val Viewer: ViewerPayload? = null)

    @Serializable
    private data class ViewerPayload(val id: Long = 0L, val name: String? = null)

    @Serializable
    private data class ListData(val MediaListCollection: MediaListCollectionPayload? = null)

    @Serializable
    private data class MediaListCollectionPayload(val lists: List<MediaListGroupPayload>? = null)

    @Serializable
    private data class MediaListGroupPayload(val entries: List<AniListListEntry>? = null)

    @Serializable
    private data class DetailData(val Media: AniListMediaDetail? = null)

    @Serializable
    private data class RelationsData(val Media: RelationsMediaPayload? = null)

    @Serializable
    private data class RelationsMediaPayload(val relations: RelationsPayload? = null)

    @Serializable
    private data class RelationsPayload(val edges: List<RelationEdgePayload>? = null)

    @Serializable
    private data class RelationEdgePayload(
        val relationType: String? = null,
        val node: RelationNodePayload? = null,
    )

    @Serializable
    private data class RelationNodePayload(
        val id: Long = 0L,
        val episodes: Int? = null,
        val format: String? = null,
        val seasonYear: Int? = null,
        val title: AniListTitle? = null,
        val coverImage: AniListCover? = null,
    )

    @Serializable
    private data class SaveData(val SaveMediaListEntry: SavedEntry? = null)

    @Serializable
    private data class SavedEntry(val id: Long? = null, val progress: Int? = null, val status: String? = null)

    companion object {
        const val DEFAULT_ENDPOINT = "https://graphql.anilist.co"

        private const val SEARCH_QUERY =
            "query (\$search: String, \$perPage: Int) { Page(perPage: \$perPage) { media(search: \$search, type: ANIME) { " +
                "id title { romaji english native userPreferred } format episodes seasonYear coverImage { large color } } } }"

        private const val VIEWER_QUERY =
            "query { Viewer { id name } }"

        private const val LIST_QUERY =
            "query (\$userId: Int) { MediaListCollection(userId: \$userId, type: ANIME) { lists { entries { " +
                "mediaId status progress updatedAt media { id title { romaji english native userPreferred } format episodes seasonYear coverImage { large color } } } } } }"

        private const val DETAIL_QUERY =
            "query (\$id: Int) { Media(id: \$id) { id description(asHtml: false) genres meanScore status episodes " +
                "studios(isMain: true) { nodes { name } } streamingEpisodes { title thumbnail url site } } }"

        private const val RELATIONS_QUERY =
            "query (\$id: Int) { Media(id: \$id, type: ANIME) { id relations { edges { relationType node { " +
                "id episodes format seasonYear title { romaji english native userPreferred } coverImage { large color } } } } } }"

        private const val SAVE_MUTATION =
            "mutation (\$mediaId: Int, \$progress: Int, \$status: MediaListStatus) { " +
                "SaveMediaListEntry(mediaId: \$mediaId, progress: \$progress, status: \$status) { id progress status } }"

        fun defaultHttpClient(): HttpClient = HttpClient(OkHttp) {
            expectSuccess = false
        }
    }
}
