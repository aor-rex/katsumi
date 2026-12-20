package dev.katsumi.data.anilist

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AniListClientTest {
    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")

    private fun client(
        headers: io.ktor.http.Headers = jsonHeaders,
        throttle: Throttle = Throttle(limit = 90, windowMs = 60_000L),
        onRequest: (body: String) -> Pair<String, HttpStatusCode> = { "" to HttpStatusCode.OK },
    ): AniListClient {
        val engine = MockEngine { request ->
            val body = (request.body as? TextContent)?.text ?: ""
            val (text, status) = onRequest(body)
            respond(content = text, status = status, headers = headers)
        }
        val http = HttpClient(engine) { expectSuccess = false }
        return AniListClient(
            http = http,
            throttle = throttle,
        )
    }

    @Test
    fun parsesSearchResultsAndSendsVariables() = runTest {
        var sent = ""
        val client = client { body ->
            sent = body
            """{"data":{"Page":{"media":[
                {"id":154587,"title":{"romaji":"Sousou no Frieren","english":"Frieren: Beyond Journey's End"},
                 "format":"TV","episodes":28,"coverImage":{"large":"https://img/1.jpg","color":"#a1b2c3"}}
            ]}}}""" to HttpStatusCode.OK
        }
        val result = client.search("Frieren")
        assertTrue(result is ApiResult.Success)
        val media = (result as ApiResult.Success).value.single()
        assertEquals(154587L, media.id)
        assertEquals("Sousou no Frieren", media.title.romaji)
        assertEquals("Frieren: Beyond Journey's End", media.title.english)
        assertEquals(28, media.episodes)
        assertEquals("https://img/1.jpg", media.coverImage?.large)
        assertEquals(0xFFA1B2C3L, media.coverImage?.colorLong())
        assertTrue(sent.contains("\"search\":\"Frieren\""))
        assertTrue(sent.contains("graphql.anilist.co").not())
    }

    @Test
    fun maps429ToRateLimitedWithRetryAfter() = runTest {
        val headers = headersOf(
            HttpHeaders.ContentType to listOf("application/json"),
            "Retry-After" to listOf("42"),
        )
        val client = client(headers) { "{}" to HttpStatusCode.TooManyRequests }
        val result = client.search("Frieren")
        assertTrue(result is ApiResult.Failure)
        val error = (result as ApiResult.Failure).error
        assertTrue(error is AniListError.RateLimited)
        assertEquals(42L, (error as AniListError.RateLimited).retryAfterSeconds)
    }

    @Test
    fun maps500ToHttpError() = runTest {
        val client = client { "upstream boom" to HttpStatusCode.InternalServerError }
        val error = (client.search("Frieren") as ApiResult.Failure).error
        assertTrue(error is AniListError.Http)
        assertEquals(500, (error as AniListError.Http).code)
    }

    @Test
    fun mapsGraphQlErrors() = runTest {
        val client = client {
            """{"data":null,"errors":[{"message":"Validation error"}]}""" to HttpStatusCode.OK
        }
        val error = (client.search("Frieren") as ApiResult.Failure).error
        assertTrue(error is AniListError.GraphQl)
        assertEquals(listOf("Validation error"), (error as AniListError.GraphQl).messages)
    }

    @Test
    fun bodyReadFailureMapsToNetworkError() = runTest {
        val engine = MockEngine {
            val channel = ByteChannel(autoFlush = true)
            channel.cancel(IOException("connection reset"))
            respond(content = channel, status = HttpStatusCode.OK, headers = jsonHeaders)
        }
        val client = AniListClient(
            http = HttpClient(engine) { expectSuccess = false },
            throttle = Throttle(limit = 90, windowMs = 60_000L),
        )
        val result = client.search("Frieren")
        assertTrue(result is ApiResult.Failure)
        val error = (result as ApiResult.Failure).error
        assertTrue(error is AniListError.Network)
        assertEquals("connection reset", (error as AniListError.Network).message)
    }

    @Test
    fun mapsMalformedBodyToParseError() = runTest {
        val client = client { "<html>not json</html>" to HttpStatusCode.OK }
        val error = (client.search("Frieren") as ApiResult.Failure).error
        assertTrue(error is AniListError.Parse)
    }

    @Test
    fun emptyPageIsSuccessWithEmptyList() = runTest {
        val client = client { """{"data":{"Page":{"media":[]}}}""" to HttpStatusCode.OK }
        val result = client.search("nothing")
        assertTrue(result is ApiResult.Success)
        assertTrue((result as ApiResult.Success).value.isEmpty())
    }

    @Test
    fun B5_errorResponsesStillCountAgainstTheThrottleBudget() = runTest {
        val throttle = Throttle(
            limit = 2,
            windowMs = 60_000L,
            clock = { testScheduler.currentTime },
            sleeper = { delay(it) },
        )
        val client = client(throttle = throttle) { "upstream boom" to HttpStatusCode.InternalServerError }

        val first = client.search("one")
        val second = client.search("two")
        assertEquals(0L, testScheduler.currentTime)
        val third = client.search("three")
        // Two failed requests consumed the whole window; #3 waited 60s of virtual time.
        assertEquals(60_000L, testScheduler.currentTime)

        listOf(first, second, third).forEach { result ->
            assertTrue(result is ApiResult.Failure)
            assertEquals(500, ((result as ApiResult.Failure).error as AniListError.Http).code)
        }
    }
}
