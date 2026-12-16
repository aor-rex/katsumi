package dev.katsumi.data.match

import dev.katsumi.data.anilist.AniListTracker
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.db.LibraryDao
import dev.katsumi.data.db.MatchOverrideEntity
import dev.katsumi.parser.ParsedMedia

/**
 * Persistent filename-pattern -> mediaId overrides in Room.
 * A pattern is derived from the file name, so the same kind of file
 * auto-matches on every future rescan.
 */
class OverrideStore(
    private val dao: LibraryDao,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun save(fileName: String, mediaId: Long) {
        dao.insertOverride(
            MatchOverrideEntity(
                pattern = OverridePatterns.fromFileName(fileName),
                mediaId = mediaId,
                createdAt = clock(),
            ),
        )
    }

    suspend fun lookup(fileName: String): Long? =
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
    private val overrides: OverrideStore,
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
