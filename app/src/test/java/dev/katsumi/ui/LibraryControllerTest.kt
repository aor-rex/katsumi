package dev.katsumi.ui

import dev.katsumi.data.library.ContinueItem
import dev.katsumi.data.library.EpisodeRow
import dev.katsumi.data.library.LibraryCounts
import dev.katsumi.data.library.ShowCard
import dev.katsumi.data.library.ShowDetail
import dev.katsumi.data.library.WatchStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 2 Library state on a fake repository (pure JVM, virtual time).
 * Covers: show cards (cover/title/progress), review badge, filters, empty state,
 * show detail episode list, Continue = most recent in-progress episode.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryControllerTest {

    private fun card(
        mediaId: Long,
        title: String,
        total: Int,
        watched: Int,
        current: Int,
        completed: Boolean = false,
    ) = ShowCard(
        mediaId = mediaId,
        title = title,
        coverUrl = "https://img/$mediaId.jpg",
        coverColor = 0xFF42275B,
        format = "TV",
        totalEpisodes = total,
        watchedEpisodes = watched,
        currentEpisode = current,
        isCompleted = completed,
        progressFraction = if (total > 0) watched.toFloat() / total else 0f,
    )

    @Test
    fun L1_showCardsCarryCoverTitleAndEpisodeProgress() = runTest {
        val repo = FakeLibraryRepository()
        repo.showCards.value = listOf(
            card(154587, "Frieren", total = 28, watched = 14, current = 14),
            card(2, "Fate/Zero", total = 13, watched = 13, current = 13, completed = true),
            card(3, "Vinland Saga", total = 24, watched = 0, current = 0),
        )
        val controller = LibraryController(repo, backgroundScope)
        runCurrent()

        val shows = controller.state.value.shows
        assertEquals(3, shows.size)
        assertEquals("Frieren", shows[0].title)
        assertEquals("https://img/154587.jpg", shows[0].coverUrl)
        assertEquals(0xFF42275BL, shows[0].coverColor)
        assertEquals("EP 14/28", UiFormat.episodeLabel(shows[0]))
        assertFalse(shows[0].isCompleted)
        assertEquals(0.5f, shows[0].progressFraction, 0.0001f)
        assertEquals("EP 13/13 ✓", UiFormat.episodeLabel(shows[1]))
        assertTrue(shows[1].isCompleted)
        assertEquals("EP 0/24", UiFormat.episodeLabel(shows[2]))
    }

    @Test
    fun L2_reviewBadgeAndHeaderSubtitleComeFromCounts() = runTest {
        val repo = FakeLibraryRepository()
        repo.showCards.value = (1..12).map { card(it.toLong(), "Show $it", 12, 0, 0) }
        repo.counts.value = LibraryCounts(shows = 12, matchedFiles = 40, unmatchedFiles = 3)
        val controller = LibraryController(repo, backgroundScope)
        runCurrent()

        val state = controller.state.value
        assertEquals(3, state.reviewCount) // Review tab badge
        assertEquals(40, state.matchedFiles)
        assertEquals("12 shows · 3 need review", state.subtitle)
    }

    @Test
    fun L3_filtersAllWatchingCompletedAndLibrarySearch() = runTest {
        val repo = FakeLibraryRepository()
        repo.showCards.value = listOf(
            card(154587, "Frieren", total = 28, watched = 14, current = 14),
            card(2, "Fate/Zero", total = 13, watched = 13, current = 13, completed = true),
            card(3, "Vinland Saga", total = 24, watched = 0, current = 0),
        )
        val controller = LibraryController(repo, backgroundScope)
        runCurrent()

        assertEquals(listOf("Frieren", "Fate/Zero", "Vinland Saga"), controller.state.value.visibleShows.map { it.title })

        controller.setFilter(LibraryFilter.WATCHING)
        assertEquals(listOf("Frieren"), controller.state.value.visibleShows.map { it.title })

        controller.setFilter(LibraryFilter.COMPLETED)
        assertEquals(listOf("Fate/Zero"), controller.state.value.visibleShows.map { it.title })

        controller.setFilter(LibraryFilter.ALL)
        controller.setQuery("frie")
        assertEquals(listOf("Frieren"), controller.state.value.visibleShows.map { it.title })

        controller.setQuery("no such show")
        assertTrue(controller.state.value.visibleShows.isEmpty())
        assertFalse(controller.state.value.isEmpty)
    }

    @Test
    fun L4_emptyLibraryState() = runTest {
        val controller = LibraryController(FakeLibraryRepository(), backgroundScope)
        runCurrent()

        val state = controller.state.value
        assertTrue(state.isEmpty)
        assertTrue(state.visibleShows.isEmpty())
        assertEquals("0 shows · 0 need review", state.subtitle)
    }

    @Test
    fun D1_showDetailLoadedFromRepositoryExposesEpisodeList() = runTest {
        val repo = FakeLibraryRepository()
        val episodes = listOf(
            EpisodeRow(1, fileUri = "u1", fileName = "Frieren - 01.mkv", group = "SubPlease", resolution = "1080p", watched = true),
            EpisodeRow(2, fileUri = "u2", fileName = "Frieren - 02.mkv", group = "SubPlease", resolution = "1080p", watched = true),
            EpisodeRow(3, fileUri = "u3", fileName = "Frieren - 03.mkv", group = "SubPlease", resolution = "1080p", upNext = true),
        )
        repo.details[154587] = kotlinx.coroutines.flow.MutableStateFlow(
            ShowDetail(
                mediaId = 154587,
                title = "Sousou no Frieren",
                coverUrl = "https://img/f.jpg",
                format = "TV",
                year = 2023,
                totalEpisodes = 28,
                watchedEpisodes = 2,
                status = WatchStatus.WATCHING,
                currentEpisode = 2,
                nextEpisode = episodes[2],
                episodes = episodes,
            ),
        )
        val controller = ShowDetailController(repo, 154587, backgroundScope)
        assertTrue(controller.state.value is ShowDetailUiState.Loading)
        runCurrent()

        val loaded = controller.state.value as ShowDetailUiState.Loaded
        val detail = loaded.detail
        assertEquals("Sousou no Frieren", detail.title)
        assertEquals("2023 · TV", UiFormat.showMeta(detail))
        assertEquals("WATCHING · EP 2/28", UiFormat.detailStatusLabel(detail))
        assertEquals(listOf(1, 2, 3), detail.episodes.map { it.number })
        assertEquals("Episode 3", "Episode ${detail.nextEpisode!!.number}")
        assertEquals(3, detail.nextEpisode!!.number)
        assertEquals(
            "SubPlease · 1080p · Frieren - 03.mkv",
            UiFormat.episodeSubtitle(detail.episodes[2].group, detail.episodes[2].resolution, detail.episodes[2].fileName),
        )
    }

    @Test
    fun D2_unknownShowDetailGoesToNotFound() = runTest {
        val repo = FakeLibraryRepository()
        val controller = ShowDetailController(repo, 42, backgroundScope)
        runCurrent()
        assertEquals(ShowDetailUiState.NotFound, controller.state.value)
    }

    @Test
    fun C1_continueShowsMostRecentInProgressEpisode() = runTest {
        val repo = FakeLibraryRepository()
        repo.continueItem.value = ContinueItem(
            mediaId = 154587,
            showTitle = "Sousou no Frieren",
            episode = 15,
            positionMs = 432_000L,
            durationMs = 1_440_000L,
            coverUrl = "https://img/f.jpg",
            fileName = "Frieren - 15.mkv",
            updatedAt = 999L,
        )
        val controller = ContinueController(repo, backgroundScope)
        assertTrue(controller.state.value is ContinueUiState.Loading)
        runCurrent()

        val state = controller.state.value as ContinueUiState.Item
        assertEquals("Sousou no Frieren", state.item.showTitle)
        assertEquals(15, state.item.episode)
        assertEquals("30% · 7m 12s / 24m 00s", UiFormat.continueProgress(state.item))
    }

    @Test
    fun C2_continueIsEmptyWhenNothingIsInProgress() = runTest {
        val repo = FakeLibraryRepository()
        repo.continueItem.value = null
        val controller = ContinueController(repo, backgroundScope)
        runCurrent()
        assertEquals(ContinueUiState.Empty, controller.state.value)
    }

    @Test
    fun C3_continueUpdatesWhenTheInProgressEpisodeChanges() = runTest {
        val repo = FakeLibraryRepository()
        repo.continueItem.value = ContinueItem(1, "Show A", 3, 1_000L, 24_000L)
        val controller = ContinueController(repo, backgroundScope)
        runCurrent()
        assertEquals(3, (controller.state.value as ContinueUiState.Item).item.episode)

        repo.continueItem.value = ContinueItem(2, "Show B", 9, 2_000L, 24_000L)
        runCurrent()
        val next = controller.state.value as ContinueUiState.Item
        assertEquals("Show B", next.item.showTitle)
        assertEquals(9, next.item.episode)

        repo.continueItem.value = null
        runCurrent()
        assertEquals(ContinueUiState.Empty, controller.state.value)
    }
}
