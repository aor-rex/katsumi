package dev.katsumi.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** A matched show (AniList media). Keyed by AniList media id. */
@Entity(tableName = "shows")
data class ShowEntity(
    @PrimaryKey val mediaId: Long,
    val title: String,
    val coverUrl: String? = null,
    val coverColor: Long? = null,
    val format: String? = null,
    val episodes: Int? = null,
    val updatedAt: Long = 0L,
    /** AniList seasonYear, shown as "2023" on the show detail header. */
    val seasonYear: Int? = null,
    // ---- Wave 5: AniList details cache (all null until the first successful fetch) ----
    /** Plain-text synopsis (HTML stripped, trimmed). */
    val synopsis: String? = null,
    /** Comma-separated genre names, e.g. "Adventure,Drama,Fantasy". */
    val genres: String? = null,
    /** AniList meanScore 0..100; hidden in the UI when 0/null. */
    val score: Int? = null,
    /** AniList media status: RELEASING / FINISHED / NOT_YET_RELEASED / CANCELLED / HIATUS. */
    val airingStatus: String? = null,
    /** Main studio name. */
    val studio: String? = null,
    /** Epoch ms of the last successful detail fetch; null = never fetched. */
    val detailFetchedAt: Long? = null,
)

/** One episode of a show. Movies use a single episode numbered 1. */
@Entity(
    tableName = "episodes",
    primaryKeys = ["mediaId", "number"],
    foreignKeys = [
        ForeignKey(
            entity = ShowEntity::class,
            parentColumns = ["mediaId"],
            childColumns = ["mediaId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["mediaId"])],
)
data class EpisodeEntity(
    val mediaId: Long,
    val number: Int,
    val title: String? = null,
    /** AniList streaming-episode thumbnail, cached for the show detail list (v4). */
    val bannerUrl: String? = null,
    /** Per-episode synopsis from the secondary source (Kitsu), when it has one (v5). */
    val synopsis: String? = null,
)

/**
 * Maps one scanned file to its parse result and (when matched) the show it
 * belongs to. Unmatched files stay with mediaId = null and carry everything
 * the review queue needs: parsed line fields, top-candidate confidence, the
 * review reason and the stored candidate snapshot (JSON).
 */
@Entity(tableName = "file_mappings", indices = [Index(value = ["fileUri"], unique = true)])
data class FileMappingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val fileUri: String,
    val fileName: String,
    val parsedTitle: String,
    val season: Int,
    val episode: Int,
    val mediaId: Long? = null,
    val viaOverride: Boolean = false,
    val updatedAt: Long = 0L,
    val resolution: String? = null,
    val groupName: String? = null,
    val confidence: Double? = null,
    val reviewReason: String? = null,
    val candidatesJson: String? = null,
)

/** A user's manual match: normalised filename pattern -> AniList media id. */
@Entity(tableName = "match_overrides", indices = [Index(value = ["pattern"], unique = true)])
data class MatchOverrideEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val pattern: String,
    val mediaId: Long,
    val createdAt: Long = 0L,
)

/** Playback progress for one episode. */
@Entity(tableName = "progress", primaryKeys = ["mediaId", "episode"])
data class ProgressEntity(
    val mediaId: Long,
    val episode: Int,
    val positionMs: Long,
    val durationMs: Long,
    val watched: Boolean = false,
    val updatedAt: Long = 0L,
)

/**
 * Pending AniList mutation. Idempotent by (mediaId, episode): a newer write
 * replaces the older row (last-write-wins).
 */
@Entity(tableName = "outbox", indices = [Index(value = ["mediaId", "episode"], unique = true)])
data class OutboxEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val mediaId: Long,
    val episode: Int,
    val status: String = "CURRENT",
    val progress: Int = 0,
    val updatedAt: Long = 0L,
    val attempts: Int = 0,
)
