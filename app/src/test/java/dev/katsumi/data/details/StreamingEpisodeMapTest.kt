package dev.katsumi.data.details

import dev.katsumi.data.anilist.AniListStreamingEpisode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AniList per-episode metadata mapping: numbers come from the streaming title
 * when present, otherwise the list is positional only when it covers the whole
 * show. Pure JVM.
 */
class StreamingEpisodeMapTest {

    private fun ep(title: String?, thumb: String? = null) =
        AniListStreamingEpisode(title = title, thumbnail = thumb)

    @Test
    fun numbersAreReadFromTheStreamingTitles() {
        val out = StreamingEpisodeMap.map(
            listOf(ep("Episode 12 - The Exam", "a"), ep("Ep. 3 - Village", "b")),
            totalEpisodes = 28,
        )
        assertEquals(EpisodeMeta("Episode 12 - The Exam", "a"), out[12])
        assertEquals(EpisodeMeta("Ep. 3 - Village", "b"), out[3])
    }

    @Test
    fun positionalFallbackOnlyWhenTheListCoversTheWholeShow() {
        val two = listOf(ep("Pilot", "a"), ep("Second", "b"))
        assertEquals(setOf(1, 2), StreamingEpisodeMap.map(two, totalEpisodes = 2).keys)
        assertTrue(StreamingEpisodeMap.map(two, totalEpisodes = 12).isEmpty())
        assertTrue(StreamingEpisodeMap.map(two, totalEpisodes = null).isEmpty())
    }

    @Test
    fun entriesWithNeitherTitleNorBannerAreSkipped() {
        assertTrue(StreamingEpisodeMap.map(listOf(ep(null), ep("  ")), totalEpisodes = 2).isEmpty())
    }

    @Test
    fun emptyInputIsEmpty() {
        assertTrue(StreamingEpisodeMap.map(emptyList(), totalEpisodes = 12).isEmpty())
    }
}
