package dev.katsumi.data.library

import dev.katsumi.data.anilist.AniListCover
import dev.katsumi.data.anilist.AniListMedia
import dev.katsumi.data.anilist.AniListTitle
import dev.katsumi.data.anilist.AniListTracker
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.db.ContinueRow
import dev.katsumi.data.db.EpisodeEntity
import dev.katsumi.data.db.FileMappingEntity
import dev.katsumi.data.db.LibraryDao
import dev.katsumi.data.db.MatchOverrideEntity
import dev.katsumi.data.db.ProgressEntity
import dev.katsumi.data.db.ShowCardRow
import dev.katsumi.data.db.ShowEntity
import dev.katsumi.data.db.StatsRow
import dev.katsumi.data.match.MatchOutcome
import dev.katsumi.data.match.MatchResolver
import dev.katsumi.data.match.Matcher
import dev.katsumi.data.match.OverrideStore
import dev.katsumi.data.match.ScanImporter
import dev.katsumi.parser.JsScript
import dev.katsumi.parser.Parsium
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.graalvm.polyglot.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 2 integration row (abdul's Wave 1 note): a real Parsium.parsePath on a
 * real filename flows straight into ScanImporter and lands in the mapping /
 * review state. Pure JVM: GraalJS evaluates parsium.js (QuickJS is the device
 * engine), the DAO is an in-memory fake, the tracker returns canned candidates.
 */
class ParseToImportIntegrationTest {

    private class FakeTracker(
        private val result: ApiResult<List<AniListMedia>>,
    ) : AniListTracker {
        var calls = 0
            private set
        val queries = mutableListOf<String>()
        override suspend fun search(query: String, perPage: Int): ApiResult<List<AniListMedia>> {
            calls++
            queries += query
            return result
        }
    }

    /** Minimal in-memory LibraryDao: only what ScanImporter + OverrideStore touch. */
    private class FakeLibraryDao : LibraryDao {
        val shows = linkedMapOf<Long, ShowEntity>()
        val episodeRows = linkedMapOf<Pair<Long, Int>, EpisodeEntity>()
        val mappings = linkedMapOf<String, FileMappingEntity>()
        val overrideRows = linkedMapOf<String, MatchOverrideEntity>()
        private var nextMappingId = 1L

        override suspend fun upsertShow(show: ShowEntity) {
            shows[show.mediaId] = show
        }

        override suspend fun getShow(mediaId: Long): ShowEntity? = shows[mediaId]

        override suspend fun upsertEpisodes(episodes: List<EpisodeEntity>) {
            episodes.forEach { episodeRows[it.mediaId to it.number] = it }
        }

        override suspend fun upsertMapping(mapping: FileMappingEntity): Long {
            val id = if (mapping.id != 0L) mapping.id else (mappings[mapping.fileUri]?.id ?: nextMappingId++)
            mappings[mapping.fileUri] = mapping.copy(id = id)
            return id
        }

        override suspend fun mappingForUri(fileUri: String): FileMappingEntity? = mappings[fileUri]

        override suspend fun insertOverride(override: MatchOverrideEntity) {
            overrideRows[override.pattern] = override
        }

        override suspend fun overrideFor(pattern: String): MatchOverrideEntity? = overrideRows[pattern]

        override suspend fun rematch(fileUri: String, mediaId: Long, viaOverride: Boolean, updatedAt: Long): Int = TODO()
        override suspend fun resolvePending(fileUri: String, mediaId: Long, viaOverride: Boolean, episode: Int, confidence: Double, updatedAt: Long): Int = TODO()
        override suspend fun clearMappings() = TODO()
        override fun observeShow(mediaId: Long): Flow<ShowEntity?> = TODO()
        override fun observeShows(): Flow<List<ShowEntity>> = TODO()
        override suspend fun showCount(): Int = TODO()
        override suspend fun deleteShow(mediaId: Long): Int = TODO()
        override fun observeShowCards(): Flow<List<ShowCardRow>> = TODO()
        override suspend fun episodesFor(mediaId: Long): List<EpisodeEntity> =
            episodeRows.values.filter { it.mediaId == mediaId }.sortedBy { it.number }
        override suspend fun episodeCount(mediaId: Long): Int = TODO()
        override fun observeEpisodes(mediaId: Long): Flow<List<EpisodeEntity>> = TODO()
        override fun observeMappings(): Flow<List<FileMappingEntity>> = TODO()
        override fun observeReviewMappings(): Flow<List<FileMappingEntity>> = TODO()
        override fun observeMatchedMappings(): Flow<List<FileMappingEntity>> = TODO()
        override fun observeMappingsForShow(mediaId: Long): Flow<List<FileMappingEntity>> = TODO()
        override suspend fun allOverrides(): List<MatchOverrideEntity> = TODO()
        override suspend fun deleteOverride(pattern: String) = TODO()
        override suspend fun upsertProgress(progress: ProgressEntity) = TODO()
        override suspend fun progressFor(mediaId: Long, episode: Int): ProgressEntity? = TODO()
        override suspend fun progressForMedia(mediaId: Long): List<ProgressEntity> = TODO()
        override fun observeProgressForMedia(mediaId: Long): Flow<List<ProgressEntity>> = TODO()
        override fun observeContinueRow(): Flow<ContinueRow?> = TODO()
        override fun observeStats(): Flow<StatsRow> = TODO()
    }

    private fun <T> withParser(block: (Parsium) -> T): T {
        Context.newBuilder("js").allowAllAccess(false).build().use { ctx ->
            val js = JsScript { script ->
                val value = ctx.eval("js", script)
                if (value != null && value.isString) value.asString() else null
            }
            return block(Parsium(js))
        }
    }

    @Test
    fun W2P1_parsedFileReachesScanImporterAndLandsInReviewWithCandidates() = runBlocking {
        val parsed = withParser { parser ->
            parser.parsePath("Anime/Frieren/[SubPlease] Frieren - 15 (1080p).mkv")
        }
        assertEquals("Frieren", parsed.title)
        assertEquals(1, parsed.season)
        assertEquals(15, parsed.episode)
        assertEquals("1080p", parsed.resolution)
        assertEquals("SubPlease", parsed.group)

        val tracker = FakeTracker(
            ApiResult.Success(
                listOf(
                    AniListMedia(
                        id = 154587,
                        title = AniListTitle(romaji = "Frieren"),
                        format = "TV",
                        episodes = 28,
                        coverImage = AniListCover(large = "https://img/f.jpg", color = "#42275b"),
                        seasonYear = 2023,
                    ),
                    AniListMedia(
                        id = 900,
                        title = AniListTitle(romaji = "Frieren"),
                        format = "TV",
                        episodes = 12,
                        seasonYear = 2024,
                    ),
                ),
            ),
        )
        val dao = FakeLibraryDao()
        val overrides = OverrideStore(dao, clock = { 1_000L })
        val importer = ScanImporter(dao, MatchResolver(overrides, tracker, Matcher()), clock = { 2_000L })
        val fileName = "[SubPlease] Frieren - 15 (1080p).mkv"
        val uri = "content://tree/Anime/Frieren/$fileName"

        val outcome = importer.import(uri, fileName, parsed)

        assertTrue(outcome is MatchOutcome.Review)
        outcome as MatchOutcome.Review
        assertEquals(MatchOutcome.Review.Reason.AMBIGUOUS, outcome.reason)
        assertEquals(listOf(parsed.title), tracker.queries)

        val mapping = dao.mappingForUri(uri)
        assertNotNull("file must never be dropped", mapping)
        mapping!!
        assertNull(mapping.mediaId)
        assertEquals("Frieren", mapping.parsedTitle)
        assertEquals(1, mapping.season)
        assertEquals(15, mapping.episode)
        assertEquals("1080p", mapping.resolution)
        assertEquals("SubPlease", mapping.groupName)
        assertEquals(100, (mapping.confidence!! * 100).toInt())
        assertEquals("AMBIGUOUS", mapping.reviewReason)
        assertEquals(2_000L, mapping.updatedAt)

        val candidates = ReviewCandidateCodec.decode(mapping.candidatesJson)
        assertEquals(2, candidates.size)
        assertEquals(setOf(154587L, 900L), candidates.map { it.mediaId }.toSet())
        assertEquals(setOf(2023, 2024), candidates.map { it.year }.toSet())
        assertEquals(listOf(100, 100), candidates.map { it.matchPercent })
        assertEquals("https://img/f.jpg", candidates.first { it.mediaId == 154587L }.coverUrl)

        assertTrue(dao.shows.isEmpty())
        assertTrue(dao.episodeRows.isEmpty())
        assertTrue(dao.overrideRows.isEmpty())
    }

    @Test
    fun W2P2_overrideSavedForInstanceReimportAppliesBeforeAniList() = runBlocking {
        val parsed = withParser { parser ->
            parser.parsePath("Anime/Frieren/[SubPlease] Frieren - 15 (1080p).mkv")
        }
        val tracker = FakeTracker(
            ApiResult.Success(listOf(AniListMedia(154587, AniListTitle(romaji = "Frieren"), format = "TV", episodes = 28))),
        )
        val dao = FakeLibraryDao()
        val overrides = OverrideStore(dao, clock = { 1_000L })
        val importer = ScanImporter(dao, MatchResolver(overrides, tracker, Matcher()), clock = { 2_000L })
        val fileName = "[SubPlease] Frieren - 15 (1080p).mkv"
        val uri = "content://tree/Anime/Frieren/$fileName"

        val first = importer.import(uri, fileName, parsed)
        assertTrue(first is MatchOutcome.AutoMatched)
        assertEquals(1, tracker.calls)
        assertEquals(154587L, dao.mappingForUri(uri)!!.mediaId)
        assertNull(dao.mappingForUri(uri)!!.reviewReason)

        // The user picked a show in the review queue: override stored -> rescan
        // applies it before AniList and creates no duplicate rows.
        overrides.save(fileName, 555L)
        val second = importer.import(uri, fileName, parsed)
        assertTrue(second is MatchOutcome.AutoMatched)
        second as MatchOutcome.AutoMatched
        assertEquals(555L, second.mediaId)
        assertTrue(second.viaOverride)
        assertEquals(1, tracker.calls)
        assertEquals(1, dao.mappings.size)
        assertEquals(555L, dao.mappingForUri(uri)!!.mediaId)
        assertEquals(listOf(15), dao.episodeRows.keys.filter { it.first == 555L }.map { it.second })
    }
}
