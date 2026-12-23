package dev.katsumi.player

import dev.katsumi.data.playback.EpisodeProgress
import dev.katsumi.data.playback.PlaybackPolicy
import dev.katsumi.data.playback.PlaybackStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Player seam: the Android implementation drives libmpv ([MpvEngine]); unit
 * tests inject a recording fake. Sources are what [PlayerSourceResolver]
 * produced: `fd://<n>` (retained content descriptor) or a local file path.
 */
interface PlayerEngine {
    fun load(source: String, startPositionMs: Long)
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun setSpeed(speed: Double)
    fun setVolume(volume: Float)
    fun setBrightness(brightness: Float)
    fun addSubtitle(source: String)
    fun release()
}

/** What the library / continue screens hand to the player. */
data class PlaybackRequest(
    val mediaId: Long,
    val episode: Int,
    val source: String,
    val fileUri: String,
    val showTitle: String,
    val episodeTitle: String? = null,
)

data class PlaybackState(
    val mediaId: Long? = null,
    val episode: Int = 1,
    val fileUri: String? = null,
    val showTitle: String = "",
    val episodeTitle: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playing: Boolean = false,
    val ended: Boolean = false,
    val controlsVisible: Boolean = true,
    val speed: Double = 1.0,
    val holdSpeedActive: Boolean = false,
    val brightness: Float = 1f,
    val volume: Float = 1f,
    val watched: Boolean = false,
    val subtitleLabel: String? = null,
    /** Transient HUD text for a gesture ("Volume 60%"), null when idle. */
    val gestureHud: String? = null,
    /** Increments on every gesture so the UI can show the HUD briefly. */
    val gestureSeq: Int = 0,
) {
    val progressFraction: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

enum class TapZone { LEFT, MIDDLE, RIGHT }
enum class SwipeSide { BRIGHTNESS, VOLUME }

/** Pure gesture math behind the player overlay (unit-tested). */
object PlayerGestures {
    const val DOUBLE_TAP_JUMP_MS = 10_000L
    const val HOLD_SPEED = 2.0
    const val LEFT_THIRD = 1f / 3f
    const val RIGHT_THIRD = 2f / 3f

    /** xFraction is the tap x position across the player width (0..1). */
    fun zone(xFraction: Float): TapZone = when {
        xFraction < LEFT_THIRD -> TapZone.LEFT
        xFraction > RIGHT_THIRD -> TapZone.RIGHT
        else -> TapZone.MIDDLE
    }

    /** Double-tap: left third -step, right third +step, middle does nothing. */
    fun doubleTapDelta(xFraction: Float, stepMs: Long = DOUBLE_TAP_JUMP_MS): Long = when (zone(xFraction)) {
        TapZone.LEFT -> -stepMs
        TapZone.RIGHT -> stepMs
        TapZone.MIDDLE -> 0L
    }

    /** Clamp a seek target to [0, duration]; duration 0 (unknown) clamps at 0 only. */
    fun clampSeek(targetMs: Long, durationMs: Long): Long =
        if (durationMs > 0L) targetMs.coerceIn(0L, durationMs) else targetMs.coerceAtLeast(0L)

    /** Vertical swipe: left half of the screen is brightness, right half is volume. */
    fun swipeSide(xFraction: Float): SwipeSide =
        if (xFraction < 0.5f) SwipeSide.BRIGHTNESS else SwipeSide.VOLUME

    /** clamps to 0..1 */
    fun adjust(current: Float, delta: Float): Float = (current + delta).coerceIn(0f, 1f)
}

/**
 * Pure playback controller: drives a [PlayerEngine] and persists progress
 * through [PlaybackStore] (Room + outbox). No Android types.
 *
 * Tick writes are throttled to [writeIntervalMs]; a newly reached 85% mark
 * is written immediately.
 */
class PlayerController(
    private val engine: PlayerEngine,
    private val store: PlaybackStore,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val writeIntervalMs: Long = DEFAULT_WRITE_INTERVAL_MS,
    /** Double-tap seek step (Settings -> Playback). */
    private val seekStepMs: Long = PlayerGestures.DOUBLE_TAP_JUMP_MS,
    /** Whether the hold gesture switches to 2x (Settings -> Playback). */
    private val holdFor2xEnabled: Boolean = true,
) {
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var active = false
    private var lastPersistAt = 0L
    private var priorSpeed = 1.0

    /** Resolves resume position from Room, then loads and plays the episode. */
    suspend fun open(request: PlaybackRequest) {
        val stored = store.getProgress(request.mediaId, request.episode)
        val resume = PlaybackPolicy.resumePosition(stored)
        _state.value = PlaybackState(
            mediaId = request.mediaId,
            episode = request.episode,
            fileUri = request.fileUri,
            showTitle = request.showTitle,
            episodeTitle = request.episodeTitle,
            positionMs = resume,
            durationMs = stored?.durationMs ?: 0L,
            playing = true,
            controlsVisible = true,
            speed = 1.0,
            holdSpeedActive = false,
            brightness = 1f,
            volume = 1f,
            watched = stored?.watched == true,
        )
        priorSpeed = 1.0
        lastPersistAt = clock()
        active = true
        engine.load(request.source, resume)
        engine.setSpeed(1.0)
        engine.setVolume(1f)
        engine.setBrightness(1f)
        engine.play()
    }

    /** Called by the engine poll loop (every ~500 ms). */
    fun tick(positionMs: Long, durationMs: Long) {
        if (!active) return
        val cur = _state.value
        if (durationMs <= 0L) {
            if (positionMs > 0L) _state.value = cur.copy(positionMs = positionMs)
            return
        }
        val pos = positionMs.coerceIn(0L, durationMs)
        val newlyWatched = !cur.watched && PlaybackPolicy.isWatched(pos, durationMs)
        val next = cur.copy(positionMs = pos, durationMs = durationMs, watched = cur.watched || newlyWatched, ended = false)
        _state.value = next
        val now = clock()
        if (newlyWatched || now - lastPersistAt >= writeIntervalMs) {
            lastPersistAt = now
            persist(next)
        }
    }

    /** Engine reached end of file. */
    fun onEngineEnded() {
        if (!active) return
        val cur = _state.value
        if (cur.mediaId == null) return
        val pos = if (cur.durationMs > 0L) cur.durationMs else cur.positionMs
        val next = cur.copy(
            playing = false,
            ended = true,
            positionMs = pos,
            watched = cur.watched || PlaybackPolicy.isWatched(pos, cur.durationMs),
        )
        _state.value = next
        lastPersistAt = clock()
        persist(next)
    }

    fun togglePlayPause() {
        if (!active) return
        val cur = _state.value
        if (cur.ended) {
            seekTo(0L)
            engine.play()
            _state.value = cur.copy(playing = true, ended = false, positionMs = 0L)
            return
        }
        if (cur.playing) {
            engine.pause()
            val next = cur.copy(playing = false)
            _state.value = next
            lastPersistAt = clock()
            persist(next)
        } else {
            engine.play()
            _state.value = cur.copy(playing = true)
        }
    }

    fun seekBy(deltaMs: Long) {
        if (!active || deltaMs == 0L) return
        seekTo(PlayerGestures.clampSeek(state.value.positionMs + deltaMs, state.value.durationMs))
    }

    fun seekTo(targetMs: Long) {
        if (!active) return
        val cur = _state.value
        val target = PlayerGestures.clampSeek(targetMs, cur.durationMs)
        engine.seekTo(target)
        val next = cur.copy(positionMs = target, ended = false)
        _state.value = next
        lastPersistAt = clock()
        persist(next)
    }

    /** Tap anywhere: toggle the controls overlay. */
    fun onTap() {
        _state.update { it.copy(controlsVisible = !it.controlsVisible) }
    }

    /** Auto-hide (and other callers) can dismiss the overlay without a tap. */
    fun hideControls() {
        _state.update { it.copy(controlsVisible = false) }
    }

    /** Double-tap: zones left/right ±seek step, middle does nothing. */
    fun onDoubleTap(xFraction: Float) {
        val delta = PlayerGestures.doubleTapDelta(xFraction, seekStepMs)
        if (delta != 0L) seekBy(delta)
    }

    /** Hold for 2x: saves the prior speed and applies HOLD_SPEED. */
    fun onHoldStart() {
        if (!holdFor2xEnabled) return
        val cur = _state.value
        if (cur.holdSpeedActive) return
        priorSpeed = cur.speed
        _state.value = cur.copy(holdSpeedActive = true, speed = PlayerGestures.HOLD_SPEED)
        engine.setSpeed(PlayerGestures.HOLD_SPEED)
    }

    /** Release restores the prior speed. */
    fun onHoldEnd() {
        val cur = _state.value
        if (!cur.holdSpeedActive) return
        _state.value = cur.copy(holdSpeedActive = false, speed = priorSpeed)
        engine.setSpeed(priorSpeed)
    }

    fun swipeVertical(xFraction: Float, deltaFraction: Float) {
        when (PlayerGestures.swipeSide(xFraction)) {
            SwipeSide.BRIGHTNESS -> adjustBrightnessBy(deltaFraction)
            SwipeSide.VOLUME -> adjustVolumeBy(deltaFraction)
        }
    }

    fun adjustVolumeBy(delta: Float) {
        val volume = PlayerGestures.adjust(state.value.volume, delta)
        _state.update {
            it.copy(volume = volume, gestureHud = "Volume ${(volume * 100).roundToInt()}%", gestureSeq = it.gestureSeq + 1)
        }
        engine.setVolume(volume)
    }

    fun adjustBrightnessBy(delta: Float) {
        val brightness = PlayerGestures.adjust(state.value.brightness, delta)
        _state.update {
            it.copy(
                brightness = brightness,
                gestureHud = "Brightness ${(brightness * 100).roundToInt()}%",
                gestureSeq = it.gestureSeq + 1,
            )
        }
        engine.setBrightness(brightness)
    }

    /** External subtitle picked by the user (resolved source) — added to the running file. */
    fun addExternalSubtitle(source: String, label: String) {
        engine.addSubtitle(source)
        _state.update { it.copy(subtitleLabel = label) }
    }

    /** Activity went to background: pause and persist immediately. */
    suspend fun onBackground() {
        if (!active) return
        engine.pause()
        val cur = _state.value
        if (cur.playing) _state.value = cur.copy(playing = false)
        persistNow(_state.value)
    }

    /** Activity destroyed: persist, restore speed and release the engine. */
    suspend fun release() {
        if (!active) return
        active = false
        persistNow(_state.value)
        if (priorSpeed != 1.0 || _state.value.holdSpeedActive) engine.setSpeed(priorSpeed)
        engine.release()
        _state.update { it.copy(playing = false, holdSpeedActive = false, speed = priorSpeed) }
    }

    private fun persist(s: PlaybackState) {
        val mediaId = s.mediaId ?: return
        scope.launch { persistNow(s) }
    }

    private suspend fun persistNow(s: PlaybackState) {
        val mediaId = s.mediaId ?: return
        val progress = EpisodeProgress(
            mediaId = mediaId,
            episode = s.episode,
            positionMs = s.positionMs,
            durationMs = s.durationMs,
            watched = s.watched,
            updatedAt = clock(),
        )
        val total = store.totalEpisodes(mediaId)
        store.saveProgress(progress, PlaybackPolicy.outboxFor(progress, total))
    }

    companion object {
        const val DEFAULT_WRITE_INTERVAL_MS = 5_000L
    }
}
