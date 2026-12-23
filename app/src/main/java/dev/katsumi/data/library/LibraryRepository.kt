package dev.katsumi.data.library

import dev.katsumi.data.anilist.ApiResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Single read/write entry the UI controllers use. The Room implementation is
 * [RoomLibraryRepository]; unit tests inject a fake.
 */
interface LibraryRepository {
    /** Unmatched files waiting in the review queue (newest scan state). */
    fun observeReviewItems(): Flow<List<ReviewItem>>

    /** Matched shows with cover, title and episode progress. */
    fun observeShowCards(): Flow<List<ShowCard>>

    /** One show with its episode list and per-episode progress; null when unknown. */
    fun observeShowDetail(mediaId: Long): Flow<ShowDetail?>

    /** Most recent in-progress (started, not watched) episode, or null. */
    fun observeContinue(): Flow<ContinueItem?>

    /** Show / matched-file / unmatched-file counts for headers and Settings. */
    fun observeCounts(): Flow<LibraryCounts>

    /**
     * Saves a permanent override for the file's normalised pattern, rematches
     * the file to [mediaId] and makes the row leave the review queue.
     * [media] carries the picked candidate's metadata when available.
     */
    suspend fun saveOverrideForFile(fileUri: String, mediaId: Long, media: MatchCandidate? = null)

    /** Manual AniList search for the review queue; candidates carry match %. */
    suspend fun search(query: String): ApiResult<List<MatchCandidate>>

    /** Imports the results of one scan (resolve + persist each file). */
    suspend fun importScan(files: List<ScannedFile>)

    /**
     * Wave 5: fetch the six AniList detail fields when the cached copy is
     * absent or older than 7 days. Silent on failure; never throws.
     */
    suspend fun refreshDetailsIfStale(mediaId: Long)

    /** Wave 5: manual refresh — fetch the detail fields ignoring cache age. */
    suspend fun refreshDetails(mediaId: Long)

    /**
     * Fills per-episode synopses from the secondary source (Kitsu) when an
     * episode has none. Silent on failure; a no-op by default.
     */
    suspend fun refreshSynopsesIfMissing(mediaId: Long) {}

    /** Marks one episode watched/unwatched by hand (writes progress + outbox). */
    suspend fun setEpisodeWatched(mediaId: Long, episode: Int, watched: Boolean) {}

    /** Totals for Settings -> Statistics. */
    fun observeStats(): Flow<LibraryStats> = flowOf(LibraryStats())
}
