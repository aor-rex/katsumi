package dev.katsumi.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.katsumi.data.anilist.AniListCover
import dev.katsumi.data.anilist.AniListListEntry
import dev.katsumi.data.anilist.AniListMedia
import dev.katsumi.data.anilist.AniListTitle
import dev.katsumi.data.db.KatsumiDatabase
import dev.katsumi.data.db.LibraryDao
import dev.katsumi.data.db.ProgressEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Wave 4 first-login list pull (Robolectric SDK 33, in-memory Room):
 * shows + episodes + watched progress seeded from the AniList list, local
 * progress wins, idempotent re-seed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AniListSeederTest {
    private lateinit var db: KatsumiDatabase
    private lateinit var dao: LibraryDao
    private lateinit var seeder: AniListSeeder

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, KatsumiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.libraryDao()
        seeder = AniListSeeder(dao, clock = { 5_000L })
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun entry(
        mediaId: Long,
        title: String,
        progress: Int,
        episodes: Int? = 12,
        format: String = "TV",
        year: Int? = 2023,
    ) = AniListListEntry(
        mediaId = mediaId,
        status = "CURRENT",
        progress = progress,
        media = AniListMedia(
            id = mediaId,
            title = AniListTitle(romaji = title),
            format = format,
            episodes = episodes,
            seasonYear = year,
            coverImage = AniListCover(large = "https://img/$mediaId.jpg", color = "#42275b"),
        ),
    )

    @Test
    fun W4L1_firstLoginSeedsShowsEpisodesAndWatchedProgress() = runBlocking {
        val seeded = seeder.seed(listOf(entry(154587, "Sousou no Frieren", progress = 3, episodes = 12)))
        assertEquals(1, seeded)

        val show = dao.getShow(154587L)!!
        assertEquals("Sousou no Frieren", show.title)
        assertEquals("https://img/154587.jpg", show.coverUrl)
        assertEquals("TV", show.format)
        assertEquals(12, show.episodes)
        assertEquals(2023, show.seasonYear)
        assertEquals(0xFF42275BL, show.coverColor)

        val episodes = dao.episodesFor(154587L)
        assertEquals((1..12).toList(), episodes.map { it.number })
        val progress = dao.progressForMedia(154587L)
        assertEquals(listOf(1, 2, 3), progress.map { it.episode })
        assertTrue(progress.all { it.watched })

        val card = dao.observeShowCards().first().single()
        assertEquals(3, card.watchedEpisodes)
        assertEquals(12, card.anilistEpisodes)
        assertNull(dao.observeContinueRow().first())
    }

    @Test
    fun W4L2_localProgressWinsOverTheListSeed() = runBlocking {
        dao.upsertShow(dev.katsumi.data.db.ShowEntity(mediaId = 154587L, title = "Frieren", updatedAt = 1L))
        dao.upsertProgress(
            ProgressEntity(mediaId = 154587L, episode = 2, positionMs = 50_000L, durationMs = 1_440_000L, watched = false, updatedAt = 1L),
        )
        seeder.seed(listOf(entry(154587, "Frieren", progress = 3, episodes = 12)))

        val ep2 = dao.progressFor(154587L, 2)!!
        assertEquals(50_000L, ep2.positionMs)
        assertEquals(false, ep2.watched)
        assertTrue(dao.progressFor(154587L, 1)!!.watched)
        assertTrue(dao.progressFor(154587L, 3)!!.watched)
        assertEquals(2, dao.progressForMedia(154587L).count { it.watched })
    }

    @Test
    fun W4L3_zeroProgressMovieNullMediaAndDuplicates() = runBlocking {
        val movie = entry(47, "A Silent Voice", progress = 1, episodes = 1, format = "MOVIE")
        val zero = entry(900, "Unstarted Show", progress = 0, episodes = 12)
        val noMedia = AniListListEntry(mediaId = 5, progress = 2, media = null)
        val count = seeder.seed(listOf(movie, zero, noMedia, zero))
        assertEquals(2, count) // duplicate mediaId skipped, null media skipped

        assertTrue(dao.progressFor(47L, 1)!!.watched)
        assertEquals(listOf(1), dao.episodesFor(47L).map { it.number })
        assertNotNull(dao.getShow(900L))
        assertTrue(dao.progressForMedia(900L).isEmpty())
        assertEquals(12, dao.episodesFor(900L).size)
        assertNull(dao.getShow(5L))
    }

    @Test
    fun W4L4_reseedingIsIdempotent() = runBlocking {
        val entries = listOf(entry(154587, "Frieren", progress = 3, episodes = 12))
        seeder.seed(entries)
        seeder.seed(entries)
        assertEquals(1, dao.showCount())
        assertEquals(12, dao.episodesFor(154587L).size)
        assertEquals(3, dao.progressForMedia(154587L).size)
        assertEquals(listOf(1, 2, 3), dao.progressForMedia(154587L).map { it.episode })
    }
}
