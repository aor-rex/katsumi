package dev.katsumi.data.db

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Wave 4 carried residual: committed Room MIGRATION_1_2 test.
 *
 * Builds a real v1 database file with the v1 schema (Wave 1 entities), inserts
 * rows, closes it, then opens Room v2 with [KatsumiDatabase.MIGRATION_1_2].
 * That exercises Room's onUpgrade path, schema validation and identity-hash
 * write; rows must be preserved and the new columns usable.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MigrationTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "migration-1-2-test.db"

    @After
    fun tearDown() {
        ctx.deleteDatabase(dbName)
    }

    private fun createV1Database() {
        ctx.deleteDatabase(dbName)
        val callback = object : SupportSQLiteOpenHelper.Callback(1) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                V1_DDL.forEach { db.execSQL(it) }
                seedV1(db)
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

    private fun seedV1(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO shows (mediaId, title, coverUrl, coverColor, format, episodes, updatedAt) " +
                "VALUES (154587, 'Frieren', 'https://img/154587.jpg', 4347470, 'TV', 28, 111)",
        )
        db.execSQL("INSERT INTO episodes (mediaId, number, title) VALUES (154587, 15, 'Smells Like Trouble')")
        db.execSQL(
            "INSERT INTO file_mappings (fileUri, fileName, parsedTitle, season, episode, mediaId, viaOverride, updatedAt) " +
                "VALUES ('content://docs/frieren-15.mkv', 'frieren-15.mkv', 'Frieren', 1, 15, 154587, 0, 222)",
        )
        db.execSQL("INSERT INTO match_overrides (pattern, mediaId, createdAt) VALUES ('frieren 15', 154587, 333)")
        db.execSQL(
            "INSERT INTO progress (mediaId, episode, positionMs, durationMs, watched, updatedAt) " +
                "VALUES (154587, 15, 720000, 1440000, 0, 444)",
        )
        db.execSQL(
            "INSERT INTO outbox (mediaId, episode, status, progress, updatedAt, attempts) " +
                "VALUES (154587, 14, 'CURRENT', 14, 555, 0)",
        )
    }

    // Wave 5: the database is now v3; a v1 file migrates 1 -> 2 -> 3. The
    // Wave 4 MIGRATION_1_2 assertions below still run on the migrated file
    // (v3 only adds nullable detail columns, checked by Migration23Test).
    private fun openV2(): KatsumiDatabase =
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
    fun W4M1_migratesV1ToV2PreservingAllRowsAndEnablingNewColumns() = runBlocking {
        createV1Database()

        val db = openV2()
        try {
            val dao = db.libraryDao()
            val outbox = db.outboxDao()

            // Old rows survive
            val show = dao.getShow(154587L)!!
            assertEquals("Frieren", show.title)
            assertEquals("https://img/154587.jpg", show.coverUrl)
            assertEquals(28, show.episodes)
            assertEquals(111L, show.updatedAt)
            assertNull(show.seasonYear) // new column default null

            val mapping = dao.mappingForUri("content://docs/frieren-15.mkv")!!
            assertEquals(154587L, mapping.mediaId)
            assertEquals(15, mapping.episode)
            assertNull(mapping.resolution)
            assertNull(mapping.groupName)
            assertNull(mapping.confidence)
            assertNull(mapping.reviewReason)
            assertNull(mapping.candidatesJson)

            assertEquals(listOf("Smells Like Trouble"), dao.episodesFor(154587L).map { it.title })
            assertNotNull(dao.overrideFor("frieren 15"))
            val progress = dao.progressFor(154587L, 15)!!
            assertEquals(720_000L, progress.positionMs)
            assertEquals(false, progress.watched)
            val pending = outbox.find(154587L, 14)!!
            assertEquals("CURRENT", pending.status)
            assertEquals(14, pending.progress)

            // New v2 columns are writable and readable
            dao.upsertShow(show.copy(seasonYear = 2023, updatedAt = 999L))
            assertEquals(2023, dao.getShow(154587L)!!.seasonYear)
            dao.upsertMapping(
                mapping.copy(
                    resolution = "1080p",
                    groupName = "SubPlease",
                    confidence = 0.92,
                    reviewReason = null,
                    candidatesJson = "[]",
                ),
            )
            val updated = dao.mappingForUri("content://docs/frieren-15.mkv")!!
            assertEquals("1080p", updated.resolution)
            assertEquals("SubPlease", updated.groupName)
            assertEquals(0.92, updated.confidence!!, 0.0001)
            assertTrue(dao.observeShowCards().first().isNotEmpty())
        } finally {
            db.close()
        }

        // Reopen: identity hash from the migration is valid and data is still there
        val reopened = openV2()
        try {
            assertEquals(2023, reopened.libraryDao().getShow(154587L)!!.seasonYear)
            assertEquals(1, reopened.libraryDao().showCount())
        } finally {
            reopened.close()
        }
    }

    @Test
    fun W4M2_migratedDatabaseKeepsForeignKeyCascade() = runBlocking {
        createV1Database()
        val db = openV2()
        try {
            val dao = db.libraryDao()
            dao.deleteShow(154587L)
            assertNull(dao.getShow(154587L))
            assertTrue(dao.episodesFor(154587L).isEmpty())
        } finally {
            db.close()
        }
    }

    companion object {
        /** Exact v1 DDL (Wave 1 entities, Room-generated table/index definitions). */
        private val V1_DDL = listOf(
            "CREATE TABLE IF NOT EXISTS `shows` (`mediaId` INTEGER NOT NULL, `title` TEXT NOT NULL, `coverUrl` TEXT, `coverColor` INTEGER, `format` TEXT, `episodes` INTEGER, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`mediaId`))",
            "CREATE TABLE IF NOT EXISTS `episodes` (`mediaId` INTEGER NOT NULL, `number` INTEGER NOT NULL, `title` TEXT, PRIMARY KEY(`mediaId`, `number`), FOREIGN KEY(`mediaId`) REFERENCES `shows`(`mediaId`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_episodes_mediaId` ON `episodes` (`mediaId`)",
            "CREATE TABLE IF NOT EXISTS `file_mappings` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `fileUri` TEXT NOT NULL, `fileName` TEXT NOT NULL, `parsedTitle` TEXT NOT NULL, `season` INTEGER NOT NULL, `episode` INTEGER NOT NULL, `mediaId` INTEGER, `viaOverride` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_file_mappings_fileUri` ON `file_mappings` (`fileUri`)",
            "CREATE TABLE IF NOT EXISTS `match_overrides` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `pattern` TEXT NOT NULL, `mediaId` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_match_overrides_pattern` ON `match_overrides` (`pattern`)",
            "CREATE TABLE IF NOT EXISTS `progress` (`mediaId` INTEGER NOT NULL, `episode` INTEGER NOT NULL, `positionMs` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `watched` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`mediaId`, `episode`))",
            "CREATE TABLE IF NOT EXISTS `outbox` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `mediaId` INTEGER NOT NULL, `episode` INTEGER NOT NULL, `status` TEXT NOT NULL, `progress` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `attempts` INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_outbox_mediaId_episode` ON `outbox` (`mediaId`, `episode`)",
        )
    }
}
