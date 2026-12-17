package dev.katsumi.data.match

import dev.katsumi.data.anilist.AniListTracker
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.db.EpisodeEntity
import dev.katsumi.data.db.FileMappingEntity
import dev.katsumi.data.db.LibraryDao
import dev.katsumi.data.db.MatchOverrideEntity
import dev.katsumi.data.db.ShowEntity
import dev.katsumi.data.db.upsertShowPreservingDetails
import dev.katsumi.data.library.ReviewCandidateCodec
import dev.katsumi.data.library.toMatchCandidate
import dev.katsumi.parser.ParsedMedia

/** Lookup seam so the match pipeline can be tested without Room. */
interface OverrideSource {
    suspend fun lookup(fileName: String): Long?
}

/**
 * Persistent filename-pattern -> mediaId overrides in Room.
 * A pattern is derived from the file name, so the same kind of file
 * auto-matches on every future rescan.
 */
class OverrideStore(
    private val dao: LibraryDao,
    private val clock: () -> Long = System::currentTimeMillis,
) : OverrideSource {
    suspend fun save(fileName: String, mediaId: Long) {
        dao.insertOverride(
            MatchOverrideEntity(
                pattern = OverridePatterns.fromFileName(fileName),
                mediaId = mediaId,
                createdAt = clock(),
            ),
        )
    }

    override suspend fun lookup(fileName: String): Long? =
        dao.overrideFor(OverridePatterns.fromFileName(fileName))?.mediaId

    suspend fun remove(fileName: String) {
        dao.deleteOverride(OverridePatterns.fromFileName(fileName))
    }
}

/**
 * Resolves one parsed file to a match: a saved override always wins and is
 * checked before any AniList request; otherwise the parsed title is searched
 * on AniList and passed to [Matcher].
 */
class MatchResolver(
    private val overrides: OverrideSource,
    private val tracker: AniListTracker,
    private val matcher: Matcher = Matcher(),
) {
    suspend fun resolve(fileName: String, parsed: ParsedMedia): MatchOutcome {
        overrides.lookup(fileName)?.let { mediaId ->
            return MatchOutcome.AutoMatched(
                mediaId = mediaId,
                episode = parsed.episode,
                confidence = 1.0,
                viaOverride = true,
            )
        }
        return when (val result = tracker.search(parsed.title)) {
            is ApiResult.Success -> matcher.match(parsed, result.value)
            is ApiResult.Failure ->
                MatchOutcome.Review(parsed.title, emptyList(), MatchOutcome.Review.Reason.SEARCH_FAILED)
        }
    }
}

/**
 * Persists the result of scanning one file: always the FileMapping (pending
 * when unmatched, so the file is never dropped from the library), plus the Show
 * and Episode rows when the match carried AniList metadata. Re-importing the
 * same URI replaces its mapping instead of duplicating it.
 */
class ScanImporter(
    private val dao: LibraryDao,
    private val resolver: MatchResolver,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun import(uri: String, fileName: String, parsed: ParsedMedia): MatchOutcome {
        val outcome = resolver.resolve(fileName, parsed)
        val now = clock()
        val mediaId: Long?
        val viaOverride: Boolean
        var confidence: Double? = null
        var reviewReason: String? = null
        var candidatesJson: String? = null
        when (outcome) {
            is MatchOutcome.AutoMatched -> {
                mediaId = outcome.mediaId
                viaOverride = outcome.viaOverride
                confidence = outcome.confidence
                val media = outcome.media
                if (media != null) {
                    dao.upsertShowPreservingDetails(
                        ShowEntity(
                            mediaId = outcome.mediaId,
                            title = media.title.preferred() ?: parsed.title,
                            coverUrl = media.coverImage?.large,
                            coverColor = media.coverImage?.colorLong(),
                            format = media.format,
                            episodes = media.episodes,
                            updatedAt = now,
                            seasonYear = media.seasonYear,
                        ),
                    )
                } else if (dao.getShow(outcome.mediaId) == null) {
                    // Override hit without AniList metadata: keep any show row that
                    // already exists (it may carry cover/episode data), else stub one.
                    dao.upsertShowPreservingDetails(ShowEntity(mediaId = outcome.mediaId, title = parsed.title, updatedAt = now))
                }
                dao.upsertEpisodes(listOf(EpisodeEntity(mediaId = outcome.mediaId, number = outcome.episode)))
            }
            is MatchOutcome.Review -> {
                mediaId = null
                viaOverride = false
                confidence = outcome.candidates.firstOrNull()?.score
                reviewReason = outcome.reason.name
                candidatesJson = ReviewCandidateCodec.encode(outcome.candidates.map { it.toMatchCandidate() })
            }
        }
        dao.upsertMapping(
            FileMappingEntity(
                fileUri = uri,
                fileName = fileName,
                parsedTitle = parsed.title,
                season = parsed.season,
                episode = parsed.episode,
                mediaId = mediaId,
                viaOverride = viaOverride,
                updatedAt = now,
                resolution = parsed.resolution,
                groupName = parsed.group,
                confidence = confidence,
                reviewReason = reviewReason,
                candidatesJson = candidatesJson,
            ),
        )
        return outcome
    }
}
