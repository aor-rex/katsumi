package dev.katsumi.ui

import dev.katsumi.data.library.ContinueItem
import dev.katsumi.data.library.EpisodeRow
import dev.katsumi.data.library.ReviewItem
import dev.katsumi.data.library.ShowCard
import dev.katsumi.data.library.ShowDetail
import dev.katsumi.data.library.WatchStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/** Wave 2 text formatting for the review/library/continue screens (pure JVM). */
class UiFormatTest {

    private fun item(
        title: String = "FRIEREN",
        episode: Int = 15,
        resolution: String? = "1080p",
        confidencePercent: Int? = 82,
    ) = ReviewItem(
        fileUri = "u",
        fileName = "file.mkv",
        title = title,
        season = 1,
        episode = episode,
        resolution = resolution,
        confidencePercent = confidencePercent,
    )

    @Test
    fun F1_parseLineShowsTitleEpisodeResolutionAndConfidence() {
        assertEquals(
            "parsed: title \"FRIEREN\" · ep 15 · 1080p · 82% confident",
            UiFormat.parseLine(item()),
        )
    }

    @Test
    fun F2_parseLineOmitsMissingResolutionAndHandlesNoConfidence() {
        assertEquals(
            "parsed: title \"one piece\" · ep 1156 · 91% confident",
            UiFormat.parseLine(item(title = "one piece", episode = 1156, resolution = null, confidencePercent = 91)),
        )
        assertEquals(
            "parsed: title \"Unknown\" · ep 2 · 0% confident",
            UiFormat.parseLine(item(title = "Unknown", episode = 2, resolution = null, confidencePercent = 0)),
        )
        assertEquals(
            "parsed: title \"Unknown\" · ep 2 · no candidates",
            UiFormat.parseLine(item(title = "Unknown", episode = 2, resolution = null, confidencePercent = null)),
        )
    }

    @Test
    fun F3_episodeLabelShowsProgressAndCompletionTick() {
        assertEquals("EP 14/28", UiFormat.episodeLabel(ShowCard(1, "Frieren", totalEpisodes = 28, currentEpisode = 14)))
        assertEquals("EP 13/13 ✓", UiFormat.episodeLabel(ShowCard(1, "Fate/Zero", totalEpisodes = 13, currentEpisode = 13, isCompleted = true)))
        assertEquals("EP 0/24", UiFormat.episodeLabel(ShowCard(1, "Vinland Saga", totalEpisodes = 24, currentEpisode = 0)))
        assertEquals("no episodes", UiFormat.episodeLabel(ShowCard(1, "Empty", totalEpisodes = 0)))
    }

    @Test
    fun F4_showMetaAndStatusPill() {
        val watching = ShowDetail(1, "Frieren", format = "TV", year = 2023, totalEpisodes = 28, currentEpisode = 14, status = WatchStatus.WATCHING)
        assertEquals("2023 · TV", UiFormat.showMeta(watching))
        assertEquals("WATCHING · EP 14/28", UiFormat.detailStatusLabel(watching))
        assertEquals("COMPLETED · EP 13/13", UiFormat.detailStatusLabel(watching.copy(status = WatchStatus.COMPLETED, totalEpisodes = 13, currentEpisode = 13)))
        assertEquals("NOT STARTED · EP 0/24", UiFormat.detailStatusLabel(watching.copy(status = WatchStatus.NOT_STARTED, totalEpisodes = 24, currentEpisode = 0)))
        assertEquals("NOT STARTED", UiFormat.detailStatusLabel(watching.copy(status = WatchStatus.NOT_STARTED, totalEpisodes = 0, currentEpisode = 0)))
        assertEquals("", UiFormat.showMeta(watching.copy(year = null, format = null)))
        assertEquals("TV", UiFormat.showMeta(watching.copy(year = null)))
    }

    @Test
    fun F5_episodeSubtitleJoinsGroupResolutionAndFileName() {
        assertEquals(
            "SubsPlease · 1080p · [SubPlease] Frieren - 15 (1080p).mkv",
            UiFormat.episodeSubtitle("SubsPlease", "1080p", "[SubPlease] Frieren - 15 (1080p).mkv"),
        )
        assertEquals("1080p", UiFormat.episodeSubtitle(null, "1080p", null))
        assertEquals("", UiFormat.episodeSubtitle(null, null, null))
    }

    @Test
    fun F8_parseLineShowsNonDefaultSeason() {
        assertEquals(
            "parsed: title \"Vinland Saga\" · S2 · ep 1 · 1080p · 91% confident",
            UiFormat.parseLine(item(title = "Vinland Saga", episode = 1, confidencePercent = 91).copy(season = 2)),
        )
    }

    @Test
    fun F9_durationFormatsWatchedTime() {
        assertEquals("0m", UiFormat.duration(0))
        assertEquals("12m", UiFormat.duration(12 * 60_000L))
        assertEquals("1h 2m", UiFormat.duration(62 * 60_000L))
        assertEquals("3h 42m", UiFormat.duration((3 * 60 + 42) * 60_000L))
    }

    @Test
    fun F7_pluralKeepsSingularNouns() {
        assertEquals("show", plural(1, "show"))
        assertEquals("shows", plural(2, "show"))
        assertEquals("files", plural(0, "file"))
    }

    @Test
    fun F6_clockAndContinueProgress() {
        assertEquals("0m 00s", UiFormat.clock(0))
        assertEquals("7m 12s", UiFormat.clock(432_000))
        assertEquals("24m 00s", UiFormat.clock(1_440_000))
        assertEquals("1h 02m", UiFormat.clock(3_720_000))
        assertEquals("0m 00s", UiFormat.clock(-5))
        val item = ContinueItem(1, "Frieren", 15, 432_000, 1_440_000)
        assertEquals("30% · 7m 12s / 24m 00s", UiFormat.continueProgress(item))
        assertEquals("0% · 0m 00s / 0m 00s", UiFormat.continueProgress(item.copy(positionMs = 0, durationMs = 0)))
    }
}
