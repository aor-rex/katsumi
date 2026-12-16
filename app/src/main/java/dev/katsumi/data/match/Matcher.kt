package dev.katsumi.data.match

import dev.katsumi.data.anilist.AniListMedia
import dev.katsumi.parser.ParsedMedia

sealed interface MatchOutcome {
    /** Unambiguous match: either a saved override or a single clear AniList hit. */
    data class AutoMatched(
        val mediaId: Long,
        val episode: Int,
        val confidence: Double,
        val viaOverride: Boolean,
        val media: AniListMedia? = null,
    ) : MatchOutcome

    /** Goes to the review queue. */
    data class Review(
        val parsedTitle: String,
        val candidates: List<AniListMedia>,
        val reason: Reason,
    ) : MatchOutcome {
        enum class Reason { AMBIGUOUS, NO_RESULTS, SEARCH_FAILED }
    }
}

/** Same normalisation the M3 parser oracle uses for titles (Parsium's `ce`). */
object TitleNormalizer {
    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]+")

    fun normalize(input: String): String =
        input.lowercase().replace(NON_ALNUM, " ").trim()
}

/** Normalised-filename override patterns (extension dropped, lowercase, single spaces). */
object OverridePatterns {
    fun fromFileName(fileName: String): String =
        TitleNormalizer.normalize(fileName.substringBeforeLast('.', fileName))
}

/**
 * Decides whether AniList search candidates match a parsed file.
 *
 * Auto-match only when there is a single top hit: its score must reach
 * [threshold] and every other candidate must fall below it. Otherwise the file
 * goes to review. Movies are pinned to episode 1.
 */
class Matcher(private val threshold: Double = DEFAULT_THRESHOLD) {

    fun match(parsed: ParsedMedia, candidates: List<AniListMedia>): MatchOutcome {
        if (candidates.isEmpty()) {
            return MatchOutcome.Review(parsed.title, emptyList(), MatchOutcome.Review.Reason.NO_RESULTS)
        }
        val scored = candidates
            .map { it to score(parsed.title, it) }
            .sortedByDescending { it.second }
        val top = scored.first()
        val runnerUp = scored.getOrNull(1)?.second
        if (top.second >= threshold && (runnerUp == null || runnerUp < threshold)) {
            val episode = if (top.first.isMovie) 1 else parsed.episode
            return MatchOutcome.AutoMatched(
                mediaId = top.first.id,
                episode = episode,
                confidence = top.second,
                viaOverride = false,
                media = top.first,
            )
        }
        return MatchOutcome.Review(parsed.title, candidates, MatchOutcome.Review.Reason.AMBIGUOUS)
    }

    fun score(parsedTitle: String, media: AniListMedia): Double {
        val titles = media.title.all()
        if (titles.isEmpty()) return 0.0
        return titles.maxOf { similarity(parsedTitle, it) }
    }

    fun similarity(a: String, b: String): Double {
        val na = TitleNormalizer.normalize(a)
        val nb = TitleNormalizer.normalize(b)
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        if (na == nb) return 1.0
        val shorter = if (na.length <= nb.length) na else nb
        val longer = if (na.length <= nb.length) nb else na
        if (" $longer ".contains(" $shorter ")) {
            return CONTAINMENT_FLOOR +
                (1.0 - CONTAINMENT_FLOOR) * shorter.length.toDouble() / longer.length.toDouble()
        }
        val ta = na.split(' ').toSet()
        val tb = nb.split(' ').toSet()
        val common = ta.intersect(tb).size
        if (common == 0) return 0.0
        return TOKEN_SCALE * common.toDouble() / maxOf(ta.size, tb.size)
    }

    companion object {
        const val DEFAULT_THRESHOLD = 0.85
        private const val CONTAINMENT_FLOOR = 0.8
        private const val TOKEN_SCALE = 0.8
    }
}
