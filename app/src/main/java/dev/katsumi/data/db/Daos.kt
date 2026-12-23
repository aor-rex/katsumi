package dev.katsumi.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Aggregate row behind one library grid card (Wave 2). */
data class ShowCardRow(
    val mediaId: Long,
    val title: String,
    val coverUrl: String?,
    val coverColor: Long?,
    val format: String?,
    val seasonYear: Int?,
    val anilistEpisodes: Int?,
    val mappedEpisodes: Int,
    val maxEpisodeNumber: Int,
    val watchedEpisodes: Int,
    val currentEpisode: Int,
)

/** Aggregate row behind Settings -> Statistics. */
data class StatsRow(
    val watchedEpisodes: Int,
    val inProgressEpisodes: Int,
    val watchedMs: Long,
)

/** Row behind the Continue tab: most recent started, unwatched episode. */
data class ContinueRow(
    val mediaId: Long,
    val episode: Int,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    val showTitle: String,
    val coverUrl: String?,
    val coverColor: Long?,
    val fileName: String?,
    val fileUri: String?,
)

@Dao
interface LibraryDao {
    // Shows
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertShow(show: ShowEntity)

    @Query("SELECT * FROM shows WHERE mediaId = :mediaId")
    suspend fun getShow(mediaId: Long): ShowEntity?

    @Query("SELECT * FROM shows WHERE mediaId = :mediaId")
    fun observeShow(mediaId: Long): Flow<ShowEntity?>

    @Query("SELECT * FROM shows ORDER BY title COLLATE NOCASE")
    fun observeShows(): Flow<List<ShowEntity>>

    @Query("SELECT COUNT(*) FROM shows")
    suspend fun showCount(): Int

    /** Cascades to this show's episodes (ForeignKey CASCADE). */
    @Query("DELETE FROM shows WHERE mediaId = :mediaId")
    suspend fun deleteShow(mediaId: Long): Int

    /** One grid card per show: episode counts and watched/current progress. */
    @Query(
        "SELECT s.mediaId AS mediaId, s.title AS title, s.coverUrl AS coverUrl, s.coverColor AS coverColor, " +
            "s.format AS format, s.seasonYear AS seasonYear, s.episodes AS anilistEpisodes, " +
            "(SELECT COUNT(*) FROM episodes e WHERE e.mediaId = s.mediaId) AS mappedEpisodes, " +
            "(SELECT COALESCE(MAX(e.number), 0) FROM episodes e WHERE e.mediaId = s.mediaId) AS maxEpisodeNumber, " +
            "(SELECT COUNT(*) FROM progress p WHERE p.mediaId = s.mediaId AND p.watched = 1) AS watchedEpisodes, " +
            "(SELECT COALESCE(MAX(p.episode), 0) FROM progress p WHERE p.mediaId = s.mediaId AND (p.watched = 1 OR p.positionMs > 0)) AS currentEpisode " +
            "FROM shows s ORDER BY s.title COLLATE NOCASE",
    )
    fun observeShowCards(): Flow<List<ShowCardRow>>

    // Episodes
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEpisodes(episodes: List<EpisodeEntity>)

    @Query("SELECT * FROM episodes WHERE mediaId = :mediaId ORDER BY number")
    suspend fun episodesFor(mediaId: Long): List<EpisodeEntity>

    @Query("SELECT COUNT(*) FROM episodes WHERE mediaId = :mediaId")
    suspend fun episodeCount(mediaId: Long): Int

    @Query("SELECT * FROM episodes WHERE mediaId = :mediaId ORDER BY number")
    fun observeEpisodes(mediaId: Long): Flow<List<EpisodeEntity>>

    // File mappings
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMapping(mapping: FileMappingEntity): Long

    @Query("SELECT * FROM file_mappings WHERE fileUri = :fileUri")
    suspend fun mappingForUri(fileUri: String): FileMappingEntity?

    @Query("SELECT * FROM file_mappings ORDER BY fileName")
    fun observeMappings(): Flow<List<FileMappingEntity>>

    /** Unmatched files: the review queue. */
    @Query("SELECT * FROM file_mappings WHERE mediaId IS NULL ORDER BY fileName")
    fun observeReviewMappings(): Flow<List<FileMappingEntity>>

    /** Matched files. */
    @Query("SELECT * FROM file_mappings WHERE mediaId IS NOT NULL ORDER BY fileName")
    fun observeMatchedMappings(): Flow<List<FileMappingEntity>>

    @Query("SELECT * FROM file_mappings WHERE mediaId = :mediaId ORDER BY episode")
    fun observeMappingsForShow(mediaId: Long): Flow<List<FileMappingEntity>>

    @Query("UPDATE file_mappings SET mediaId = :mediaId, viaOverride = :viaOverride, updatedAt = :updatedAt WHERE fileUri = :fileUri")
    suspend fun rematch(fileUri: String, mediaId: Long, viaOverride: Boolean, updatedAt: Long): Int

    /** Rematches a pending review row after the user picks a candidate. */
    @Query(
        "UPDATE file_mappings SET mediaId = :mediaId, viaOverride = :viaOverride, episode = :episode, " +
            "confidence = :confidence, reviewReason = NULL, candidatesJson = NULL, updatedAt = :updatedAt " +
            "WHERE fileUri = :fileUri",
    )
    suspend fun resolvePending(
        fileUri: String,
        mediaId: Long,
        viaOverride: Boolean,
        episode: Int,
        confidence: Double,
        updatedAt: Long,
    ): Int

    @Query("DELETE FROM file_mappings")
    suspend fun clearMappings()

    // Match overrides
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOverride(override: MatchOverrideEntity)

    @Query("SELECT * FROM match_overrides WHERE pattern = :pattern")
    suspend fun overrideFor(pattern: String): MatchOverrideEntity?

    @Query("SELECT * FROM match_overrides ORDER BY pattern")
    suspend fun allOverrides(): List<MatchOverrideEntity>

    @Query("DELETE FROM match_overrides WHERE pattern = :pattern")
    suspend fun deleteOverride(pattern: String)

    // Progress
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProgress(progress: ProgressEntity)

    @Query("SELECT * FROM progress WHERE mediaId = :mediaId AND episode = :episode")
    suspend fun progressFor(mediaId: Long, episode: Int): ProgressEntity?

    @Query("SELECT * FROM progress WHERE mediaId = :mediaId ORDER BY episode")
    suspend fun progressForMedia(mediaId: Long): List<ProgressEntity>

    @Query("SELECT * FROM progress WHERE mediaId = :mediaId ORDER BY episode")
    fun observeProgressForMedia(mediaId: Long): Flow<List<ProgressEntity>>

    /** Settings -> Statistics: watched / in-progress totals and watched runtime. */
    @Query(
        "SELECT COALESCE(SUM(CASE WHEN watched = 1 THEN 1 ELSE 0 END), 0) AS watchedEpisodes, " +
            "COALESCE(SUM(CASE WHEN watched = 0 AND positionMs > 0 THEN 1 ELSE 0 END), 0) AS inProgressEpisodes, " +
            "COALESCE(SUM(CASE WHEN watched = 1 THEN durationMs ELSE 0 END), 0) AS watchedMs " +
            "FROM progress",
    )
    fun observeStats(): Flow<StatsRow>

    /** Continue tab: the most recently updated started-but-unwatched episode. */
    @Query(
        "SELECT p.mediaId AS mediaId, p.episode AS episode, p.positionMs AS positionMs, " +
            "p.durationMs AS durationMs, p.updatedAt AS updatedAt, s.title AS showTitle, " +
            "s.coverUrl AS coverUrl, s.coverColor AS coverColor, " +
            "(SELECT m.fileName FROM file_mappings m WHERE m.mediaId = p.mediaId AND m.episode = p.episode LIMIT 1) AS fileName, " +
            "(SELECT m.fileUri FROM file_mappings m WHERE m.mediaId = p.mediaId AND m.episode = p.episode LIMIT 1) AS fileUri " +
            "FROM progress p JOIN shows s ON s.mediaId = p.mediaId " +
            "WHERE p.watched = 0 AND p.positionMs > 0 " +
            "ORDER BY p.updatedAt DESC LIMIT 1",
    )
    fun observeContinueRow(): Flow<ContinueRow?>
}

@Dao
interface OutboxDao {
    /** Idempotent by (mediaId, episode): replaces any pending row for the same episode. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: OutboxEntity): Long

    @Query("SELECT * FROM outbox ORDER BY updatedAt ASC")
    suspend fun all(): List<OutboxEntity>

    @Query("SELECT * FROM outbox WHERE mediaId = :mediaId AND episode = :episode")
    suspend fun find(mediaId: Long, episode: Int): OutboxEntity?

    @Query("DELETE FROM outbox WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT COUNT(*) FROM outbox")
    suspend fun count(): Int

    /** Wave 5: pending rows for one show (newest-wins conflict check on re-pull). */
    @Query("SELECT * FROM outbox WHERE mediaId = :mediaId")
    suspend fun allForMedia(mediaId: Long): List<OutboxEntity>

    /** Wave 5: remote newer than a pending local change replaces it. */
    @Query("DELETE FROM outbox WHERE mediaId = :mediaId")
    suspend fun deleteForMedia(mediaId: Long): Int
}
