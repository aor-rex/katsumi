package dev.katsumi.ui

import dev.katsumi.data.library.ShowDetail
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 5: show detail controller triggers the 7-day detail refresh on first
 * open and force-refreshes on manual refresh; the cached six fields reach the
 * UI state; text formatting for the extra fields.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Wave5DetailsControllerTest {

    private fun detail(
        synopsis: String? = "An elf mage travels.",
        genres: List<String> = listOf("Adventure", "Drama"),
        score: Int? = 84,
        airingStatus: String? = "FINISHED",
        studio: String? = "Madhouse",
    ) = ShowDetail(
        mediaId = 154587,
        title = "Sousou no Frieren",
        format = "TV",
        year = 2023,
        totalEpisodes = 28,
        synopsis = synopsis,
        genres = genres,
        score = score,
        airingStatus = airingStatus,
        studio = studio,
    )

    @Test
    fun W5C1_firstOpenAsksRepositoryToRefreshStaleDetails() = runTest {
        val repo = FakeLibraryRepository()
        repo.details[154587] = MutableStateFlow(detail())
        val controller = ShowDetailController(repo, 154587, backgroundScope)
        runCurrent()

        assertEquals(listOf(154587L), repo.staleDetailRefreshes)
        assertTrue(repo.detailRefreshes.isEmpty()) // stale check only; no forced refresh
        val loaded = controller.state.value as ShowDetailUiState.Loaded
        assertEquals("An elf mage travels.", loaded.detail.synopsis)
        assertEquals(listOf("Adventure", "Drama"), loaded.detail.genres)
        assertEquals(84, loaded.detail.score)
        assertEquals("FINISHED", loaded.detail.airingStatus)
        assertEquals("Madhouse", loaded.detail.studio)
    }

    @Test
    fun W5C2_manualRefreshForceRefreshesDetailsAndRepullsList() = runTest {
        val repo = FakeLibraryRepository()
        repo.details[154587] = MutableStateFlow(detail())
        var repulls = 0
        val controller = ShowDetailController(
            repo,
            154587,
            backgroundScope,
            onRefresh = { repulls++ },
        )
        runCurrent()

        controller.refresh()
        runCurrent()

        assertEquals(listOf(154587L), repo.detailRefreshes)
        assertEquals(1, repo.staleDetailRefreshes.size) // still only the first-open call
        assertEquals(1, repulls)
    }

    @Test
    fun W5C5_reopeningThePageRetriesStaleDetails() = runTest {
        val repo = FakeLibraryRepository()
        repo.details[154587] = MutableStateFlow(detail())
        val controller = ShowDetailController(repo, 154587, backgroundScope)
        runCurrent()
        assertEquals(1, repo.staleDetailRefreshes.size) // first open

        // Re-entering the screen calls onOpen again: a failed first fetch retries.
        controller.onOpen()
        runCurrent()
        assertEquals(listOf(154587L, 154587L), repo.staleDetailRefreshes)
    }

    @Test
    fun W5C3_pageWithoutCachedDetailsHasNoExtraFields() = runTest {
        val repo = FakeLibraryRepository()
        repo.details[154587] = MutableStateFlow(
            detail(synopsis = null, genres = emptyList(), score = null, airingStatus = null, studio = null),
        )
        val controller = ShowDetailController(repo, 154587, backgroundScope)
        runCurrent()

        val d = (controller.state.value as ShowDetailUiState.Loaded).detail
        assertNull(d.synopsis)
        assertTrue(d.genres.isEmpty())
        assertNull(d.score)
        assertNull(d.airingStatus)
        assertNull(d.studio)
        assertNull(UiFormat.detailFacts(d))
        assertNull(UiFormat.genresLabel(d.genres))
        assertEquals("Sousou no Frieren", d.title) // the rest of the page still renders
    }

    @Test
    fun W5C4_uiFormatLabelsForScoreStudioAiringAndGenres() = runTest {
        val d = detail()
        assertEquals("84%", UiFormat.scoreLabel(84))
        assertNull(UiFormat.scoreLabel(0))
        assertNull(UiFormat.scoreLabel(null))
        assertEquals("84% · Madhouse · FINISHED", UiFormat.detailFacts(d))
        assertEquals("Adventure · Drama", UiFormat.genresLabel(d.genres))
        assertNull(UiFormat.genresLabel(listOf(" ", "")))
        assertNull(UiFormat.airingLabel(null))
        assertNull(UiFormat.airingLabel("  "))
        assertEquals("RELEASING", UiFormat.airingLabel(" RELEASING "))
        // score 0 hidden from the facts line, studio/airing still shown
        assertEquals("Madhouse", UiFormat.detailFacts(detail(score = 0, airingStatus = null)))
    }
}
