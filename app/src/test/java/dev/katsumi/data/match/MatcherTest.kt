package dev.katsumi.data.match

import dev.katsumi.data.anilist.AniListMedia
import dev.katsumi.data.anilist.AniListTitle
import dev.katsumi.parser.ParsedMedia
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rows A1-A7 of shared/katsumi-m3-qa/wave-gates.md (Wave 1 test list). */
class MatcherTest {
    private val matcher = Matcher()

    private fun parsed(title: String, season: Int = 1, episode: Int = 5): ParsedMedia =
        ParsedMedia(title = title, season = season, episode = episode, resolution = null, group = null)

    private fun media(
        id: Long,
        romaji: String,
        english: String? = null,
        format: String = "TV",
    ): AniListMedia = AniListMedia(
        id = id,
        title = AniListTitle(romaji = romaji, english = english),
        format = format,
    )

    @Test
    fun A1_unambiguousSingleHitAutoMatches() {
        val out = matcher.match(
            parsed("Frieren"),
            listOf(media(154587, "Sousou no Frieren", english = "Frieren: Beyond Journey's End")),
        )
        assertTrue(out is MatchOutcome.AutoMatched)
        out as MatchOutcome.AutoMatched
        assertEquals(154587L, out.mediaId)
        assertEquals(5, out.episode)
        assertFalse(out.viaOverride)
        assertTrue(out.confidence >= Matcher.DEFAULT_THRESHOLD)
    }

    @Test
    fun A1_exactTitleMatchScoresOne() {
        val m = media(1, "Frieren")
        assertEquals(1.0, matcher.score("Frieren", m), 0.0001)
        assertEquals(1.0, matcher.score("frieren", m), 0.0001)
        assertEquals(1.0, matcher.score("FRIEREN!", m), 0.0001)
    }

    @Test
    fun A2_tieGoesToReviewWithBothCandidatesAndPercent() {
        val out = matcher.match(
            parsed("Frieren"),
            listOf(media(1, "Frieren"), media(2, "Frieren")),
        )
        assertTrue(out is MatchOutcome.Review)
        out as MatchOutcome.Review
        assertEquals(MatchOutcome.Review.Reason.AMBIGUOUS, out.reason)
        assertEquals(listOf(1L, 2L), out.candidates.map { it.media.id })
        assertEquals(listOf(100, 100), out.candidates.map { it.matchPercent })
        assertEquals(100, out.candidates.first().matchPercent)
    }

    @Test
    fun A3_closeRunnerUpInsideMarginGoesToReview() {
        // Top scores ~0.882 (>= 0.85); runner-up ~0.841 (below threshold) but
        // within the 0.05 margin -> review, not auto.
        val out = matcher.match(
            parsed("Frieren"),
            listOf(
                media(154587, "Sousou no Frieren"),
                media(999, "Sousou no Frieren Special Edition"),
            ),
        )
        assertTrue(out is MatchOutcome.Review)
        out as MatchOutcome.Review
        assertEquals(MatchOutcome.Review.Reason.AMBIGUOUS, out.reason)
        assertEquals(2, out.candidates.size)
        val top = out.candidates[0]
        val runnerUp = out.candidates[1]
        assertTrue("top=${top.score}", top.score >= Matcher.DEFAULT_THRESHOLD)
        assertTrue("runnerUp=${runnerUp.score}", runnerUp.score < Matcher.DEFAULT_THRESHOLD)
        assertTrue("gap=${top.score - runnerUp.score}", top.score - runnerUp.score < Matcher.DEFAULT_MARGIN)
        assertTrue(top.matchPercent > runnerUp.matchPercent)
    }

    @Test
    fun A3_runnerUpAboveThresholdIsAmbiguousEvenWithWideGap() {
        val out = matcher.match(
            parsed("Frieren"),
            listOf(
                media(154587, "Sousou no Frieren"),
                media(999, "Frieren: The Movie", format = "MOVIE"),
            ),
        )
        assertTrue(out is MatchOutcome.Review)
        out as MatchOutcome.Review
        assertEquals(MatchOutcome.Review.Reason.AMBIGUOUS, out.reason)
        assertEquals(2, out.candidates.size)
    }

    @Test
    fun A4_zeroResultsGoesToReviewNoResults() {
        val out = matcher.match(parsed("Frieren"), emptyList())
        assertTrue(out is MatchOutcome.Review)
        out as MatchOutcome.Review
        assertEquals(MatchOutcome.Review.Reason.NO_RESULTS, out.reason)
        assertTrue(out.candidates.isEmpty())
    }

    @Test
    fun A4_belowThresholdGoesToReview() {
        val out = matcher.match(
            parsed("Frieren"),
            listOf(media(7, "Frieren's Journey to the Far North")),
        )
        assertTrue(out is MatchOutcome.Review)
        out as MatchOutcome.Review
        assertEquals(MatchOutcome.Review.Reason.AMBIGUOUS, out.reason)
        assertEquals(1, out.candidates.size)
        assertTrue(out.candidates.single().score < Matcher.DEFAULT_THRESHOLD)
    }

    @Test
    fun A6_overridePatternNormalisesCaseSeparatorsGroupAndResolution() {
        val variants = listOf(
            "[G] Show - 01 [1080p].mkv",
            "Show - 01.mkv",
            "SHOW_01.mp4",
            "[Group] Show 01 (720p x264).mkv",
        )
        variants.forEach { name ->
            assertEquals(name, "show 01", OverridePatterns.fromFileName(name))
        }
        assertEquals("frieren", OverridePatterns.fromFileName("Frieren.mkv"))
        // Tags that are part of the title are not stripped (only known release tags).
        assertEquals("show 01 special", OverridePatterns.fromFileName("Show - 01 Special.mkv"))
    }

    @Test
    fun A7_moviePinsEpisodeOne() {
        val movie = media(21519, "Kimi no Na wa.", english = "Your Name.", format = "MOVIE")
        val out = matcher.match(parsed("Your Name", season = 2, episode = 3), listOf(movie))
        assertTrue(out is MatchOutcome.AutoMatched)
        out as MatchOutcome.AutoMatched
        assertEquals(21519L, out.mediaId)
        assertEquals(1, out.episode)
    }

    @Test
    fun A7_tvKeepsParsedEpisode() {
        val out = matcher.match(
            parsed("Frieren", season = 2, episode = 12),
            listOf(media(154587, "Sousou no Frieren", format = "TV")),
        )
        assertTrue(out is MatchOutcome.AutoMatched)
        assertEquals(12, (out as MatchOutcome.AutoMatched).episode)
    }
}
