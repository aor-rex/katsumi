package dev.katsumi.data.kitsu

import dev.katsumi.data.anilist.Throttle
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kitsu episode-synopsis source on a mocked engine: number mapping,
 * pagination, best-title pick and silent failure. No network.
 */
class KitsuClientTest {
    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")

    private val requests = mutableListOf<String>()

    private fun client(handler: (url: String) -> Pair<String, HttpStatusCode>): KitsuClient {
        val engine = MockEngine { request ->
            val url = request.url.toString()
            requests += url
            val (text, status) = handler(url)
            respond(content = text, status = status, headers = jsonHeaders)
        }
        return KitsuClient(
            http = HttpClient(engine) { expectSuccess = false },
            throttle = Throttle(limit = 60, windowMs = 60_000L, sleeper = {}),
        )
    }

    private val searchHit =
        """{"data":[{"id":"46474","attributes":{"canonicalTitle":"Sousou no Frieren",
           "titles":{"en_jp":"Sousou no Frieren","en":"Frieren: Beyond Journey's End"}}}]}"""

    private fun episodesPage(vararg entries: Pair<Int, String?>, next: String? = null): String {
        fun entry(n: Int, s: String?): String =
            "{\"attributes\":{\"number\":$n,\"synopsis\":" + (s?.let { "\"$it\"" } ?: "null") + "}}"
        val links = next?.let { "\"$it\"" } ?: "null"
        return "{\"data\":[" + entries.joinToString(",") { (n, s) -> entry(n, s) } +
            "],\"links\":{\"next\":$links}}"
    }

    @Test
    fun mapsEpisodeSynopsesByNumber() = runTest {
        val c = client { url ->
            when {
                url.contains("/episodes") -> episodesPage(1 to "First", 2 to "Second") to HttpStatusCode.OK
                else -> searchHit to HttpStatusCode.OK
            }
        }
        val out = c.synopsesFor("Sousou no Frieren", 28)
        assertEquals(mapOf(1 to "First", 2 to "Second"), out)
    }

    @Test
    fun followsPaginationLinks() = runTest {
        val c = client { url ->
            when {
                url.contains("offset") -> episodesPage(21 to "Later") to HttpStatusCode.OK
                url.contains("/episodes") ->
                    episodesPage(1 to "First", next = "https://kitsu.io/api/edge/anime/46474/episodes?page%5Blimit%5D=20&page%5Boffset%5D=20") to HttpStatusCode.OK
                else -> searchHit to HttpStatusCode.OK
            }
        }
        val out = c.synopsesFor("Sousou no Frieren", 28)
        assertEquals(mapOf(1 to "First", 21 to "Later"), out)
        assertEquals(3, requests.size) // search + 2 episode pages
    }

    @Test
    fun picksTheBestTitleMatch() = runTest {
        val c = client { url ->
            when {
                url.contains("/episodes") -> episodesPage(1 to "One") to HttpStatusCode.OK
                else -> """{"data":[
                    {"id":"1","attributes":{"canonicalTitle":"Unrelated Show"}},
                    {"id":"46474","attributes":{"canonicalTitle":"Sousou no Frieren"}}
                ]}""" to HttpStatusCode.OK
            }
        }
        c.synopsesFor("Sousou no Frieren", 28)
        assertTrue(requests.any { it.contains("/anime/46474/episodes") })
    }

    @Test
    fun noMatchAboveThresholdMakesNoEpisodeCall() = runTest {
        val c = client { """{"data":[{"id":"1","attributes":{"canonicalTitle":"Completely Different"}}]}""" to HttpStatusCode.OK }
        assertTrue(c.synopsesFor("Sousou no Frieren", 28).isEmpty())
        assertEquals(1, requests.size) // search only
    }

    @Test
    fun searchFailureIsSilent() = runTest {
        val c = client { "" to HttpStatusCode.InternalServerError }
        assertTrue(c.synopsesFor("Sousou no Frieren", 28).isEmpty())
    }

    @Test
    fun episodesFailureIsSilent() = runTest {
        val c = client { url ->
            if (url.contains("/episodes")) "" to HttpStatusCode.InternalServerError
            else searchHit to HttpStatusCode.OK
        }
        assertTrue(c.synopsesFor("Sousou no Frieren", 28).isEmpty())
    }

    @Test
    fun blankSynopsisIsSkipped() = runTest {
        val c = client { url ->
            when {
                url.contains("/episodes") -> episodesPage(1 to "  ", 2 to null, 3 to "Real") to HttpStatusCode.OK
                else -> searchHit to HttpStatusCode.OK
            }
        }
        assertEquals(mapOf(3 to "Real"), c.synopsesFor("Sousou no Frieren", 28))
    }

    @Test
    fun blankTitleMakesNoRequest() = runTest {
        val c = client { searchHit to HttpStatusCode.OK }
        assertTrue(c.synopsesFor("   ", 28).isEmpty())
        assertTrue(requests.isEmpty())
    }
}
