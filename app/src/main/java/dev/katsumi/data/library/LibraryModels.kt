package dev.katsumi.data.library

import dev.katsumi.data.anilist.AniListMedia
import dev.katsumi.data.match.ScoredCandidate
import dev.katsumi.parser.ParsedMedia
import kotlinx.serialization.Serializable

/**
 * Pure model types shared by the repository, the UI controllers and the
 * tests. No Android types here, so controller tests run on a plain JVM.
 */

/** One AniList candidate shown in the review queue or in manual search. */
@Serializable
data class MatchCandidate(
    val mediaId: Long,
    val title: String,
    val year: Int? = null,
    val coverUrl: String? = null,
    val coverColor: Long? = null,
    val format: String? = null,
    val episodes: Int? = null,
    val matchPercent: Int = 0,
)

/** Why a file is in the review queue (mirrors MatchOutcome.Review.Reason). */
enum class ReviewReason { AMBIGUOUS, NO_RESULTS, SEARCH_FAILED, LOCAL_ONLY }

/** One unmatched scanned file waiting for the user's pick. */
data class ReviewItem(
    val fileUri: String,
    val fileName: String,
    val title: String,
    val season: Int,
    val episode: Int,
    val resolution: String? = null,
    val group: String? = null,
    val confidencePercent: Int? = null,
    val reason: ReviewReason = ReviewReason.NO_RESULTS,
    val candidates: List<MatchCandidate> = emptyList(),
)

/** A scanned file handed to the repository for import (pure form of Scanner.MediaFile). */
data class ScannedFile(
    val fileUri: String,
    val fileName: String,
    val parsed: ParsedMedia,
)

enum class WatchStatus { WATCHING, COMPLETED, NOT_STARTED }

/** Library grid card: cover, title and episode progress. */
data class ShowCard(
    val mediaId: Long,
    val title: String,
    val coverUrl: String? = null,
    val coverColor: Long? = null,
    val format: String? = null,
    val totalEpisodes: Int = 0,
    val watchedEpisodes: Int = 0,
    val currentEpisode: Int = 0,
    val isCompleted: Boolean = false,
    val progressFraction: Float = 0f,
)

/** One episode row on the show detail page. */
data class EpisodeRow(
    val number: Int,
    val title: String? = null,
    val fileUri: String? = null,
    val fileName: String? = null,
    val group: String? = null,
    val resolution: String? = null,
    val watched: Boolean = false,
    val inProgress: Boolean = false,
    val upNext: Boolean = false,
    /** AniList streaming-episode thumbnail, when cached. */
    val bannerUrl: String? = null,
    /**
     * Episode synopsis. AniList exposes none per episode, so this currently
     * carries the show's synopsis (the only one available); it is a separate
     * field so a real per-episode source can fill it later without a UI change.
     */
    val synopsis: String? = null,
)

/** Show detail: header metadata plus the episode list. */
data class ShowDetail(
    val mediaId: Long,
    val title: String,
    val coverUrl: String? = null,
    val coverColor: Long? = null,
    val format: String? = null,
    val year: Int? = null,
    val totalEpisodes: Int = 0,
    val watchedEpisodes: Int = 0,
    val status: WatchStatus = WatchStatus.NOT_STARTED,
    val currentEpisode: Int = 0,
    val nextEpisode: EpisodeRow? = null,
    val episodes: List<EpisodeRow> = emptyList(),
    // ---- Wave 5: cached AniList detail fields (all empty/null until fetched) ----
    val synopsis: String? = null,
    val genres: List<String> = emptyList(),
    /** meanScore 0..100; null or 0 means "not scored" (hidden in the UI). */
    val score: Int? = null,
    /** RELEASING / FINISHED / NOT_YET_RELEASED / CANCELLED / HIATUS. */
    val airingStatus: String? = null,
    val studio: String? = null,
)

/** Continue tab item: the most recent in-progress episode. */
data class ContinueItem(
    val mediaId: Long,
    val showTitle: String,
    val episode: Int,
    val positionMs: Long,
    val durationMs: Long,
    val coverUrl: String? = null,
    val coverColor: Long? = null,
    val fileName: String? = null,
    val fileUri: String? = null,
    val updatedAt: Long = 0L,
)

/** Totals for Settings -> Statistics, from the local progress table. */
data class LibraryStats(
    val shows: Int = 0,
    val watchedEpisodes: Int = 0,
    val inProgressEpisodes: Int = 0,
    /** Summed runtime of watched episodes (only where the duration is known). */
    val watchedMs: Long = 0L,
)

/** Counts for the library header, the review footer and Settings -> Library. */
data class LibraryCounts(
    val shows: Int = 0,
    val matchedFiles: Int = 0,
    val unmatchedFiles: Int = 0,
)

/** Converts a scored matcher candidate into the persisted/display candidate. */
fun ScoredCandidate.toMatchCandidate(): MatchCandidate = MatchCandidate(
    mediaId = media.id,
    title = media.title.preferred() ?: "Untitled #${media.id}",
    year = media.seasonYear,
    coverUrl = media.coverImage?.large,
    coverColor = media.coverImage?.colorLong(),
    format = media.format,
    episodes = media.episodes,
    matchPercent = matchPercent,
)

/** Converts an AniList search hit into a manual-search candidate. */
fun AniListMedia.toMatchCandidate(matchPercent: Int): MatchCandidate = MatchCandidate(
    mediaId = id,
    title = title.preferred() ?: "Untitled #$id",
    year = seasonYear,
    coverUrl = coverImage?.large,
    coverColor = coverImage?.colorLong(),
    format = format,
    episodes = episodes,
    matchPercent = matchPercent,
)
