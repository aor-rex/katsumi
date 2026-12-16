package dev.katsumi.data.anilist

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThrottleTest {
    private class FakeTime {
        var now: Long = 0L
        val sleeps = mutableListOf<Long>()
        val clock: () -> Long = { now }
        val sleeper: suspend (Long) -> Unit = { ms ->
            sleeps += ms
            now += ms
        }
    }

    @Test
    fun allowsNinetyRequestsInWindowWithoutWaiting() = runTest {
        val t = FakeTime()
        val throttle = Throttle(limit = 90, windowMs = 60_000L, clock = t.clock, sleeper = t.sleeper)
        repeat(90) { throttle.acquire() }
        assertTrue(t.sleeps.isEmpty())
        assertEquals(0L, t.now)
    }

    @Test
    fun request91WaitsForTheWindow() = runTest {
        val t = FakeTime()
        val throttle = Throttle(limit = 3, windowMs = 60_000L, clock = t.clock, sleeper = t.sleeper)
        repeat(3) { throttle.acquire() }
        assertTrue(t.sleeps.isEmpty())
        throttle.acquire()
        assertEquals(listOf(60_000L), t.sleeps)
        assertEquals(60_000L, t.now)
    }

    @Test
    fun windowSlidesWithTime() = runTest {
        val t = FakeTime()
        val throttle = Throttle(limit = 2, windowMs = 60_000L, clock = t.clock, sleeper = t.sleeper)
        throttle.acquire()
        throttle.acquire()
        t.now = 30_000L
        throttle.acquire()
        assertEquals(listOf(30_000L), t.sleeps)
        assertEquals(60_000L, t.now)
    }

    @Test
    fun thousandRequestsRespectNinetyPerMinuteCeiling() = runTest {
        val t = FakeTime()
        val throttle = Throttle(limit = 90, windowMs = 60_000L, clock = t.clock, sleeper = t.sleeper)
        repeat(1000) { throttle.acquire() }
        // 90 at t=0, next 90 at t=60s, ... request 991 starts the 12th batch at t=660s.
        assertEquals(660_000L, t.now)
        assertEquals(660_000L, t.sleeps.sum())
    }
}
