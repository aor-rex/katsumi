package dev.katsumi.ui

import dev.katsumi.data.library.ContinueItem
import dev.katsumi.data.library.ReviewItem
import dev.katsumi.data.library.ShowCard
import dev.katsumi.data.library.ShowDetail
import dev.katsumi.data.library.WatchStatus
import java.util.Locale
import kotlin.math.roundToInt

/** `1 show` / `2 shows`; regular nouns only. */
fun plural(count: Int, noun: String): String = if (count == 1) noun else "${noun}s"

/** Pure text formatting for the Wave 2 screens (unit-tested, no Android types). */
object UiFormat {

    /**
     * Review card parse line, e.g.
     * `parsed: title "FRIEREN" · ep 15 · 1080p · 82% confident`.
     * Resolution and confidence are omitted when the scan did not produce them.
     */
    fun parseLine(item: ReviewItem): String {
        val parts = mutableListOf("title \"${item.title}\"")
        // Season 1 is the default and would be noise on every row; a real
        // season number is what tells S02E01 apart from S01E01.
        if (item.season > 1) parts += "S${item.season}"
        parts += "ep ${item.episode}"
        item.resolution?.takeIf { it.isNotBlank() }?.let { parts += it }
        parts += item.confidencePercent?.let { "$it% confident" } ?: "no candidates"
        return "parsed: " + parts.joinToString(" · ")
    }

    /** Library card episode label, e.g. `EP 14/28` or `EP 13/13 ✓`. */
    fun episodeLabel(card: ShowCard): String {
        if (card.totalEpisodes <= 0) return "no episodes"
        val base = "EP ${card.currentEpisode}/${card.totalEpisodes}"
        return if (card.isCompleted) "$base ✓" else base
    }

    /** Show detail header meta, e.g. `2023 · TV`. */
    fun showMeta(detail: ShowDetail): String {
        val parts = mutableListOf<String>()
        detail.year?.let { parts += it.toString() }
        detail.format?.takeIf { it.isNotBlank() }?.let { parts += it }
        return parts.joinToString(" · ")
    }

    /** Show detail status pill, e.g. `WATCHING · EP 14/28` or `COMPLETED`. */
    fun detailStatusLabel(detail: ShowDetail): String = when (detail.status) {
        WatchStatus.COMPLETED -> "COMPLETED · EP ${detail.totalEpisodes}/${detail.totalEpisodes}"
        WatchStatus.WATCHING -> "WATCHING · EP ${detail.currentEpisode}/${detail.totalEpisodes}"
        WatchStatus.NOT_STARTED ->
            if (detail.totalEpisodes > 0) "NOT STARTED · EP 0/${detail.totalEpisodes}" else "NOT STARTED"
    }

    /** Wave 5: AniList score as percent (`84%`); null/0 means unscored and is hidden. */
    fun scoreLabel(score: Int?): String? = score?.takeIf { it > 0 }?.let { "$it%" }

    /** Wave 5: airing status (`RELEASING`, `FINISHED`, …), or null when absent. */
    fun airingLabel(status: String?): String? = status?.trim()?.takeIf { it.isNotEmpty() }

    /** Wave 5: genre list as `Adventure · Drama`, or null when empty. */
    fun genresLabel(genres: List<String>): String? =
        genres.map { it.trim() }.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }?.joinToString(" · ")

    /** Wave 5: one facts line, e.g. `84% · Madhouse · RELEASING`; null when nothing is cached. */
    fun detailFacts(detail: ShowDetail): String? =
        listOfNotNull(scoreLabel(detail.score), detail.studio?.takeIf { it.isNotBlank() }, airingLabel(detail.airingStatus))
            .takeIf { it.isNotEmpty() }
            ?.joinToString(" · ")

    /** Episode row subtitle: `SubsPlease · 1080p · [SubPlease] Frieren - 15.mkv`. */
    fun episodeSubtitle(group: String?, resolution: String?, fileName: String?): String =
        listOfNotNull(
            group?.takeIf { it.isNotBlank() },
            resolution?.takeIf { it.isNotBlank() },
            fileName?.takeIf { it.isNotBlank() },
        ).joinToString(" · ")

    /** Continue card progress: `32% · 7m 12s / 24m 0s`. */
    fun continueProgress(item: ContinueItem): String {
        val pct = if (item.durationMs > 0) {
            ((item.positionMs.toDouble() / item.durationMs) * 100).roundToInt().coerceIn(0, 100)
        } else {
            0
        }
        return "$pct% · ${clock(item.positionMs)} / ${clock(item.durationMs)}"
    }

    /** `3h 42m` / `42m` for a watched-time total. */
    fun duration(ms: Long): String {
        val minutes = ms.coerceAtLeast(0L) / 60_000L
        val h = minutes / 60
        val m = minutes % 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    /** `7m 12s` / `1h 02m`. Rounds down to the second. */
    fun clock(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) {
            String.format(Locale.US, "%dh %02dm", h, m)
        } else {
            String.format(Locale.US, "%dm %02ds", m, s)
        }
    }
}
