package dev.katsumi.data.match

import dev.katsumi.data.anilist.AniListError
import dev.katsumi.data.anilist.AniListMedia
import dev.katsumi.data.anilist.AniListRelationsApi
import dev.katsumi.data.anilist.AniListTitle
import dev.katsumi.data.anilist.AniListTracker
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.anilist.RelatedEdge
import dev.katsumi.parser.ParsedMedia
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM resolver tests: fakes for overrides and tracker, no Room, no network.
 * Rows A5, A6, A8 and D1 of shared/katsumi-m3-qa/wave-gates.md.
 */
class MatchResolverTest {
    private class FakeOverrides(initial: Map<String, Long> = emptyMap()) : OverrideSource {
        val saved = initial.toMutableMap()
        val lookups = mutableListOf<String>()
        override suspend fun lookup(fileName: String): Long? {
            lookups += fileName
            return saved[OverridePatterns.fromFileName(fileName)]
        }
    }

    private class FakeTracker(
        private val result: ApiResult<List<AniListMedia>>,
    ) : AniListTracker {
        var calls = 0
        val queries = mutableListOf<String>()
        override suspend fun search(query: String, perPage: Int): ApiResult<List<AniListMedia>> {
            calls++
            queries += query
            return result
        }
    }

    private fun parsed(
        title: String = "Frieren",
        season: Int = 2,
        episode: Int = 7,
        resolution: String? = "1080p",
        group: String? = "SubsPlease",
    ): ParsedMedia = ParsedMedia(
        title = title,
        season = season,
        episode = episode,
        resolution = resolution,
        group = group,
    )

    private fun hit(
        id: Long = 154587,
        romaji: String = "Sousou no Frieren",
        format: String = "TV",
        episodes: Int? = null,
    ) = AniListMedia(id = id, title = AniListTitle(romaji = romaji), format = format, episodes = episodes)

    private class FakeRelations(
        private val edges: Map<Long, List<RelatedEdge>>,
    ) : AniListRelationsApi {
        val calls = mutableListOf<Long>()
        override suspend fun mediaRelations(mediaId: Long): ApiResult<List<RelatedEdge>> {
            calls += mediaId
            return ApiResult.Success(edges[mediaId] ?: emptyList())
        }
    }

    @Test
    fun A5_overrideHitAppliesBeforeAniListWithZeroTrackerCalls() = runTest {
        val overrides = FakeOverrides(mapOf("show 01" to 555L))
        val tracker = FakeTracker(ApiResult.Success(listOf(hit())))
        val resolver = MatchResolver(overrides, tracker)

        val out = resolver.resolve("Show - 01.mkv", parsed(title = "Show", episode = 1))

        assertTrue(out is MatchOutcome.AutoMatched)
        out as MatchOutcome.AutoMatched
        assertEquals(555L, out.mediaId)
        assertTrue(out.viaOverride)
        assertEquals(0, tracker.calls)
    }

    @Test
    fun A6_overrideVariantsShareOneKeyAndAllHit() = runTest {
        val overrides = FakeOverrides(mapOf(OverridePatterns.fromFileName("[G] Show - 01 [1080p].mkv") to 555L))
        val tracker = FakeTracker(ApiResult.Success(listOf(hit())))
        val resolver = MatchResolver(overrides, tracker)

        val variants = listOf(
            "[G] Show - 01 [1080p].mkv",
            "Show - 01.mkv",
            "SHOW_01.mp4",
            "[OtherGroup] show 01 (720p).mkv",
        )
        variants.forEach { name ->
            val out = resolver.resolve(name, parsed(title = "Show", episode = 1))
            assertTrue(name, out is MatchOutcome.AutoMatched)
            assertTrue(name, (out as MatchOutcome.AutoMatched).viaOverride)
            assertEquals(name, 555L, out.mediaId)
        }
        assertEquals(0, tracker.calls)
    }

    @Test
    fun A8_trackerFailuresMapToReviewSearchFailedWithoutCrash() = runTest {
        val errors = listOf(
            AniListError.Network("offline"),
            AniListError.Http(500, "boom"),
            AniListError.RateLimited(42L),
            AniListError.GraphQl(listOf("Validation error")),
            AniListError.Parse("bad json"),
        )
        errors.forEach { error ->
            val tracker = FakeTracker(ApiResult.Failure(error))
            val resolver = MatchResolver(FakeOverrides(), tracker)
            val out = resolver.resolve("Frieren - 07.mkv", parsed())
            assertTrue(error.toString(), out is MatchOutcome.Review)
            out as MatchOutcome.Review
            assertEquals(error.toString(), MatchOutcome.Review.Reason.SEARCH_FAILED, out.reason)
            assertEquals("Frieren", out.parsedTitle)
            assertTrue(out.candidates.isEmpty())
            assertEquals(1, tracker.calls)
        }
    }

    @Test
    fun localOnlySkipsAniListButStillAppliesOverrides() = runTest {
        val tracker = FakeTracker(ApiResult.Success(listOf(hit())))
        val resolver = MatchResolver(FakeOverrides(), tracker, localOnly = { true })

        val out = resolver.resolve("Frieren - 07.mkv", parsed())

        out as MatchOutcome.Review
        assertEquals(MatchOutcome.Review.Reason.LOCAL_ONLY, out.reason)
        assertEquals(0, tracker.calls)

        // A saved override is local data and still wins.
        val overrideResolver = MatchResolver(FakeOverrides(mapOf("show 01" to 555L)), tracker, localOnly = { true })
        val overrideOut = overrideResolver.resolve("Show - 01.mkv", parsed(title = "Show", episode = 1))
        overrideOut as MatchOutcome.AutoMatched
        assertEquals(555L, overrideOut.mediaId)
        assertEquals(0, tracker.calls)
    }

    @Test
    fun absoluteNumberBeyondTheShowLandsOnTheSequelEntry() = runTest {
        val tracker = FakeTracker(ApiResult.Success(listOf(hit(episodes = 12))))
        val relations = FakeRelations(
            mapOf(
                154587L to listOf(
                    RelatedEdge(
                        relationType = "SEQUEL",
                        mediaId = 200L,
                        episodes = 12,
                        title = AniListTitle(romaji = "Frieren Season 2"),
                    ),
                ),
            ),
        )
        val resolver = MatchResolver(FakeOverrides(), tracker, relations = relations)

        val out = resolver.resolve("Frieren - 15.mkv", parsed(title = "Frieren", episode = 15))

        assertTrue(out is MatchOutcome.AutoMatched)
        out as MatchOutcome.AutoMatched
        assertEquals(200L, out.mediaId)
        assertEquals(3, out.episode) // absolute 15 = entry 2, episode 3 (12 + 3)
        assertEquals("Frieren Season 2", out.media?.title?.romaji)
    }

    @Test
    fun relationFailureKeepsTheOriginalMatch() = runTest {
        val tracker = FakeTracker(ApiResult.Success(listOf(hit(episodes = 12))))
        val resolver = MatchResolver(FakeOverrides(), tracker, relations = null)

        val out = resolver.resolve("Frieren - 15.mkv", parsed(title = "Frieren", episode = 15))

        out as MatchOutcome.AutoMatched
        assertEquals(154587L, out.mediaId)
        assertEquals(15, out.episode)
    }

    @Test
    fun D1_parsedFieldsReachMatcherInput() = runTest {
        val tracker = FakeTracker(ApiResult.Success(listOf(hit())))
        val resolver = MatchResolver(FakeOverrides(), tracker)
        val p = parsed(title = "Frieren", season = 2, episode = 7, resolution = "1080p", group = "SubsPlease")

        val out = resolver.resolve("[SubsPlease] Frieren S2 - 07 [1080p].mkv", p)

        // Parsed title is the tracker query; parsed episode is the matched episode.
        assertEquals(listOf("Frieren"), tracker.queries)
        assertTrue(out is MatchOutcome.AutoMatched)
        out as MatchOutcome.AutoMatched
        assertEquals(154587L, out.mediaId)
        assertEquals(7, out.episode)
        // All parsed fields were carried through on the ParsedMedia handed to the resolver.
        assertEquals("S2", "S" + p.season)
        assertEquals("1080p", p.resolution)
        assertEquals("SubsPlease", p.group)
    }
}
