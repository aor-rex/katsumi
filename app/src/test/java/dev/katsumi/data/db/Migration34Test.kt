package dev.katsumi.data.db

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Room MIGRATION_3_4 (schema v3 -> v4): the episode banner column is added
 * without a table rebuild and every v3 row survives.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Migration34Test {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "migration-3-4-test.db"

    @After
    fun tearDown() {
        ctx.deleteDatabase(dbName)
    }

    private fun createV3(seed: SupportSQLiteDatabase.() -> Unit) {
        ctx.deleteDatabase(dbName)
        val callback = object : SupportSQLiteOpenHelper.Callback(3) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                V3_DDL.forEach { db.execSQL(it) }
                db.seed()
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx)
                .name(dbName)
                .callback(callback)
                .build(),
        )
        helper.writableDatabase
        helper.close()
    }

    private fun openV4(): KatsumiDatabase =
        Room.databaseBuilder(ctx, KatsumiDatabase::class.java, dbName)
            .addMigrations(
                KatsumiDatabase.MIGRATION_1_2,
                KatsumiDatabase.MIGRATION_2_3,
                KatsumiDatabase.MIGRATION_3_4,
                KatsumiDatabase.MIGRATION_4_5,
            )
            .allowMainThreadQueries()
            .build()

    @Test
    fun migratesV3ToV4PreservingRowsAndAddingTheBannerColumn() = runBlocking {
        createV3 {
            execSQL("INSERT INTO shows (mediaId, title, updatedAt) VALUES (154587, 'Frieren', 111)")
            execSQL("INSERT INTO episodes (mediaId, number, title) VALUES (154587, 15, 'Smells Like Trouble')")
        }

        val db = openV4()
        try {
            val dao = db.libraryDao()
            val episode = dao.episodesFor(154587L).single()
            assertEquals("Smells Like Trouble", episode.title)
            assertNull(episode.bannerUrl)

            // The new column is writable and round-trips.
            dao.upsertEpisodes(listOf(episode.copy(bannerUrl = "https://img/15.jpg")))
            assertEquals("https://img/15.jpg", dao.episodesFor(154587L).single().bannerUrl)
        } finally {
            db.close()
        }

        // Reopen: the identity hash written by the migration is valid, data is there.
        val reopened = openV4()
        try {
            assertEquals("https://img/15.jpg", reopened.libraryDao().episodesFor(154587L).single().bannerUrl)
        } finally {
            reopened.close()
        }
    }

    companion object {
        /** Exact v3 DDL: v2 schema + the Wave 5 show detail columns. */
        private val V3_DDL = listOf(
            "CREATE TABLE IF NOT EXISTS `shows` (`mediaId` INTEGER NOT NULL, `title` TEXT NOT NULL, `coverUrl` TEXT, `coverColor` INTEGER, `format` TEXT, `episodes` INTEGER, `updatedAt` INTEGER NOT NULL, `seasonYear` INTEGER, `synopsis` TEXT, `genres` TEXT, `score` INTEGER, `airingStatus` TEXT, `studio` TEXT, `detailFetchedAt` INTEGER, PRIMARY KEY(`mediaId`))",
            "CREATE TABLE IF NOT EXISTS `episodes` (`mediaId` INTEGER NOT NULL, `number` INTEGER NOT NULL, `title` TEXT, PRIMARY KEY(`mediaId`, `number`), FOREIGN KEY(`mediaId`) REFERENCES `shows`(`mediaId`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_episodes_mediaId` ON `episodes` (`mediaId`)",
            "CREATE TABLE IF NOT EXISTS `file_mappings` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `fileUri` TEXT NOT NULL, `fileName` TEXT NOT NULL, `parsedTitle` TEXT NOT NULL, `season` INTEGER NOT NULL, `episode` INTEGER NOT NULL, `mediaId` INTEGER, `viaOverride` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `resolution` TEXT, `groupName` TEXT, `confidence` REAL, `reviewReason` TEXT, `candidatesJson` TEXT)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_file_mappings_fileUri` ON `file_mappings` (`fileUri`)",
            "CREATE TABLE IF NOT EXISTS `match_overrides` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `pattern` TEXT NOT NULL, `mediaId` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_match_overrides_pattern` ON `match_overrides` (`pattern`)",
            "CREATE TABLE IF NOT EXISTS `progress` (`mediaId` INTEGER NOT NULL, `episode` INTEGER NOT NULL, `positionMs` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `watched` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`mediaId`, `episode`))",
            "CREATE TABLE IF NOT EXISTS `outbox` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `mediaId` INTEGER NOT NULL, `episode` INTEGER NOT NULL, `status` TEXT NOT NULL, `progress` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `attempts` INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_outbox_mediaId_episode` ON `outbox` (`mediaId`, `episode`)",
        )
    }
}
