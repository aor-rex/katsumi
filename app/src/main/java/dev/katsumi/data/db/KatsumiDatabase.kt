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
    version = 5,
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

        /**
         * v3 (Wave 5): cached AniList details on shows (synopsis, genres, score,
         * airing status, studio, detailFetchedAt). Plain ALTERs, no table rebuild.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE shows ADD COLUMN synopsis TEXT")
                db.execSQL("ALTER TABLE shows ADD COLUMN genres TEXT")
                db.execSQL("ALTER TABLE shows ADD COLUMN score INTEGER")
                db.execSQL("ALTER TABLE shows ADD COLUMN airingStatus TEXT")
                db.execSQL("ALTER TABLE shows ADD COLUMN studio TEXT")
                db.execSQL("ALTER TABLE shows ADD COLUMN detailFetchedAt INTEGER")
            }
        }

        /**
         * v4 (episode metadata): streaming-episode banner on episodes. Episode
         * titles reuse the existing column; plain ALTER, no table rebuild.
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE episodes ADD COLUMN bannerUrl TEXT")
            }
        }

        /**
         * v5 (episode synopses): per-episode synopsis text from the secondary
         * source (Kitsu). Plain ALTER on episodes, no table rebuild.
         */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE episodes ADD COLUMN synopsis TEXT")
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
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5).build().also { instance = it }
            }
    }
}
