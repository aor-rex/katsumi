package dev.katsumi.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Episode metadata (title, banner, synopsis) survives the bare episode writes
 * done by scan imports, list seeds and override picks, and is still
 * overwritable by a real value. In-memory Room under Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class EpisodeMetaPreserveTest {
    private lateinit var db: KatsumiDatabase
    private lateinit var dao: LibraryDao

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, KatsumiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.libraryDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun bareUpsertKeepsExistingMetadata() = runBlocking {
        dao.upsertShow(ShowEntity(mediaId = 1L, title = "Frieren"))
        dao.upsertEpisodes(
            listOf(EpisodeEntity(1L, 5, title = "Episode 5 - Exam", bannerUrl = "b", synopsis = "s")),
        )

        dao.upsertEpisodesPreservingMeta(listOf(EpisodeEntity(1L, 5)))

        val row = dao.episodesFor(1L).single()
        assertEquals("Episode 5 - Exam", row.title)
        assertEquals("b", row.bannerUrl)
        assertEquals("s", row.synopsis)
    }

    @Test
    fun newValuesStillOverwrite() = runBlocking {
        dao.upsertShow(ShowEntity(mediaId = 1L, title = "Frieren"))
        dao.upsertEpisodes(listOf(EpisodeEntity(1L, 5, title = "old", bannerUrl = "old-b", synopsis = "old-s")))

        dao.upsertEpisodesPreservingMeta(
            listOf(EpisodeEntity(1L, 5, title = "new", bannerUrl = "new-b", synopsis = "new-s")),
        )

        val row = dao.episodesFor(1L).single()
        assertEquals("new", row.title)
        assertEquals("new-b", row.bannerUrl)
        assertEquals("new-s", row.synopsis)
    }

    @Test
    fun newEpisodeIsInsertedAsIs() = runBlocking {
        dao.upsertShow(ShowEntity(mediaId = 1L, title = "Frieren"))
        dao.upsertEpisodesPreservingMeta(listOf(EpisodeEntity(1L, 3, title = "t")))
        assertEquals("t", dao.episodesFor(1L).single().title)
    }
}
