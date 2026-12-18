package dev.katsumi.data.sync

import dev.katsumi.data.anilist.AniListClient
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.anilist.parseHttpDate
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QA follow-up 4: newest-change-wins compares in AniList's server clock. The
 * offset is learned from the HTTP Date header so a wrong device clock cannot
 * make one side always win, and changes within the tolerance are a tie.
 */
class ClockSkewTest {
    @Test
    fun W5K1_parseHttpDateReadsRfc1123AndRejectsGarbage() {
        assertEquals(1_797_542_814_000L, parseHttpDate("Thu, 17 Dec 2026 21:26:54 GMT"))
        assertNull(parseHttpDate(null))
        assertNull(parseHttpDate(""))
        assertNull(parseHttpDate("not a date"))
    }

    @Test
    fun W5K2_offsetMapsDeviceAndServerClockBothWays() {
        val deviceNow = 10_000_000L
        val clock = SyncClock { deviceNow }
        // Device clock is 1 h fast: server time is 1 h behind the device.
        clock.observeServerTime(serverMs = deviceNow - 3_600_000L)
        assertEquals(-3_600_000L, clock.offsetMs)
        assertEquals(6_400_000L, clock.deviceToServer(10_000_000L))
        assertEquals(10_000_000L, clock.serverToDevice(6_400_000L))
    }

    @Test
    fun W5K3_remoteWinsHonoursOffsetAndToleranceBoundary() {
        assertTrue(SyncClock.remoteWins(remoteAtMs = 100_000L, localAtDeviceMs = 50_000L, offsetMs = 0L))
        assertFalse(SyncClock.remoteWins(remoteAtMs = 100_000L, localAtDeviceMs = 100_000L, offsetMs = 0L))
        // Exactly at the 5 s tolerance is a tie; 1 ms beyond wins.
        assertFalse(SyncClock.remoteWins(105_000L, 100_000L, 0L))
        assertTrue(SyncClock.remoteWins(105_001L, 100_000L, 0L))
        // Offset shifts the local timestamp into server time before comparing.
        assertFalse(SyncClock.remoteWins(remoteAtMs = 100_000L, localAtDeviceMs = 10_000L, offsetMs = 100_000L))
        assertTrue(SyncClock.remoteWins(remoteAtMs = 200_000L, localAtDeviceMs = 10_000L, offsetMs = 100_000L))
    }

    @Test
    fun W5K4_clientReportsResponseDateHeaderAsServerTime() = runTest {
        var observed: Long? = null
        val date = "Thu, 17 Dec 2026 21:26:54 GMT"
        val engine = MockEngine {
            respond(
                content = """{"data":{"Viewer":{"id":1,"name":"Rex"}}}""",
                status = HttpStatusCode.OK,
                headers = Headers.build {
                    append(HttpHeaders.ContentType, "application/json")
                    append(HttpHeaders.Date, date)
                },
            )
        }
        val client = AniListClient(
            http = HttpClient(engine),
            endpoint = "https://test.invalid/graphql",
            onServerTime = { observed = it },
        )
        val result = client.viewer("token")
        assertTrue(result is ApiResult.Success)
        assertEquals(1_797_542_814_000L, observed)
    }

    @Test
    fun W5K5_missingDateHeaderLeavesOffsetUntouched() = runTest {
        val clock = SyncClock { 5_000L }
        val engine = MockEngine {
            respond(
                content = """{"data":{"Viewer":{"id":1,"name":"Rex"}}}""",
                status = HttpStatusCode.OK,
                headers = Headers.build { append(HttpHeaders.ContentType, "application/json") },
            )
        }
        val client = AniListClient(
            http = HttpClient(engine),
            endpoint = "https://test.invalid/graphql",
            onServerTime = { clock.observeServerTime(it) },
        )
        assertTrue(client.viewer("token") is ApiResult.Success)
        assertEquals(0L, clock.offsetMs)
    }
}
