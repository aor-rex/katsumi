package dev.katsumi.ui

import dev.katsumi.data.library.ContinueItem
import dev.katsumi.data.library.ReviewItem
import dev.katsumi.data.library.ShowCard
import dev.katsumi.data.library.ShowDetail
import dev.katsumi.data.library.WatchStatus
import java.util.Locale
import kotlin.math.roundToInt

/** Pure text formatting for the Wave 2 screens (unit-tested, no Android types). */
object UiFormat {

    /**
     * Review card parse line, e.g.
     * `parsed: title "FRIEREN" · ep 15 · 1080p · 82% confident`.
     * Resolution and confidence are omitted when the scan did not produce them.
     */
    fun parseLine(item: ReviewItem): String {
        val parts = mutableListOf("title \"${item.title}\"", "ep ${item.episode}")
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
