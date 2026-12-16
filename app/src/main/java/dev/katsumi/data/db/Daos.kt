package dev.katsumi.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LibraryDao {
    // Shows
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertShow(show: ShowEntity)

    @Query("SELECT * FROM shows WHERE mediaId = :mediaId")
    suspend fun getShow(mediaId: Long): ShowEntity?

    @Query("SELECT * FROM shows ORDER BY title COLLATE NOCASE")
    fun observeShows(): Flow<List<ShowEntity>>

    @Query("SELECT COUNT(*) FROM shows")
    suspend fun showCount(): Int

    /** Cascades to this show's episodes (ForeignKey CASCADE). */
    @Query("DELETE FROM shows WHERE mediaId = :mediaId")
    suspend fun deleteShow(mediaId: Long): Int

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

    @Query("UPDATE file_mappings SET mediaId = :mediaId, viaOverride = :viaOverride, updatedAt = :updatedAt WHERE fileUri = :fileUri")
    suspend fun rematch(fileUri: String, mediaId: Long, viaOverride: Boolean, updatedAt: Long): Int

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
}
