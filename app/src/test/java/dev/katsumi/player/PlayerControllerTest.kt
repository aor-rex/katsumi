package dev.katsumi.player

import dev.katsumi.data.playback.EpisodeProgress
import dev.katsumi.data.playback.PlaybackPolicy
import dev.katsumi.data.playback.PlaybackStore
import dev.katsumi.data.db.OutboxEntity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi

/** Recording fake engine: asserts what the controller sends to libmpv. */
private class FakePlayerEngine : PlayerEngine {
    val loaded = mutableListOf<Pair<String, Long>>()
    val seeks = mutableListOf<Long>()
    val speeds = mutableListOf<Double>()
    val volumes = mutableListOf<Float>()
    val brightness = mutableListOf<Float>()
    val subtitles = mutableListOf<String>()
    var plays = 0
    var pauses = 0
    var released = 0

    override fun load(source: String, startPositionMs: Long) {
        loaded += source to startPositionMs
    }

    override fun play() {
        plays++
    }

    override fun pause() {
        pauses++
    }

    override fun seekTo(positionMs: Long) {
        seeks += positionMs
    }

    override fun setSpeed(speed: Double) {
        speeds += speed
    }

    override fun setVolume(level: Float) {
        volumes += level
    }

    override fun setBrightness(level: Float) {
        brightness += level
    }

    override fun addSubtitle(source: String) {
        subtitles += source
    }

    override fun release() {
        released++
    }
}

private class FakePlaybackStore : PlaybackStore {
    val progress = mutableMapOf<Pair<Long, Int>, EpisodeProgress>()
    val outbox = mutableMapOf<Pair<Long, Int>, OutboxEntity>()
    val totals = mutableMapOf<Long, Int>()
    var saves = 0

    override suspend fun getProgress(mediaId: Long, episode: Int): EpisodeProgress? =
        progress[mediaId to episode]

    override suspend fun saveProgress(progress: EpisodeProgress, outbox: OutboxEntity) {
        saves++
        this.progress[progress.mediaId to progress.episode] = progress
        this.outbox[outbox.mediaId to outbox.episode] = outbox
    }

    override suspend fun totalEpisodes(mediaId: Long): Int? = totals[mediaId]
}

/**
 * Wave 3 controller tests (wave-3-4-gate-plan.md): resume read/write per
 * episode, progress -> Room + outbox row, auto-mark watched at 85%
 * (84.9% not watched, 85.0% watched, re-cross no duplicate), resume near-end
 * rule, gestures and speed hold.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerControllerTest {
    private val engine = FakePlayerEngine()
    private val store = FakePlaybackStore()
    private var now = 1_000L

    private fun controller(scope: TestScope) =
        PlayerController(engine = engine, store = store, scope = scope, clock = { now })

    private fun request(episode: Int = 5, mediaId: Long = 154587L) = PlaybackRequest(
        mediaId = mediaId,
        episode = episode,
        source = "fd://42",
        fileUri = "content://com.android.externalstorage.documents/document/primary%3AAnime%2Fep.mkv",
        showTitle = "Frieren",
        episodeTitle = "Episode $episode",
    )

    // ------------------------------------------------------------ resume

    @Test
    fun W3R1_openResumesFromStoredPositionPerEpisode() = runTest {
        store.progress[154587L to 5] = EpisodeProgress(154587L, 5, 120_000L, 1_440_000L, watched = false, updatedAt = 1L)
        store.progress[154587L to 6] = EpisodeProgress(154587L, 6, 300_000L, 1_440_000L, watched = false, updatedAt = 2L)
        val c = controller(this)
        c.open(request(episode = 5))
        advanceUntilIdle()
        assertEquals(listOf("fd://42" to 120_000L), engine.loaded)
        assertEquals(120_000L, c.state.value.positionMs)
        assertEquals(1, engine.plays)

        val c6 = controller(this)
        c6.open(request(episode = 6))
        advanceUntilIdle()
        assertEquals(300_000L, engine.loaded.last().second)
    }

    @Test
    fun W3R2_openRestartsWhenWatchedOrNearTheEnd() = runTest {
        // watched -> restart at 0
        store.progress[154587L to 5] = EpisodeProgress(154587L, 5, 1_300_000L, 1_440_000L, watched = true, updatedAt = 1L)
        val c = controller(this)
        c.open(request(episode = 5))
        advanceUntilIdle()
        assertEquals(0L, engine.loaded.last().second)
        assertTrue(c.state.value.watched)

        // unwatched but stored in the last 5% -> restart at 0
        store.progress[154587L to 6] = EpisodeProgress(154587L, 6, 1_400_000L, 1_440_000L, watched = false, updatedAt = 2L)
        val c6 = controller(this)
        c6.open(request(episode = 6))
        advanceUntilIdle()
        assertEquals(0L, engine.loaded.last().second)

        // just before 95% resumes normally
        store.progress[154587L to 7] = EpisodeProgress(154587L, 7, 1_300_000L, 1_440_000L, watched = false, updatedAt = 3L)
        val c7 = controller(this)
        c7.open(request(episode = 7))
        advanceUntilIdle()
        assertEquals(1_300_000L, engine.loaded.last().second)
    }

    // ------------------------------------------------- progress + outbox

    @Test
    fun W3P1_tickWritesProgressAndOutboxRow() = runTest {
        store.totals[154587L] = 12
        val c = controller(this)
        c.open(request(episode = 5))
        advanceUntilIdle()
        now += 5_000L // past the 5 s write throttle
        c.tick(600_000L, 1_440_000L)
        advanceUntilIdle()
        val p = store.progress[154587L to 5]!!
        assertEquals(600_000L, p.positionMs)
        assertEquals(1_440_000L, p.durationMs)
        assertFalse(p.watched)
        val o = store.outbox[154587L to 5]!!
        assertEquals("CURRENT", o.status)
        assertEquals(4, o.progress) // in progress in episode 5 = 4 completed episodes
        assertEquals(5, o.episode)
    }

    @Test
    fun W3P2_autoMarkWatchedBoundaryExactlyAt85Percent() = runTest {
        store.totals[154587L] = 12
        val c = controller(this)
        c.open(request(episode = 5))
        advanceUntilIdle()

        // 84.9% -> not watched
        now += 5_000L
        c.tick(1_222_560L, 1_440_000L) // 0.849 * 1_440_000
        advanceUntilIdle()
        assertFalse(c.state.value.watched)
        assertFalse(store.progress[154587L to 5]!!.watched)
        assertEquals("CURRENT", store.outbox[154587L to 5]!!.status)
        assertEquals(4, store.outbox[154587L to 5]!!.progress)

        // 85.0% -> watched immediately, outbox progress = episode number
        now += 500L
        c.tick(1_224_000L, 1_440_000L) // exactly 0.85 * 1_440_000
        advanceUntilIdle()
        assertTrue(c.state.value.watched)
        assertTrue(store.progress[154587L to 5]!!.watched)
        assertEquals(5, store.outbox[154587L to 5]!!.progress)
        assertEquals(1, store.outbox.size)

        // re-cross / later ticks: still one outbox row, watched stays true, no duplicate
        val savesAfterWatch = store.saves
        c.tick(1_300_000L, 1_440_000L)
        c.tick(1_350_000L, 1_440_000L)
        advanceUntilIdle()
        assertTrue(c.state.value.watched)
        assertEquals(1, store.outbox.size)
        assertEquals(1, store.outbox.keys.count { it == 154587L to 5 })
        assertEquals(5, store.outbox[154587L to 5]!!.progress)
        assertEquals(savesAfterWatch, store.saves) // no re-write from watched ticks within interval
    }

    @Test
    fun W3P3_tickWritesAreThrottledToTheWriteInterval() = runTest {
        val c = controller(this)
        c.open(request(episode = 5))
        advanceUntilIdle()
        val savesAfterOpen = store.saves

        now += 1_000L
        c.tick(10_000L, 1_440_000L)
        advanceUntilIdle()
        assertEquals(savesAfterOpen, store.saves) // 1 s < 5 s

        now += 4_000L // total 5 s since open
        c.tick(20_000L, 1_440_000L)
        advanceUntilIdle()
        assertEquals(savesAfterOpen + 1, store.saves)
        assertEquals(20_000L, store.progress[154587L to 5]!!.positionMs)

        now += 1_000L
        c.tick(30_000L, 1_440_000L)
        advanceUntilIdle()
        assertEquals(savesAfterOpen + 1, store.saves)
    }

    @Test
    fun W3P4_watchedLastEpisodeWritesCompletedStatus() = runTest {
        store.totals[154587L] = 12
        val c = controller(this)
        c.open(request(episode = 12))
        advanceUntilIdle()
        c.tick(1_300_000L, 1_440_000L)
        advanceUntilIdle()
        val o = store.outbox[154587L to 12]!!
        assertEquals("COMPLETED", o.status)
        assertEquals(12, o.progress)
    }

    @Test
    fun W3P5_tickClampsAndEngineEndMarksWatchedAtDuration() = runTest {
        store.totals[154587L] = 12
        val c = controller(this)
        c.open(request(episode = 5))
        advanceUntilIdle()
        c.tick(2_000_000L, 1_440_000L)
        advanceUntilIdle()
        assertEquals(1_440_000L, c.state.value.positionMs)

        val c2 = controller(this)
        c2.open(request(episode = 6))
        advanceUntilIdle()
        c2.tick(1_430_000L, 1_440_000L)
        advanceUntilIdle()
        c2.onEngineEnded()
        advanceUntilIdle()
        assertTrue(c2.state.value.ended)
        assertFalse(c2.state.value.playing)
        assertTrue(c2.state.value.watched)
        assertTrue(store.progress[154587L to 6]!!.watched)
        assertEquals("CURRENT", store.outbox[154587L to 6]!!.status) // not the last episode
    }

    // ----------------------------------------------------------- gestures

    @Test
    fun W3G1_doubleTapZonesJumpTenSecondsAndClamp() = runTest {
        assertEquals(-10_000L, PlayerGestures.doubleTapDelta(0.1f))
        assertEquals(10_000L, PlayerGestures.doubleTapDelta(0.9f))
        assertEquals(0L, PlayerGestures.doubleTapDelta(0.5f))
        assertEquals(TapZone.MIDDLE, PlayerGestures.zone(1f / 3f))
        assertEquals(TapZone.RIGHT, PlayerGestures.zone(2f / 3f + 0.01f))
        assertEquals(0L, PlayerGestures.clampSeek(-5_000L, 600_000L))
        assertEquals(600_000L, PlayerGestures.clampSeek(700_000L, 600_000L))
        assertEquals(12_000L, PlayerGestures.clampSeek(12_000L, 600_000L))

        val c = controller(this)
        c.open(request(episode = 5))
        advanceUntilIdle()
        c.tick(5_000L, 600_000L)
        c.onDoubleTap(0.1f) // -10 s clamped at 0
        advanceUntilIdle()
        assertEquals(0L, c.state.value.positionMs)
        assertEquals(0L, engine.seeks.last())

        c.tick(595_000L, 600_000L)
        c.onDoubleTap(0.9f) // +10 s clamped at duration
        advanceUntilIdle()
        assertEquals(600_000L, c.state.value.positionMs)
        assertEquals(600_000L, engine.seeks.last())

        val seeksBefore = engine.seeks.size
        c.onDoubleTap(0.5f) // middle zone does nothing
        advanceUntilIdle()
        assertEquals(seeksBefore, engine.seeks.size)
    }

    @Test
    fun W3G2_holdFor2xSetsSpeedAndReleaseRestoresPriorSpeed() = runTest {
        val c = controller(this)
        c.open(request(episode = 5))
        advanceUntilIdle()
        c.onHoldStart()
        assertTrue(c.state.value.holdSpeedActive)
        assertEquals(2.0, c.state.value.speed, 0.0)
        assertEquals(2.0, engine.speeds.last(), 0.0)
        c.onHoldEnd()
        assertFalse(c.state.value.holdSpeedActive)
        assertEquals(1.0, c.state.value.speed, 0.0)
        assertEquals(1.0, engine.speeds.last(), 0.0)
    }

    @Test
    fun W3G3_holdStateResetsOnRelease() = runTest {
        val c = controller(this)
        c.open(request(episode = 5))
        advanceUntilIdle()
        c.onHoldStart()
        c.release()
        assertFalse(c.state.value.holdSpeedActive)
        assertEquals(1.0, c.state.value.speed, 0.0)
        assertEquals(1, engine.released)
    }

    @Test
    fun W3G8_seekStepSettingChangesTheDoubleTapJump() = runTest {
        val c = PlayerController(engine = engine, store = store, scope = this, clock = { now }, seekStepMs = 30_000L)
        c.open(request(episode = 5))
        advanceUntilIdle()
        c.seekTo(60_000L)

        c.onDoubleTap(0.9f) // right third: forward by the configured step

        assertEquals(90_000L, c.state.value.positionMs)
    }

    @Test
    fun W3G9_holdFor2xCanBeDisabled() = runTest {
        val c = PlayerController(engine = engine, store = store, scope = this, clock = { now }, holdFor2xEnabled = false)
        c.open(request(episode = 5))
        advanceUntilIdle()

        c.onHoldStart()

        assertFalse(c.state.value.holdSpeedActive)
        assertEquals(1.0, c.state.value.speed, 0.0)
        assertTrue(engine.speeds.none { it == 2.0 })
    }

    @Test
    fun W3G7_gestureHudReportsVolumeAndBrightness() = runTest {
        val c = controller(this)
        c.swipeVertical(0.8f, -0.5f) // right half: volume
        assertEquals("Volume 50%", c.state.value.gestureHud)
        assertEquals(1, c.state.value.gestureSeq)
        c.swipeVertical(0.2f, -0.5f) // left half: brightness
        assertEquals("Brightness 50%", c.state.value.gestureHud)
        assertEquals(2, c.state.value.gestureSeq)
    }

    @Test
    fun W3G4_swipeBrightnessVolumeClampedAndRoutedByScreenHalf() = runTest {
        val c = controller(this)
        c.open(request(episode = 5))
        advanceUntilIdle()
        assertEquals(SwipeSide.BRIGHTNESS, PlayerGestures.swipeSide(0.2f))
        assertEquals(SwipeSide.VOLUME, PlayerGestures.swipeSide(0.8f))

        c.swipeVertical(0.2f, -0.4f) // left half -> brightness 1.0 - 0.4
        assertEquals(0.6f, c.state.value.brightness, 0.001f)
        assertEquals(0.6f, engine.brightness.last(), 0.001f)
        c.swipeVertical(0.2f, -0.9f) // clamp at 0
        assertEquals(0f, c.state.value.brightness, 0.001f)
        c.swipeVertical(0.2f, 5f) // clamp at 1
        assertEquals(1f, c.state.value.brightness, 0.001f)

        c.swipeVertical(0.8f, -0.5f) // right half -> volume 0.5
        assertEquals(0.5f, c.state.value.volume, 0.001f)
        assertEquals(0.5f, engine.volumes.last(), 0.001f)
        c.swipeVertical(0.8f, -2f) // clamp at 0
        assertEquals(0f, c.state.value.volume, 0.001f)
        c.swipeVertical(0.8f, 2f) // clamp at 1
        assertEquals(1f, c.state.value.volume, 0.001f)
    }

    @Test
    fun W3G6_hideControlsDismissesTheOverlay() = runTest {
        // Same state machine the 3 s auto-hide uses.
        val c = controller(this)
        assertTrue(c.state.value.controlsVisible)
        c.hideControls()
        assertFalse(c.state.value.controlsVisible)
    }

    @Test
    fun W3G5_tapTogglesControls() = runTest {
        val c = controller(this)
        c.open(request(episode = 5))
        advanceUntilIdle()
        assertTrue(c.state.value.controlsVisible)
        c.onTap()
        assertFalse(c.state.value.controlsVisible)
        c.onTap()
        assertTrue(c.state.value.controlsVisible)
    }

    // ---------------------------------------------- lifecycle + subtitles

    @Test
    fun W3B1_backgroundPausesAndPersistsImmediately() = runTest {
        val c = controller(this)
        c.open(request(episode = 5))
        advanceUntilIdle()
        c.tick(100_000L, 1_440_000L)
        advanceUntilIdle()
        val saves = store.saves
        now += 10L // below the write interval: background must still write
        c.onBackground()
        assertFalse(c.state.value.playing)
        assertEquals(1, engine.pauses)
        assertEquals(saves + 1, store.saves)
        assertEquals(100_000L, store.progress[154587L to 5]!!.positionMs)
    }

    @Test
    fun W3B2_pauseToggleAndEndedReplay() = runTest {
        val c = controller(this)
        c.open(request(episode = 5))
        advanceUntilIdle()
        c.togglePlayPause()
        advanceUntilIdle()
        assertFalse(c.state.value.playing)
        assertEquals(1, engine.pauses)
        c.togglePlayPause()
        advanceUntilIdle()
        assertTrue(c.state.value.playing)
        assertEquals(2, engine.plays)

        c.tick(600_000L, 600_000L)
        c.onEngineEnded()
        advanceUntilIdle()
        assertTrue(c.state.value.ended)
        c.togglePlayPause()
        advanceUntilIdle()
        assertTrue(c.state.value.playing)
        assertFalse(c.state.value.ended)
        assertEquals(0L, engine.seeks.last())
    }

    @Test
    fun W3B3_seekByClampsToZeroAndDuration() = runTest {
        val c = controller(this)
        c.open(request(episode = 5))
        advanceUntilIdle()
        c.tick(50_000L, 600_000L)
        c.seekBy(-10_000L)
        advanceUntilIdle()
        assertEquals(40_000L, c.state.value.positionMs)
        c.seekBy(-100_000L)
        advanceUntilIdle()
        assertEquals(0L, c.state.value.positionMs)
        c.seekBy(10_000_000L)
        advanceUntilIdle()
        assertEquals(600_000L, c.state.value.positionMs)
        assertEquals(600_000L, engine.seeks.last())
    }

    @Test
    fun W3S1_externalSubtitleAddedAndLabelled() = runTest {
        val c = controller(this)
        c.open(request(episode = 5))
        advanceUntilIdle()
        c.addExternalSubtitle("fd://77", "frieren.en.srt")
        assertEquals(listOf("fd://77"), engine.subtitles)
        assertEquals("frieren.en.srt", c.state.value.subtitleLabel)
    }

    @Test
    fun W3S2_progressPolicyBoundaries() {
        assertEquals(false, PlaybackPolicy.isWatched(1_222_560L, 1_440_000L)) // 84.9%
        assertEquals(true, PlaybackPolicy.isWatched(1_224_000L, 1_440_000L)) // 85.0%
        assertEquals(false, PlaybackPolicy.isWatched(100L, 0L)) // unknown duration
        assertEquals(0L, PlaybackPolicy.resumePosition(null))
        assertEquals(0L, PlaybackPolicy.resumePosition(EpisodeProgress(1, 1, 950L, 1000L, watched = false)))
        assertEquals(949L, PlaybackPolicy.resumePosition(EpisodeProgress(1, 1, 949L, 1000L, watched = false)))
    }
}
