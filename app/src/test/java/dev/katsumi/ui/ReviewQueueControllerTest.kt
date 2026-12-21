package dev.katsumi.ui

import dev.katsumi.data.anilist.AniListError
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.library.LibraryCounts
import dev.katsumi.data.library.MatchCandidate
import dev.katsumi.data.library.ReviewItem
import dev.katsumi.data.library.ReviewReason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 2 Review queue state, on a fake repository (pure JVM, virtual time).
 * Covers: unmatched rows + parse fields, candidates with match %, tap -> override
 * saved -> row leaves queue, footer count, manual search state, empty state.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReviewQueueControllerTest {

    private fun candidate(
        mediaId: Long,
        title: String,
        year: Int? = null,
        matchPercent: Int = 0,
    ) = MatchCandidate(mediaId = mediaId, title = title, year = year, matchPercent = matchPercent)

    private fun item(
        uri: String,
        fileName: String = uri.substringAfterLast('/'),
        title: String = "FRIEREN",
        episode: Int = 15,
        resolution: String? = "1080p",
        confidencePercent: Int? = 82,
        reason: ReviewReason = ReviewReason.AMBIGUOUS,
        candidates: List<MatchCandidate> = listOf(
            candidate(154587, "Frieren", 2023, 96),
            candidate(1, "Frieren OVA", 2024, 41),
        ),
    ) = ReviewItem(
        fileUri = uri,
        fileName = fileName,
        title = title,
        season = 1,
        episode = episode,
        resolution = resolution,
        group = "SubPlease",
        confidencePercent = confidencePercent,
        reason = reason,
        candidates = candidates,
    )

    @Test
    fun R1_reviewQueueExposesUnmatchedRowsWithParseFieldsAndConfidence() = runTest {
        val repo = FakeLibraryRepository()
        repo.reviewItems.value = listOf(
            item(uri = "u1", fileName = "[SubPlease] FRIEREN - 15 (1080p).mkv"),
            item(uri = "u2", fileName = "one piece 1156 v2.mp4", title = "one piece", episode = 1156, resolution = null, confidencePercent = 78),
        )
        val controller = ReviewQueueController(repo, backgroundScope)
        runCurrent()

        val state = controller.state.value
        assertEquals(2, state.count)
        assertFalse(state.isEmpty)
        val first = state.items[0]
        assertEquals("u1", first.fileUri)
        assertEquals("[SubPlease] FRIEREN - 15 (1080p).mkv", first.fileName)
        assertEquals("FRIEREN", first.title)
        assertEquals(15, first.episode)
        assertEquals("1080p", first.resolution)
        assertEquals(82, first.confidencePercent)
        assertEquals(1, first.season)
        val second = state.items[1]
        assertEquals(1156, second.episode)
        assertNull(second.resolution)
        assertEquals(78, second.confidencePercent)
    }

    @Test
    fun R2_candidatesCarryTitleYearAndMatchPercent() = runTest {
        val repo = FakeLibraryRepository()
        repo.reviewItems.value = listOf(item(uri = "u1"))
        val controller = ReviewQueueController(repo, backgroundScope)
        runCurrent()

        val candidates = controller.state.value.items.single().candidates
        assertEquals(2, candidates.size)
        assertEquals(listOf("Frieren", "Frieren OVA"), candidates.map { it.title })
        assertEquals(listOf(2023, 2024), candidates.map { it.year })
        assertEquals(listOf(96, 41), candidates.map { it.matchPercent })
        assertEquals(listOf(154587L, 1L), candidates.map { it.mediaId })
    }

    @Test
    fun R3_tapCandidateSavesOverrideAndRowLeavesQueue() = runTest {
        val repo = FakeLibraryRepository()
        repo.reviewItems.value = listOf(item(uri = "u1"), item(uri = "u2", title = "one piece"))
        repo.counts.value = LibraryCounts(shows = 1, matchedFiles = 5, unmatchedFiles = 2)
        val controller = ReviewQueueController(repo, backgroundScope)
        runCurrent()
        assertEquals(2, controller.state.value.count)

        val target = controller.state.value.items.first { it.fileUri == "u1" }
        val pick = target.candidates.first()
        controller.pickCandidate(target, pick)
        runCurrent()

        val saved = repo.saved.single()
        assertEquals("u1", saved.fileUri)
        assertEquals(154587L, saved.mediaId)
        assertEquals(pick, saved.candidate)
        assertEquals(1, controller.state.value.count)
        assertEquals(listOf("u2"), controller.state.value.items.map { it.fileUri })
        assertEquals(6, controller.state.value.autoMatchedFiles)
    }

    @Test
    fun R4_footerCountShowsAutoMatchedFilesAndRemainingQueueCount() = runTest {
        val repo = FakeLibraryRepository()
        repo.reviewItems.value = listOf(item(uri = "u1"), item(uri = "u2"), item(uri = "u3"))
        repo.counts.value = LibraryCounts(shows = 12, matchedFiles = 211, unmatchedFiles = 3)
        val controller = ReviewQueueController(repo, backgroundScope)
        runCurrent()

        assertEquals(3, controller.state.value.count)
        assertEquals(211, controller.state.value.autoMatchedFiles)
    }

    @Test
    fun R5_manualSearchStateLifecycleLoadingResultsAndError() = runTest {
        val repo = FakeLibraryRepository()
        repo.reviewItems.value = listOf(item(uri = "u1"))
        val gate = CompletableDeferred<ApiResult<List<MatchCandidate>>>()
        repo.searchHandler = { gate.await() }
        val controller = ReviewQueueController(repo, backgroundScope)
        runCurrent()

        controller.openSearch("u1")
        val opened = controller.state.value.search as ManualSearchState.Open
        assertEquals("u1", opened.fileUri)
        assertEquals("", opened.query)
        assertFalse(opened.loading)
        assertFalse(opened.searched)

        // Blank query never hits the tracker.
        controller.updateQuery("   ")
        controller.submitSearch()
        runCurrent()
        assertTrue(repo.searchQueries.isEmpty())

        controller.updateQuery("Frieren")
        assertEquals("Frieren", (controller.state.value.search as ManualSearchState.Open).query)
        controller.submitSearch()
        runCurrent()
        assertTrue((controller.state.value.search as ManualSearchState.Open).loading)

        gate.complete(ApiResult.Success(listOf(candidate(999, "Frieren: Beyond Journey's End", 2023, 88))))
        runCurrent()
        val done = controller.state.value.search as ManualSearchState.Open
        assertFalse(done.loading)
        assertTrue(done.searched)
        assertNull(done.error)
        assertEquals(1, done.results.size)
        assertEquals("Frieren: Beyond Journey's End", done.results.single().title)
        assertEquals(88, done.results.single().matchPercent)
        assertEquals(listOf("Frieren"), repo.searchQueries)

        // Tracker failure surfaces a readable error and no results.
        repo.searchHandler = { ApiResult.Failure(AniListError.Network("offline")) }
        controller.updateQuery("One Piece")
        controller.submitSearch()
        runCurrent()
        val failed = controller.state.value.search as ManualSearchState.Open
        assertFalse(failed.loading)
        assertTrue(failed.results.isEmpty())
        assertEquals("Offline — check your connection", failed.error)
        assertEquals("u1", failed.fileUri)
    }

    @Test
    fun R6_pickSearchResultSavesOverrideClosesSearchAndRowLeavesQueue() = runTest {
        val repo = FakeLibraryRepository()
        repo.reviewItems.value = listOf(item(uri = "u1"))
        val hit = candidate(7, "One Piece", 1999, 91)
        repo.searchHandler = { ApiResult.Success(listOf(hit)) }
        val controller = ReviewQueueController(repo, backgroundScope)
        runCurrent()

        controller.openSearch("u1")
        controller.updateQuery("One Piece")
        controller.submitSearch()
        runCurrent()
        controller.pickSearchResult((controller.state.value.search as ManualSearchState.Open).results.single())
        runCurrent()

        assertEquals(ManualSearchState.Hidden, controller.state.value.search)
        val saved = repo.saved.single()
        assertEquals("u1", saved.fileUri)
        assertEquals(7L, saved.mediaId)
        assertEquals("One Piece", saved.candidate?.title)
        assertTrue(controller.state.value.isEmpty)
    }

    @Test
    fun R7_cancelSearchHidesPanelWithoutSaving() = runTest {
        val repo = FakeLibraryRepository()
        repo.reviewItems.value = listOf(item(uri = "u1"))
        val controller = ReviewQueueController(repo, backgroundScope)
        runCurrent()

        controller.openSearch("u1")
        controller.updateQuery("Frieren")
        controller.cancelSearch()
        assertEquals(ManualSearchState.Hidden, controller.state.value.search)
        assertTrue(repo.saved.isEmpty())
        assertTrue(repo.searchQueries.isEmpty())
        assertEquals(1, controller.state.value.count)
    }

    @Test
    fun R8_emptyStateWhenEverythingIsMatched() = runTest {
        val repo = FakeLibraryRepository()
        repo.counts.value = LibraryCounts(shows = 4, matchedFiles = 37, unmatchedFiles = 0)
        val controller = ReviewQueueController(repo, backgroundScope)
        runCurrent()

        val state = controller.state.value
        assertTrue(state.isEmpty)
        assertEquals(0, state.count)
        assertTrue(state.items.isEmpty())
        assertEquals(37, state.autoMatchedFiles)
    }

    @Test
    fun R9_searchPanelClosesWhenItsRowLeavesTheQueue() = runTest {
        val repo = FakeLibraryRepository()
        repo.reviewItems.value = listOf(item(uri = "u1"), item(uri = "u2"))
        val controller = ReviewQueueController(repo, backgroundScope)
        runCurrent()

        controller.openSearch("u1")
        controller.updateQuery("Frieren")
        assertTrue(controller.state.value.search is ManualSearchState.Open)

        // Row resolved elsewhere (e.g. next scan applied an override): panel closes.
        repo.reviewItems.value = listOf(item(uri = "u2"))
        runCurrent()
        assertEquals(ManualSearchState.Hidden, controller.state.value.search)
        assertEquals(1, controller.state.value.count)
    }

    @Test
    fun R10_noCandidateRowKeepsManualSearchPath() = runTest {
        val repo = FakeLibraryRepository()
        repo.reviewItems.value = listOf(
            item(uri = "u1", title = "Unknown Show", episode = 2, resolution = null, confidencePercent = null,
                reason = ReviewReason.NO_RESULTS, candidates = emptyList()),
            item(uri = "u2", title = "Offline Show", episode = 4, resolution = "720p", confidencePercent = null,
                reason = ReviewReason.SEARCH_FAILED, candidates = emptyList()),
        )
        val controller = ReviewQueueController(repo, backgroundScope)
        runCurrent()

        val items = controller.state.value.items
        assertEquals(2, items.size)
        assertTrue(items[0].candidates.isEmpty())
        assertEquals(ReviewReason.NO_RESULTS, items[0].reason)
        assertNull(items[0].confidencePercent)
        assertTrue(items[1].candidates.isEmpty())
        assertEquals(ReviewReason.SEARCH_FAILED, items[1].reason)
        assertEquals("parsed: title \"Unknown Show\" · ep 2 · no candidates", UiFormat.parseLine(items[0]))
    }

    @Test
    fun R11_localOnlyBlocksManualSearchWithoutCallingTheRepository() = runTest {
        val repo = FakeLibraryRepository()
        repo.reviewItems.value = listOf(item(uri = "u1"))
        val controller = ReviewQueueController(repo, backgroundScope, localOnly = { true })
        runCurrent()

        controller.openSearch("u1")
        controller.updateQuery("Frieren")
        controller.submitSearch()
        runCurrent()

        val search = controller.state.value.search as ManualSearchState.Open
        assertTrue(search.searched)
        assertFalse(search.loading)
        assertTrue(search.error.orEmpty().contains("Local-only"))
        assertTrue(search.results.isEmpty())
        assertTrue(repo.searchQueries.isEmpty())
    }
}
