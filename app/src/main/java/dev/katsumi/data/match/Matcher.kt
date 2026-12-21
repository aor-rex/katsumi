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
        val candidates: List<ScoredCandidate>,
        val reason: Reason,
    ) : MatchOutcome {
        enum class Reason { AMBIGUOUS, NO_RESULTS, SEARCH_FAILED, LOCAL_ONLY }
    }
}

/** A candidate plus its 0..1 similarity score to the parsed title. */
data class ScoredCandidate(
    val media: AniListMedia,
    val score: Double,
) {
    /** Score as a whole-number percentage (0..100), for the review queue UI. */
    val matchPercent: Int get() = (score * 100).toInt()
}

/** Same normalisation the M3 parser oracle uses for titles (Parsium's `ce`). */
object TitleNormalizer {
    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]+")

    fun normalize(input: String): String =
        input.lowercase().replace(NON_ALNUM, " ").trim()
}

/**
 * Normalised-filename override patterns. Rule (see docs/data-core.md):
 * drop the extension, drop every bracketed group `[...]` / `(...)` (fansub
 * group, resolution, checksum), drop standalone release tags (resolutions,
 * codecs, 10bit, etc.), lowercase and collapse every run of non-letter /
 * non-digit characters to one space. Case, separators, extension, group and
 * resolution variants of the same file share one key.
 */
object OverridePatterns {
    private val BRACKETED = Regex("\\[[^\\]]*\\]|\\([^)]*\\)")
    private val RELEASE_TAGS = setOf(
        "480p", "576p", "720p", "1080p", "1440p", "2160p", "4k", "8k",
        "x264", "x265", "h264", "h265", "hevc", "avc", "av1", "vp9",
        "aac", "ac3", "flac", "opus", "dts", "10bit", "8bit", "hdr", "hdr10",
        "webrip", "webdl", "web", "bluray", "bdrip", "dvdrip", "hdtv", "remux",
    )

    fun fromFileName(fileName: String): String {
        val noExt = fileName.substringBeforeLast('.', fileName)
        val noBrackets = BRACKETED.replace(noExt, " ")
        return TitleNormalizer.normalize(noBrackets)
            .split(' ')
            .filter { it.isNotEmpty() && it !in RELEASE_TAGS }
            .joinToString(" ")
    }
}

/**
 * Decides whether AniList search candidates match a parsed file.
 *
 * Auto-match only when there is a single top hit: its score must reach
 * [threshold], every other candidate must fall below [threshold], and the top
 * hit must lead the runner-up by at least [margin]. Otherwise the file goes to
 * review. Movies are pinned to episode 1.
 */
class Matcher(
    private val threshold: Double = DEFAULT_THRESHOLD,
    private val margin: Double = DEFAULT_MARGIN,
) {

    fun match(parsed: ParsedMedia, candidates: List<AniListMedia>): MatchOutcome {
        if (candidates.isEmpty()) {
            return MatchOutcome.Review(parsed.title, emptyList(), MatchOutcome.Review.Reason.NO_RESULTS)
        }
        val scored = candidates
            .map { ScoredCandidate(it, score(parsed.title, it)) }
            .sortedByDescending { it.score }
        val top = scored.first()
        val runnerUp = scored.getOrNull(1)
        val clearTop = top.score >= threshold &&
            (runnerUp == null || (runnerUp.score < threshold && top.score - runnerUp.score >= margin))
        if (clearTop) {
            val episode = if (top.media.isMovie) 1 else parsed.episode
            return MatchOutcome.AutoMatched(
                mediaId = top.media.id,
                episode = episode,
                confidence = top.score,
                viaOverride = false,
                media = top.media,
            )
        }
        return MatchOutcome.Review(parsed.title, scored, MatchOutcome.Review.Reason.AMBIGUOUS)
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
        const val DEFAULT_MARGIN = 0.05
        private const val CONTAINMENT_FLOOR = 0.8
        private const val TOKEN_SCALE = 0.8
    }
}
