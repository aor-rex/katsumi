package dev.katsumi.ui

import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.library.ContinueItem
import dev.katsumi.data.library.LibraryCounts
import dev.katsumi.data.library.LibraryRepository
import dev.katsumi.data.library.MatchCandidate
import dev.katsumi.data.library.ReviewItem
import dev.katsumi.data.library.ScannedFile
import dev.katsumi.data.library.ShowCard
import dev.katsumi.data.library.ShowDetail
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * In-memory fake behind the Wave 2 controller tests. No Room, no network,
 * no Android types: the controllers only see the LibraryRepository interface.
 */
class FakeLibraryRepository : LibraryRepository {
    val reviewItems = MutableStateFlow<List<ReviewItem>>(emptyList())
    val showCards = MutableStateFlow<List<ShowCard>>(emptyList())
    val counts = MutableStateFlow(LibraryCounts())
    val continueItem = MutableStateFlow<ContinueItem?>(null)
    val details = mutableMapOf<Long, MutableStateFlow<ShowDetail?>>()

    var searchHandler: suspend (String) -> ApiResult<List<MatchCandidate>> = { ApiResult.Success(emptyList()) }
    val searchQueries = mutableListOf<String>()
    val saved = mutableListOf<SavedOverride>()
    val imported = mutableListOf<List<ScannedFile>>()
    val staleDetailRefreshes = mutableListOf<Long>()
    val detailRefreshes = mutableListOf<Long>()

    data class SavedOverride(val fileUri: String, val mediaId: Long, val candidate: MatchCandidate?)

    override fun observeReviewItems(): StateFlow<List<ReviewItem>> = reviewItems
    override fun observeShowCards(): StateFlow<List<ShowCard>> = showCards
    override fun observeShowDetail(mediaId: Long): StateFlow<ShowDetail?> =
        details.getOrPut(mediaId) { MutableStateFlow(null) }
    override fun observeContinue(): StateFlow<ContinueItem?> = continueItem
    override fun observeCounts(): StateFlow<LibraryCounts> = counts

    override suspend fun saveOverrideForFile(fileUri: String, mediaId: Long, media: MatchCandidate?) {
        saved += SavedOverride(fileUri, mediaId, media)
        // Same effect as the Room repository: the row leaves the queue and counts move.
        val remaining = reviewItems.value.filterNot { it.fileUri == fileUri }
        reviewItems.value = remaining
        counts.value = counts.value.copy(
            unmatchedFiles = remaining.size,
            matchedFiles = counts.value.matchedFiles + 1,
        )
    }

    override suspend fun search(query: String): ApiResult<List<MatchCandidate>> {
        searchQueries += query
        return searchHandler(query)
    }

    override suspend fun importScan(files: List<ScannedFile>) {
        imported += files
    }

    override suspend fun refreshDetailsIfStale(mediaId: Long) {
        staleDetailRefreshes += mediaId
    }

    override suspend fun refreshDetails(mediaId: Long) {
        detailRefreshes += mediaId
    }
}
