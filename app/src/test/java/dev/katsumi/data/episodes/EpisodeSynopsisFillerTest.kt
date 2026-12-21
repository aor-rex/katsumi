package dev.katsumi.data.episodes

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.katsumi.data.db.EpisodeEntity
import dev.katsumi.data.db.KatsumiDatabase
import dev.katsumi.data.db.LibraryDao
import dev.katsumi.data.db.ShowEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Fills only missing episode synopses, never overwrites one, and does not call
 * the source when there is nothing to fill. In-memory Room under Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class EpisodeSynopsisFillerTest {
    private lateinit var db: KatsumiDatabase
    private lateinit var dao: LibraryDao

    private class FakeSource(var result: Map<Int, String> = emptyMap()) : EpisodeSynopsisSource {
        var calls = 0
        var lastTitle: String? = null
        var lastTotal: Int? = null
        override suspend fun synopsesFor(title: String, totalEpisodes: Int?): Map<Int, String> {
            calls++
            lastTitle = title
            lastTotal = totalEpisodes
            return result
        }
    }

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

    private suspend fun seedShow(episodes: List<EpisodeEntity>) {
        dao.upsertShow(ShowEntity(mediaId = 154587L, title = "Sousou no Frieren", episodes = 28, updatedAt = 1L))
        dao.upsertEpisodes(episodes)
    }

    @Test
    fun fillsOnlyMissingAndNeverOverwrites() = runBlocking {
        seedShow(
            listOf(
                EpisodeEntity(154587L, 1),
                EpisodeEntity(154587L, 2),
                EpisodeEntity(154587L, 3, synopsis = "kept"),
            ),
        )
        val source = FakeSource(mapOf(1 to "one", 2 to "two", 3 to "new"))
        val written = EpisodeSynopsisFiller(dao, source).fill(154587L)

        assertEquals(2, written)
        val eps = dao.episodesFor(154587L).associateBy { it.number }
        assertEquals("one", eps[1]?.synopsis)
        assertEquals("two", eps[2]?.synopsis)
        assertEquals("kept", eps[3]?.synopsis)
        assertEquals("Sousou no Frieren", source.lastTitle)
        assertEquals(28, source.lastTotal)
    }

    @Test
    fun noSourceCallWhenEveryEpisodeHasASynopsis() = runBlocking {
        seedShow(listOf(EpisodeEntity(154587L, 1, synopsis = "a"), EpisodeEntity(154587L, 2, synopsis = "b")))
        val source = FakeSource(mapOf(1 to "x"))
        assertEquals(0, EpisodeSynopsisFiller(dao, source).fill(154587L))
        assertEquals(0, source.calls)
    }

    @Test
    fun unknownShowDoesNothing() = runBlocking {
        val source = FakeSource(mapOf(1 to "x"))
        assertEquals(0, EpisodeSynopsisFiller(dao, source).fill(999L))
        assertEquals(0, source.calls)
    }

    @Test
    fun emptySourceResultWritesNothing() = runBlocking {
        seedShow(listOf(EpisodeEntity(154587L, 1)))
        val source = FakeSource(emptyMap())
        assertEquals(0, EpisodeSynopsisFiller(dao, source).fill(154587L))
        assertNull(dao.episodesFor(154587L).single().synopsis)
    }
}
