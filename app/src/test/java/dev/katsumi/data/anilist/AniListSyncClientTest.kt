package dev.katsumi.data.anilist

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wave 4 authenticated GraphQL operations (viewer / list pull / SaveMediaListEntry). */
class AniListSyncClientTest {
    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")

    private class Sent(
        val body: String,
        val authorization: String?,
    )

    private fun api(
        throttle: Throttle = Throttle(limit = 90, windowMs = 60_000L),
        reply: (Sent) -> Pair<String, HttpStatusCode>,
    ): Pair<AniListClient, MutableList<Sent>> {
        val sent = mutableListOf<Sent>()
        val engine = MockEngine { request ->
            val body = (request.body as? TextContent)?.text ?: ""
            val record = Sent(body, request.headers[HttpHeaders.Authorization])
            sent += record
            val (text, status) = reply(record)
            respond(text, status, jsonHeaders)
        }
        val http = HttpClient(engine) { expectSuccess = false }
        return AniListClient(http = http, throttle = throttle) to sent
    }

    @Test
    fun W4A1_viewerSendsBearerTokenAndParsesUser() = runTest {
        val (client, sent) = api { """{"data":{"Viewer":{"id":42,"name":"rex"}}}""" to HttpStatusCode.OK }
        val result = client.viewer("tok123")
        assertTrue(result is ApiResult.Success)
        val viewer = (result as ApiResult.Success).value
        assertEquals(42L, viewer.id)
        assertEquals("rex", viewer.name)
        assertEquals("Bearer tok123", sent.single().authorization)
        assertTrue(sent.single().body.contains("Viewer"))
    }

    @Test
    fun W4A2_mediaListParsesEntriesAcrossGroups() = runTest {
        val payload = """{"data":{"MediaListCollection":{"lists":[
            {"entries":[{"mediaId":154587,"status":"CURRENT","progress":12,"media":{"id":154587,"title":{"romaji":"Sousou no Frieren"},"format":"TV","episodes":28,"seasonYear":2023,"coverImage":{"large":"https://img/1.jpg","color":"#112233"}}}]},
            {"entries":[{"mediaId":47,"status":"COMPLETED","progress":1,"media":{"id":47,"title":{"english":"A Silent Voice"},"format":"MOVIE","episodes":1}}]}
        ]}}}"""
        val (client, sent) = api { payload to HttpStatusCode.OK }
        val result = client.mediaList(userId = 42L, token = "tok")
        assertTrue(result is ApiResult.Success)
        val entries = (result as ApiResult.Success).value
        assertEquals(2, entries.size)
        assertEquals(154587L, entries[0].mediaId)
        assertEquals(12, entries[0].progress)
        assertEquals(28, entries[0].media?.episodes)
        assertEquals("A Silent Voice", entries[1].media?.title?.preferred())
        assertEquals("Bearer tok", sent.single().authorization)
        assertTrue(sent.single().body.contains("\"userId\":42"))
    }

    @Test
    fun W4A3_saveEntrySendsVariablesAndMapsErrors() = runTest {
        val (client, sent) = api { """{"data":{"SaveMediaListEntry":{"id":1,"progress":5,"status":"CURRENT"}}}""" to HttpStatusCode.OK }
        val ok = client.saveEntry("tok", mediaId = 154587L, progress = 5, status = "CURRENT")
        assertTrue(ok is ApiResult.Success)
        val body = sent.single().body
        assertTrue(body.contains("SaveMediaListEntry"))
        assertTrue(body.contains("\"mediaId\":154587"))
        assertTrue(body.contains("\"progress\":5"))
        assertTrue(body.contains("\"status\":\"CURRENT\""))
        assertEquals("Bearer tok", sent.single().authorization)

        val (unauthorized, _) = api { "unauthorized" to HttpStatusCode.Unauthorized }
        val err = (unauthorized.saveEntry("bad", 1, 1, "CURRENT") as ApiResult.Failure).error
        assertTrue(err is AniListError.Http && err.code == 401)

        val (gql, _) = api { """{"data":null,"errors":[{"message":"Invalid token"}]}""" to HttpStatusCode.OK }
        val gqlErr = (gql.saveEntry("bad", 1, 1, "CURRENT") as ApiResult.Failure).error
        assertEquals(listOf("Invalid token"), (gqlErr as AniListError.GraphQl).messages)
    }

    @Test
    fun W4A4_saveEntryRespectsTheThrottle() = runTest {
        val throttle = Throttle(
            limit = 1,
            windowMs = 60_000L,
            clock = { testScheduler.currentTime },
            sleeper = { delay(it) },
        )
        val (client, _) = api(throttle = throttle) {
            """{"data":{"SaveMediaListEntry":{"id":1,"progress":1,"status":"CURRENT"}}}""" to HttpStatusCode.OK
        }
        client.saveEntry("t", 1, 1, "CURRENT")
        assertEquals(0L, testScheduler.currentTime)
        client.saveEntry("t", 2, 1, "CURRENT")
        assertEquals(60_000L, testScheduler.currentTime)
    }
}
