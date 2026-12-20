package dev.katsumi.data.match

import dev.katsumi.data.anilist.RelatedEdge
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * docs/spec.md Scanner point 5: absolute numbering normalised against
 * sequel/prequel relations where detectable. Pure JVM, no network.
 */
class AbsoluteNumberingTest {

    private fun edge(type: String, id: Long, episodes: Int?) =
        RelatedEdge(relationType = type, mediaId = id, episodes = episodes)

    /** Relations graph: media id -> edges. */
    private fun graph(vararg entries: Pair<Long, List<RelatedEdge>>): suspend (Long) -> List<RelatedEdge>? {
        val map = entries.toMap()
        return { id -> map[id] ?: emptyList() }
    }

    @Test
    fun absoluteEpisodeBeyondTheMatchedShowLandsOnItsSequel() = runTest {
        val edges = graph(100L to listOf(edge("SEQUEL", 200L, 12)))
        val out = AbsoluteNumbering.resolve(NumberedEntry(100L, 12), 15, edges)
        assertEquals(RemappedEpisode(200L, 3, edge("SEQUEL", 200L, 12)), out)
    }

    @Test
    fun walksAThreeEntryChain() = runTest {
        val edges = graph(
            100L to listOf(edge("SEQUEL", 200L, 12)),
            200L to listOf(edge("PREQUEL", 100L, 12), edge("SEQUEL", 300L, 24)),
            300L to listOf(edge("PREQUEL", 200L, 12)),
        )
        // 12 + 12 = 24, so absolute 30 is episode 6 of the third entry.
        assertEquals(300L, AbsoluteNumbering.resolve(NumberedEntry(100L, 12), 30, edges)?.mediaId)
        assertEquals(6, AbsoluteNumbering.resolve(NumberedEntry(100L, 12), 30, edges)?.episode)
    }

    @Test
    fun mapsBackwardWhenTheMatchedEntryHasAPrequel() = runTest {
        val edges = graph(
            200L to listOf(edge("PREQUEL", 100L, 12)),
            100L to listOf(edge("SEQUEL", 200L, 12)),
        )
        val out = AbsoluteNumbering.resolve(NumberedEntry(200L, 12), 5, edges)
        assertEquals(100L, out?.mediaId)
        assertEquals(5, out?.episode)
    }

    @Test
    fun numberInsideTheMatchedShowStaysUnchanged() = runTest {
        val edges = graph(100L to listOf(edge("SEQUEL", 200L, 12)))
        assertNull(AbsoluteNumbering.resolve(NumberedEntry(100L, 12), 12, edges))
    }

    @Test
    fun numberBeyondTheWholeChainIsUnchanged() = runTest {
        val edges = graph(
            100L to listOf(edge("SEQUEL", 200L, 12)),
            200L to listOf(edge("PREQUEL", 100L, 12)),
        )
        assertNull(AbsoluteNumbering.resolve(NumberedEntry(100L, 12), 25, edges))
    }

    @Test
    fun missingEpisodeCountMakesTheChainUndetectable() = runTest {
        val edges = graph(
            100L to listOf(edge("SEQUEL", 200L, null)),
            200L to listOf(edge("PREQUEL", 100L, 12)),
        )
        assertNull(AbsoluteNumbering.resolve(NumberedEntry(100L, 12), 15, edges))
    }

    @Test
    fun branchingChainIsUndetectable() = runTest {
        val edges = graph(
            100L to listOf(edge("SEQUEL", 200L, 12), edge("SEQUEL", 201L, 12)),
        )
        assertNull(AbsoluteNumbering.resolve(NumberedEntry(100L, 12), 15, edges))
    }

    @Test
    fun relationFetchFailureKeepsTheMatch() = runTest {
        val edges: suspend (Long) -> List<RelatedEdge>? = { null }
        assertNull(AbsoluteNumbering.resolve(NumberedEntry(100L, 12), 15, edges))
    }

    @Test
    fun cycleDoesNotLoop() = runTest {
        val edges = graph(
            100L to listOf(edge("SEQUEL", 200L, 12)),
            200L to listOf(edge("SEQUEL", 100L, 12)),
        )
        // 100 -> 200 is walked once; the edge back to 100 is a cycle and stops the walk.
        assertEquals(200L, AbsoluteNumbering.resolve(NumberedEntry(100L, 12), 15, edges)?.mediaId)
    }
}
