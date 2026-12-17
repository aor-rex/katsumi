package dev.katsumi.data.anilist

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rows B1-B5 of shared/katsumi-m3-qa/wave-gates.md. Virtual time only. */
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
    fun B1_allows90RequestsInWindowWithoutWaiting() = runTest {
        val t = FakeTime()
        val throttle = Throttle(limit = 90, windowMs = 60_000L, clock = t.clock, sleeper = t.sleeper)
        repeat(90) { throttle.acquire() }
        assertTrue(t.sleeps.isEmpty())
        assertEquals(0L, t.now)
    }

    @Test
    fun B2_request91WaitsForTheWindow() = runTest {
        val t = FakeTime()
        val throttle = Throttle(limit = 90, windowMs = 60_000L, clock = t.clock, sleeper = t.sleeper)
        repeat(90) { throttle.acquire() }
        assertTrue(t.sleeps.isEmpty())
        throttle.acquire()
        assertEquals(listOf(60_000L), t.sleeps)
        assertEquals(60_000L, t.now)
    }

    @Test
    fun B2_smallLimitWindowSlidesWithVirtualTime() = runTest {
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
    fun B3_270RequestsTakeAtLeastTwoMinutesAndNeverExceed90PerWindow() = runTest {
        val t = FakeTime()
        val throttle = Throttle(limit = 90, windowMs = 60_000L, clock = t.clock, sleeper = t.sleeper)
        val stamps = mutableListOf<Long>()
        repeat(270) {
            throttle.acquire()
            stamps += t.now
        }
        assertTrue("elapsed=${t.now}", t.now >= 120_000L)
        assertEquals(120_000L, t.now)
        assertEquals(120_000L, t.sleeps.sum())
        for (i in 0..stamps.size - 91) {
            assertTrue(
                "window at $i: ${stamps[i]}..${stamps[i + 90]}",
                stamps[i + 90] - stamps[i] >= 60_000L,
            )
        }
    }

    @Test
    fun B3_sustainedThousandRequestsRespectCeiling() = runTest {
        val t = FakeTime()
        val throttle = Throttle(limit = 90, windowMs = 60_000L, clock = t.clock, sleeper = t.sleeper)
        repeat(1000) { throttle.acquire() }
        // 90 at t=0, next 90 at t=60s, ... request 991 starts the 12th batch at t=660s.
        assertEquals(660_000L, t.now)
        assertEquals(660_000L, t.sleeps.sum())
    }

    @Test
    fun B4_parallelCallersRespectCapAndAllComplete() = runTest {
        val throttle = Throttle(
            limit = 90,
            windowMs = 60_000L,
            clock = { testScheduler.currentTime },
            sleeper = { delay(it) },
        )
        val doneAt = mutableListOf<Long>()
        val jobs = (1..200).map {
            launch {
                throttle.acquire()
                doneAt += testScheduler.currentTime
            }
        }
        jobs.joinAll()
        assertEquals(200, doneAt.size)
        val sorted = doneAt.sorted()
        for (i in 0..sorted.size - 91) {
            assertTrue(
                "window at $i: ${sorted[i]}..${sorted[i + 90]}",
                sorted[i + 90] - sorted[i] >= 60_000L,
            )
        }
        // 90 at t=0, 90 at t=60s, 20 at t=120s -> all finished by 120s virtual.
        assertEquals(120_000L, sorted.last())
    }

    @Test
    fun B5_cancellationDoesNotWedgeTheLimiter() = runTest {
        val throttle = Throttle(
            limit = 1,
            windowMs = 60_000L,
            clock = { testScheduler.currentTime },
            sleeper = { delay(it) },
        )
        throttle.acquire() // slot taken at t=0
        val waiter = launch { throttle.acquire() }
        runCurrent()
        assertTrue(waiter.isActive)
        waiter.cancelAndJoin()

        val next = async {
            throttle.acquire()
            testScheduler.currentTime
        }
        advanceUntilIdle()
        // Cancelled waiter did not record a stamp and did not wedge the window:
        // the next caller waits only for the original slot.
        assertEquals(60_000L, next.await())
    }
}
