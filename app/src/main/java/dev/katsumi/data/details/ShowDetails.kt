package dev.katsumi.data.details

import dev.katsumi.data.anilist.AniListDetailApi
import dev.katsumi.data.anilist.AniListError
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.anilist.cleanSynopsis
import dev.katsumi.data.db.LibraryDao

/**
 * Wave 5: AniList show detail cache.
 *
 * The Show detail page shows six AniList fields (synopsis, genres, score,
 * total episodes, airing status, studio). They are fetched once when the page
 * is first opened, cached on the `shows` row, and refreshed only when the
 * cached copy is older than 7 days (or absent). A fresh cache never touches
 * the network; a failed fetch keeps the cached copy and stays silent.
 */
object DetailsPolicy {
    /** Cache lifetime: 7 days in milliseconds. */
    const val REFRESH_AFTER_MS = 7L * 24 * 60 * 60 * 1000

    /** Stale when never fetched, or when the cached copy is 7 days old or more. */
    fun isStale(fetchedAt: Long?, now: Long): Boolean =
        fetchedAt == null || now - fetchedAt >= REFRESH_AFTER_MS
}

/** Genre list -> comma-separated room column. */
fun encodeGenres(genres: List<String>): String? =
    genres.map { it.trim() }.filter { it.isNotEmpty() }
        .takeIf { it.isNotEmpty() }
        ?.joinToString(",")

/** Comma-separated room column -> genre list. */
fun decodeGenres(raw: String?): List<String> =
    raw?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

sealed interface DetailsOutcome {
    /** Fetched from AniList and written to the cache. */
    data object Updated : DetailsOutcome

    /** Cache is fresh (or forced refresh not needed) — zero network calls. */
    data object Fresh : DetailsOutcome

    /** Unknown show id; nothing to do. */
    data object NoShow : DetailsOutcome

    /** Network/HTTP/parse failure — the cached copy (if any) stays as is. */
    data class Failed(val error: AniListError) : DetailsOutcome
}

/** Seam used by the repository/controller so tests can record refresh calls. */
interface DetailsRefresher {
    suspend fun refreshIfStale(mediaId: Long, force: Boolean = false): DetailsOutcome
}

class ShowDetailsRepository(
    private val dao: LibraryDao,
    private val api: AniListDetailApi,
    private val clock: () -> Long = System::currentTimeMillis,
) : DetailsRefresher {

    override suspend fun refreshIfStale(mediaId: Long, force: Boolean): DetailsOutcome {
        val now = clock()
        val show = dao.getShow(mediaId) ?: return DetailsOutcome.NoShow
        if (!force && !DetailsPolicy.isStale(show.detailFetchedAt, now)) return DetailsOutcome.Fresh
        return when (val result = api.mediaDetail(mediaId)) {
            is ApiResult.Failure -> DetailsOutcome.Failed(result.error)
            is ApiResult.Success -> {
                val d = result.value
                dao.upsertShow(
                    show.copy(
                        synopsis = cleanSynopsis(d.description),
                        genres = encodeGenres(d.genres),
                        score = d.score(),
                        airingStatus = d.status?.trim()?.takeIf { it.isNotEmpty() },
                        studio = d.mainStudio(),
                        episodes = d.episodes?.takeIf { it > 0 } ?: show.episodes,
                        detailFetchedAt = now,
                    ),
                )
                DetailsOutcome.Updated
            }
        }
    }
}
