package dev.katsumi.data.match

import dev.katsumi.data.anilist.AniListMedia
import dev.katsumi.data.anilist.AniListTitle
import dev.katsumi.parser.ParsedMedia
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
    fun unambiguousSingleHitAutoMatches() {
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
    fun exactTitleMatchScoresOne() {
        val m = media(1, "Frieren")
        assertEquals(1.0, matcher.score("Frieren", m), 0.0001)
        assertEquals(1.0, matcher.score("frieren", m), 0.0001)
        assertEquals(1.0, matcher.score("FRIEREN!", m), 0.0001)
    }

    @Test
    fun ambiguousTwoCloseHitsGoesToReview() {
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
    fun identicalTiedHitsAreAmbiguous() {
        val out = matcher.match(
            parsed("Frieren"),
            listOf(media(1, "Frieren"), media(2, "Frieren")),
        )
        assertTrue(out is MatchOutcome.Review)
        assertEquals(MatchOutcome.Review.Reason.AMBIGUOUS, (out as MatchOutcome.Review).reason)
    }

    @Test
    fun belowThresholdGoesToReview() {
        val out = matcher.match(
            parsed("Frieren"),
            listOf(media(7, "Frieren's Journey to the Far North")),
        )
        assertTrue(out is MatchOutcome.Review)
        assertEquals(MatchOutcome.Review.Reason.AMBIGUOUS, (out as MatchOutcome.Review).reason)
    }

    @Test
    fun noResultsGoesToReview() {
        val out = matcher.match(parsed("Frieren"), emptyList())
        assertTrue(out is MatchOutcome.Review)
        out as MatchOutcome.Review
        assertEquals(MatchOutcome.Review.Reason.NO_RESULTS, out.reason)
        assertTrue(out.candidates.isEmpty())
    }

    @Test
    fun moviePinsEpisodeOne() {
        val movie = media(21519, "Kimi no Na wa.", english = "Your Name.", format = "MOVIE")
        val out = matcher.match(parsed("Your Name", season = 2, episode = 3), listOf(movie))
        assertTrue(out is MatchOutcome.AutoMatched)
        out as MatchOutcome.AutoMatched
        assertEquals(21519L, out.mediaId)
        assertEquals(1, out.episode)
    }

    @Test
    fun tvKeepsParsedEpisode() {
        val out = matcher.match(
            parsed("Frieren", season = 2, episode = 12),
            listOf(media(154587, "Sousou no Frieren", format = "TV")),
        )
        assertTrue(out is MatchOutcome.AutoMatched)
        assertEquals(12, (out as MatchOutcome.AutoMatched).episode)
    }

    @Test
    fun overridePatternNormalisesCasePunctuationAndExtension() {
        assertEquals("show 01", OverridePatterns.fromFileName("Show - 01.mkv"))
        assertEquals("show 01", OverridePatterns.fromFileName("SHOW_01.mp4"))
        assertEquals("frieren", OverridePatterns.fromFileName("Frieren.mkv"))
    }
}
