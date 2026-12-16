package dev.katsumi.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ShowEntity::class,
        EpisodeEntity::class,
        FileMappingEntity::class,
        MatchOverrideEntity::class,
        ProgressEntity::class,
        OutboxEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class KatsumiDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao
    abstract fun outboxDao(): OutboxDao

    companion object {
        const val NAME = "katsumi.db"

        @Volatile
        private var instance: KatsumiDatabase? = null

        fun get(context: Context): KatsumiDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    KatsumiDatabase::class.java,
                    NAME,
                ).build().also { instance = it }
            }
    }
}
