package dev.katsumi.data.db

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import dev.katsumi.data.library.RoomLibraryRepository
import dev.katsumi.data.match.Matcher
import dev.katsumi.data.match.MatchResolver
import dev.katsumi.data.match.OverrideStore
import dev.katsumi.data.match.ScanImporter
import dev.katsumi.data.anilist.AniListMedia
import dev.katsumi.data.anilist.AniListTracker
import dev.katsumi.data.anilist.ApiResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Wave 5: committed Room MIGRATION_2_3 test (schema v2 -> v3).
 *
 * Builds a real v2 database file with the exact v2 schema (Wave 4 entities)
 * and rows, closes it, opens Room v3 with [KatsumiDatabase.MIGRATION_2_3]
 * (no destructive fallback), checks every row survives, the six new show
 * columns are usable, the detail page renders them, and the identity hash
 * works on reopen. Also checks the full v1 -> v3 chain.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Migration23Test {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "migration-2-3-test.db"

    @After
    fun tearDown() {
        ctx.deleteDatabase(dbName)
    }

    private fun createFile(version: Int, ddl: List<String>, seed: SupportSQLiteDatabase.() -> Unit) {
        ctx.deleteDatabase(dbName)
        val callback = object : SupportSQLiteOpenHelper.Callback(version) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                ddl.forEach { db.execSQL(it) }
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

    private fun SupportSQLiteDatabase.seedV2() {
        execSQL(
            "INSERT INTO shows (mediaId, title, coverUrl, coverColor, format, episodes, updatedAt, seasonYear) " +
                "VALUES (154587, 'Frieren', 'https://img/154587.jpg', 4347470, 'TV', 28, 111, 2023)",
        )
        execSQL("INSERT INTO shows (mediaId, title, updatedAt, seasonYear) VALUES (47, 'A Silent Voice', 112, 2016)")
        execSQL("INSERT INTO episodes (mediaId, number, title) VALUES (154587, 15, 'Smells Like Trouble')")
        execSQL(
            "INSERT INTO file_mappings (fileUri, fileName, parsedTitle, season, episode, mediaId, viaOverride, updatedAt, " +
                "resolution, groupName, confidence, reviewReason, candidatesJson) " +
                "VALUES ('content://docs/frieren-15.mkv', 'frieren-15.mkv', 'Frieren', 1, 15, 154587, 0, 222, " +
                "'1080p', 'SubPlease', 0.92, NULL, NULL)",
        )
        execSQL("INSERT INTO match_overrides (pattern, mediaId, createdAt) VALUES ('frieren 15', 154587, 333)")
        execSQL(
            "INSERT INTO progress (mediaId, episode, positionMs, durationMs, watched, updatedAt) " +
                "VALUES (154587, 15, 720000, 1440000, 0, 444)",
        )
        execSQL(
            "INSERT INTO outbox (mediaId, episode, status, progress, updatedAt, attempts) " +
                "VALUES (154587, 14, 'CURRENT', 14, 555, 0)",
        )
    }

    private fun openV3(): KatsumiDatabase =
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
    fun W5M1_migratesV2ToV3PreservingRowsAndAddingDetailColumns() = runBlocking {
        createFile(2, V2_DDL) { seedV2() }

        val db = openV3()
        try {
            val dao = db.libraryDao()
            val outbox = db.outboxDao()

            val show = dao.getShow(154587L)!!
            assertEquals("Frieren", show.title)
            assertEquals("https://img/154587.jpg", show.coverUrl)
            assertEquals(28, show.episodes)
            assertEquals(2023, show.seasonYear)
            assertEquals(111L, show.updatedAt)
            // New v3 columns default to null (never fetched)
            assertNull(show.synopsis)
            assertNull(show.genres)
            assertNull(show.score)
            assertNull(show.airingStatus)
            assertNull(show.studio)
            assertNull(show.detailFetchedAt)
            assertEquals(2, dao.showCount())

            val mapping = dao.mappingForUri("content://docs/frieren-15.mkv")!!
            assertEquals(1080, mapping.resolution?.replace("p", "")?.toInt())
            assertEquals("SubPlease", mapping.groupName)
            assertEquals(0.92, mapping.confidence!!, 0.0001)
            assertEquals(listOf("Smells Like Trouble"), dao.episodesFor(154587L).map { it.title })
            assertEquals(720_000L, dao.progressFor(154587L, 15)!!.positionMs)
            assertEquals(14, outbox.find(154587L, 14)!!.progress)

            // New v3 columns are writable and reach the show detail page
            val updated = show.copy(
                synopsis = "An elf mage travels.",
                genres = "Adventure,Drama",
                score = 84,
                airingStatus = "FINISHED",
                studio = "Madhouse",
                detailFetchedAt = 777L,
            )
            dao.upsertShow(updated)
            val stored = dao.getShow(154587L)!!
            assertEquals("An elf mage travels.", stored.synopsis)
            assertEquals("Adventure,Drama", stored.genres)
            assertEquals(84, stored.score)
            assertEquals("FINISHED", stored.airingStatus)
            assertEquals("Madhouse", stored.studio)
            assertEquals(777L, stored.detailFetchedAt)

            val tracker = object : AniListTracker {
                override suspend fun search(query: String, perPage: Int): ApiResult<List<AniListMedia>> =
                    ApiResult.Success(emptyList())
            }
            val overrides = OverrideStore(dao)
            val repo = RoomLibraryRepository(
                dao = dao,
                overrides = overrides,
                importer = ScanImporter(dao, MatchResolver(overrides, tracker, Matcher())),
                tracker = tracker,
                matcher = Matcher(),
            )
            val detail = repo.observeShowDetail(154587L).first()!!
            assertEquals("An elf mage travels.", detail.synopsis)
            assertEquals(listOf("Adventure", "Drama"), detail.genres)
            assertEquals(84, detail.score)
            assertEquals("FINISHED", detail.airingStatus)
            assertEquals("Madhouse", detail.studio)
        } finally {
            db.close()
        }

        // Reopen: identity hash written by the migration is valid, data still there
        val reopened = openV3()
        try {
            val show = reopened.libraryDao().getShow(154587L)!!
            assertEquals(84, show.score)
            assertEquals("Madhouse", show.studio)
            assertEquals(2, reopened.libraryDao().showCount())
        } finally {
            reopened.close()
        }
    }

    @Test
    fun W5M2_migratesV1AllTheWayToV3() = runBlocking {
        createFile(1, V1_DDL) {
            execSQL(
                "INSERT INTO shows (mediaId, title, coverUrl, coverColor, format, episodes, updatedAt) " +
                    "VALUES (154587, 'Frieren', 'https://img/154587.jpg', 4347470, 'TV', 28, 111)",
            )
            execSQL("INSERT INTO episodes (mediaId, number, title) VALUES (154587, 15, 'Smells Like Trouble')")
            execSQL(
                "INSERT INTO progress (mediaId, episode, positionMs, durationMs, watched, updatedAt) " +
                    "VALUES (154587, 15, 720000, 1440000, 0, 444)",
            )
        }

        val db = openV3()
        try {
            val dao = db.libraryDao()
            val show = dao.getShow(154587L)!!
            assertEquals("Frieren", show.title)
            assertNull(show.seasonYear)
            assertNull(show.synopsis)
            assertNull(show.detailFetchedAt)
            assertEquals(720_000L, dao.progressFor(154587L, 15)!!.positionMs)
            dao.upsertShow(show.copy(score = 84, studio = "Madhouse", detailFetchedAt = 5L))
            assertEquals("Madhouse", dao.getShow(154587L)!!.studio)
            assertTrue(dao.observeShowCards().first().isNotEmpty())
        } finally {
            db.close()
        }
    }

    companion object {
        /** Exact v1 DDL (shared with MigrationTest). */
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

        /** Exact v2 DDL (v1 + Wave 2 ALTERs, as Room validates after MIGRATION_1_2). */
        private val V2_DDL = listOf(
            "CREATE TABLE IF NOT EXISTS `shows` (`mediaId` INTEGER NOT NULL, `title` TEXT NOT NULL, `coverUrl` TEXT, `coverColor` INTEGER, `format` TEXT, `episodes` INTEGER, `updatedAt` INTEGER NOT NULL, `seasonYear` INTEGER, PRIMARY KEY(`mediaId`))",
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
