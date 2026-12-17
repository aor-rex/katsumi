package dev.katsumi.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ShowEntity::class,
        EpisodeEntity::class,
        FileMappingEntity::class,
        MatchOverrideEntity::class,
        ProgressEntity::class,
        OutboxEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class KatsumiDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao
    abstract fun outboxDao(): OutboxDao

    companion object {
        const val NAME = "katsumi.db"

        /**
         * v2 (Wave 2): review-queue fields on file_mappings and seasonYear on shows.
         * v1 installs (debug builds before Wave 2) migrate in place.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE shows ADD COLUMN seasonYear INTEGER")
                db.execSQL("ALTER TABLE file_mappings ADD COLUMN resolution TEXT")
                db.execSQL("ALTER TABLE file_mappings ADD COLUMN groupName TEXT")
                db.execSQL("ALTER TABLE file_mappings ADD COLUMN confidence REAL")
                db.execSQL("ALTER TABLE file_mappings ADD COLUMN reviewReason TEXT")
                db.execSQL("ALTER TABLE file_mappings ADD COLUMN candidatesJson TEXT")
            }
        }

        @Volatile
        private var instance: KatsumiDatabase? = null

        fun get(context: Context): KatsumiDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    KatsumiDatabase::class.java,
                    NAME,
                ).addMigrations(MIGRATION_1_2).build().also { instance = it }
            }
    }
}
