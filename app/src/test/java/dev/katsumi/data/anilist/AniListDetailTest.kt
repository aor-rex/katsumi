package dev.katsumi.data.anilist

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 5: AniList detail payload parsing and synopsis clean-up (pure JVM).
 */
class AniListDetailTest {

    @Test
    fun W5A1_cleanSynopsisStripsHtmlEntitiesAndBlankLines() {
        assertEquals(
            "An elf mage travels.\nShe remembers.",
            cleanSynopsis("<p>An elf mage travels.<br>She remembers.</p>"),
        )
        assertEquals("A & B \"quoted\" 'x'", cleanSynopsis("  <i>A</i> &amp; B &quot;quoted&quot; &#039;x&#039;  "))
        assertEquals("line one\nline two", cleanSynopsis("line one<BR/>\n\n  line two"))
        assertNull(cleanSynopsis(null))
        assertNull(cleanSynopsis("   "))
        assertNull(cleanSynopsis("<p></p>"))
    }

    @Test
    fun W5A2_synopsisPreviewShortensLongText() {
        assertEquals("short text", synopsisPreview("short   text"))
        val long = "a".repeat(200)
        val preview = synopsisPreview(long, maxChars = 140)
        assertEquals(141, preview.length) // 140 chars + ellipsis
        assertTrue(preview.endsWith("…"))
    }

    @Test
    fun W5A3_detailModelMainStudioAndScore() {
        val d = AniListMediaDetail(
            id = 154587,
            meanScore = 84,
            studios = AniListStudios(listOf(AniListStudioNode("Madhouse"), AniListStudioNode("Other"))),
        )
        assertEquals("Madhouse", d.mainStudio())
        assertEquals(84, d.score())
        assertNull(AniListMediaDetail(meanScore = 0).score())
        assertNull(AniListMediaDetail(studios = AniListStudios(emptyList())).mainStudio())
        assertNull(AniListMediaDetail().mainStudio())
    }

    @Test
    fun W5A4_clientFetchesMediaDetailAndSendsIdVariable() = runTest {
        var sent = ""
        val engine = MockEngine { request ->
            sent = (request.body as? TextContent)?.text ?: ""
            respond(
                content = """{"data":{"Media":{"id":154587,
                    "description":"<p>An elf mage travels.</p>",
                    "genres":["Adventure","Fantasy"],
                    "meanScore":84,
                    "status":"FINISHED",
                    "episodes":28,
                    "studios":{"nodes":[{"name":"Madhouse"}]}}}}""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val client = AniListClient(
            http = HttpClient(engine) { expectSuccess = false },
            throttle = Throttle(limit = 90, windowMs = 60_000L),
        )

        val result = client.mediaDetail(154587L)

        assertTrue(result is ApiResult.Success)
        val d = (result as ApiResult.Success).value
        assertEquals(154587L, d.id)
        assertEquals("An elf mage travels.", cleanSynopsis(d.description))
        assertEquals(listOf("Adventure", "Fantasy"), d.genres)
        assertEquals(84, d.score())
        assertEquals("FINISHED", d.status)
        assertEquals(28, d.episodes)
        assertEquals("Madhouse", d.mainStudio())
        assertTrue(sent.contains("\"id\":154587"))
        assertTrue(sent.contains("Media(id:"))
        assertTrue(sent.contains("studios(isMain: true)"))
    }

    @Test
    fun W5A5_clientDetailNetworkFailureMapsToNetworkError() = runTest {
        val engine = MockEngine { throw java.io.IOException("offline") }
        val client = AniListClient(
            http = HttpClient(engine) { expectSuccess = false },
            throttle = Throttle(limit = 90, windowMs = 60_000L),
        )
        val result = client.mediaDetail(1L)
        assertTrue(result is ApiResult.Failure)
        assertTrue((result as ApiResult.Failure).error is AniListError.Network)
    }
}
