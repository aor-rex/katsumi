package dev.katsumi.ui

import dev.katsumi.data.anilist.AniListError
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.library.ContinueItem
import dev.katsumi.data.library.LibraryRepository
import dev.katsumi.data.library.MatchCandidate
import dev.katsumi.data.library.ReviewItem
import dev.katsumi.data.library.ShowCard
import dev.katsumi.data.library.ShowDetail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/*
 * Plain-Kotlin UI controllers (no Android types): every screen state and
 * action is unit-testable on a fake LibraryRepository with a plain JVM.
 */

// ---------------------------------------------------------------- Review queue

/** Inline manual-search panel state for one review row. */
sealed interface ManualSearchState {
    data object Hidden : ManualSearchState

    data class Open(
        val fileUri: String,
        val query: String = "",
        val loading: Boolean = false,
        val results: List<MatchCandidate> = emptyList(),
        val error: String? = null,
        val searched: Boolean = false,
    ) : ManualSearchState
}

data class ReviewQueueUiState(
    val items: List<ReviewItem> = emptyList(),
    val search: ManualSearchState = ManualSearchState.Hidden,
    val autoMatchedFiles: Int = 0,
) {
    val count: Int get() = items.size
    val isEmpty: Boolean get() = items.isEmpty()
}

class ReviewQueueController(
    private val repo: LibraryRepository,
    private val scope: CoroutineScope,
    /** Local-only library: manual AniList search is unavailable when true. */
    private val localOnly: () -> Boolean = { false },
) {
    private val _state = MutableStateFlow(ReviewQueueUiState())
    val state: StateFlow<ReviewQueueUiState> = _state.asStateFlow()

    init {
        scope.launch {
            repo.observeReviewItems().collect { items ->
                _state.update { current ->
                    val search = current.search
                    val nextSearch = if (search is ManualSearchState.Open && items.none { it.fileUri == search.fileUri }) {
                        ManualSearchState.Hidden
                    } else {
                        search
                    }
                    current.copy(items = items, search = nextSearch)
                }
            }
        }
        scope.launch {
            repo.observeCounts().collect { counts ->
                _state.update { it.copy(autoMatchedFiles = counts.matchedFiles) }
            }
        }
    }

    /** Tap a candidate on a review card: override is saved and the row leaves the queue. */
    fun pickCandidate(item: ReviewItem, candidate: MatchCandidate) {
        scope.launch { repo.saveOverrideForFile(item.fileUri, candidate.mediaId, candidate) }
    }

    fun openSearch(fileUri: String) {
        _state.update { it.copy(search = ManualSearchState.Open(fileUri = fileUri)) }
    }

    fun updateQuery(query: String) {
        _state.update { current ->
            val search = current.search as? ManualSearchState.Open ?: return@update current
            current.copy(search = search.copy(query = query))
        }
    }

    fun submitSearch() {
        val search = _state.value.search as? ManualSearchState.Open ?: return
        val query = search.query.trim()
        if (query.isEmpty() || search.loading) return
        if (localOnly()) {
            _state.update { current ->
                val open = current.search as? ManualSearchState.Open ?: return@update current
                current.copy(
                    search = open.copy(
                        loading = false,
                        error = "Local-only library — AniList search is off",
                        searched = true,
                    ),
                )
            }
            return
        }
        _state.update { current ->
            val open = current.search as? ManualSearchState.Open ?: return@update current
            current.copy(search = open.copy(loading = true, error = null))
        }
        scope.launch {
            when (val result = repo.search(query)) {
                is ApiResult.Success -> _state.update { current ->
                    val open = current.search as? ManualSearchState.Open ?: return@update current
                    if (open.fileUri != search.fileUri) return@update current
                    current.copy(
                        search = open.copy(
                            loading = false,
                            results = result.value,
                            error = null,
                            searched = true,
                        ),
                    )
                }
                is ApiResult.Failure -> _state.update { current ->
                    val open = current.search as? ManualSearchState.Open ?: return@update current
                    if (open.fileUri != search.fileUri) return@update current
                    current.copy(
                        search = open.copy(
                            loading = false,
                            results = emptyList(),
                            error = result.error.userMessage(),
                            searched = true,
                        ),
                    )
                }
            }
        }
    }

    /** Pick a manual-search result: same override path as a card candidate. */
    fun pickSearchResult(candidate: MatchCandidate) {
        val search = _state.value.search as? ManualSearchState.Open ?: return
        _state.update { it.copy(search = ManualSearchState.Hidden) }
        scope.launch { repo.saveOverrideForFile(search.fileUri, candidate.mediaId, candidate) }
    }

    fun cancelSearch() {
        _state.update { it.copy(search = ManualSearchState.Hidden) }
    }
}

/** Human-readable text for a tracker failure (never shows a stack trace). */
fun AniListError.userMessage(): String = when (this) {
    is AniListError.Network -> "Offline — check your connection"
    is AniListError.RateLimited -> "AniList rate limit reached — try again in a minute"
    is AniListError.Http -> "AniList error ($code)"
    is AniListError.GraphQl -> "AniList rejected the search"
    is AniListError.Parse -> "Could not read AniList's answer"
}

// -------------------------------------------------------------------- Library

enum class LibraryFilter(val label: String) {
    ALL("All"),
    WATCHING("Watching"),
    COMPLETED("Completed"),
}

data class LibraryUiState(
    val shows: List<ShowCard> = emptyList(),
    val filter: LibraryFilter = LibraryFilter.ALL,
    val query: String = "",
    val reviewCount: Int = 0,
    val matchedFiles: Int = 0,
) {
    val visibleShows: List<ShowCard>
        get() = shows.filter { card ->
            val needle = query.trim()
            val matchesQuery = needle.isEmpty() || card.title.contains(needle, ignoreCase = true)
            val matchesFilter = when (filter) {
                LibraryFilter.ALL -> true
                LibraryFilter.WATCHING -> !card.isCompleted && card.currentEpisode > 0
                LibraryFilter.COMPLETED -> card.isCompleted
            }
            matchesQuery && matchesFilter
        }

    val isEmpty: Boolean get() = shows.isEmpty()

    /** "12 shows · 3 need review" (singular nouns for 1) */
    val subtitle: String
        get() = "${shows.size} ${plural(shows.size, "show")} · $reviewCount need review"
}

class LibraryController(
    private val repo: LibraryRepository,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(LibraryUiState())
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    init {
        scope.launch {
            repo.observeShowCards().collect { cards ->
                _state.update { it.copy(shows = cards) }
            }
        }
        scope.launch {
            repo.observeCounts().collect { counts ->
                _state.update { it.copy(reviewCount = counts.unmatchedFiles, matchedFiles = counts.matchedFiles) }
            }
        }
    }

    fun setFilter(filter: LibraryFilter) {
        _state.update { it.copy(filter = filter) }
    }

    fun setQuery(query: String) {
        _state.update { it.copy(query = query) }
    }
}

// ----------------------------------------------------------------- Show detail

sealed interface ShowDetailUiState {
    data object Loading : ShowDetailUiState
    data object NotFound : ShowDetailUiState
    data class Loaded(val detail: ShowDetail) : ShowDetailUiState
}

class ShowDetailController(
    private val repo: LibraryRepository,
    private val mediaId: Long,
    private val scope: CoroutineScope,
    /** Wave 5: optional hook that re-pulls the AniList list on manual refresh. */
    private val onRefresh: (suspend () -> Unit)? = null,
) {
    private val _state = MutableStateFlow<ShowDetailUiState>(ShowDetailUiState.Loading)
    val state: StateFlow<ShowDetailUiState> = _state.asStateFlow()

    init {
        scope.launch {
            repo.observeShowDetail(mediaId).collect { detail ->
                _state.value = if (detail == null) ShowDetailUiState.NotFound else ShowDetailUiState.Loaded(detail)
            }
        }
        // Wave 5: first open fetches the six AniList fields when the cache is
        // absent or older than 7 days; fresh cache and failures are silent.
        scope.launch { runCatching { repo.refreshDetailsIfStale(mediaId) } }
        // Per-episode synopses come from the secondary source; silent and only
        // for episodes that have none yet.
        scope.launch { runCatching { repo.refreshSynopsesIfMissing(mediaId) } }
    }

    /**
     * Called every time the page is shown again: a failed first fetch (offline
     * moment) is retried instead of leaving blank metadata for the session.
     * Cache freshness still prevents network calls when the data is fresh.
     */
    fun onOpen() {
        scope.launch { runCatching { repo.refreshDetailsIfStale(mediaId) } }
        scope.launch { runCatching { repo.refreshSynopsesIfMissing(mediaId) } }
    }

    /** Manual watched toggle on an episode row (writes progress + outbox). */
    fun toggleWatched(number: Int, watched: Boolean) {
        scope.launch { runCatching { repo.setEpisodeWatched(mediaId, number, watched) } }
    }

    /** Manual refresh: re-pull the list (two-way) and force-refresh the details. */
    fun refresh() {
        scope.launch {
            runCatching { repo.refreshDetails(mediaId) }
            runCatching { repo.refreshSynopsesIfMissing(mediaId) }
            runCatching { onRefresh?.invoke() }
        }
    }
}

// -------------------------------------------------------------------- Continue

sealed interface ContinueUiState {
    data object Loading : ContinueUiState
    data object Empty : ContinueUiState
    data class Item(val item: ContinueItem) : ContinueUiState
}

class ContinueController(
    repo: LibraryRepository,
    scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<ContinueUiState>(ContinueUiState.Loading)
    val state: StateFlow<ContinueUiState> = _state.asStateFlow()

    init {
        scope.launch {
            repo.observeContinue().collect { item ->
                _state.value = if (item == null) ContinueUiState.Empty else ContinueUiState.Item(item)
            }
        }
    }
}
