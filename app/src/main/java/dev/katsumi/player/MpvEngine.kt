package dev.katsumi.player

import android.content.Context
import android.view.Surface
import `is`.xyz.mpv.MPVLib
import `is`.xyz.mpv.MPVNode
import java.util.Locale

/**
 * [PlayerEngine] on libmpv (io.github.marlboro-advance:mpv-android).
 * Source strings are `fd://<n>` or a local path from [PlayerSourceResolver].
 */
class MpvEngine : PlayerEngine {

    private var pendingStartMs = 0L
    private var fileLoaded = false

    var onFileLoaded: (() -> Unit)? = null
    var onEnded: (() -> Unit)? = null

    private val observer = object : MPVLib.EventObserver {
        override fun event(eventId: Int, data: MPVNode) {
            when (eventId) {
                MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> {
                    fileLoaded = true
                    val start = pendingStartMs
                    pendingStartMs = 0L
                    if (start > 0L) {
                        MPVLib.command("seek", seconds(start), "absolute", "exact")
                    }
                    onFileLoaded?.invoke()
                }
                MPVLib.MpvEvent.MPV_EVENT_END_FILE -> {
                    if (fileLoaded) {
                        fileLoaded = false
                        onEnded?.invoke()
                    }
                }
            }
        }

        override fun eventProperty(name: String) = Unit
        override fun eventProperty(name: String, value: Long) = Unit
        override fun eventProperty(name: String, value: Boolean) = Unit
        override fun eventProperty(name: String, value: String) = Unit
        override fun eventProperty(name: String, value: Double) = Unit
        override fun eventProperty(name: String, value: MPVNode) = Unit
    }

    /** MPVLib is process-global: create + init once per player activity. */
    fun init(ctx: Context) {
        MPVLib.create(ctx)
        MPVLib.init()
        MPVLib.setPropertyString("vo", "gpu")
        MPVLib.setPropertyString("hwdec", "mediacodec")
        MPVLib.setPropertyString("keep-open", "yes")
        MPVLib.setPropertyString("idle", "yes")
        MPVLib.setPropertyString("audio-display", "no")
        MPVLib.addObserver(observer)
    }

    /** Settings -> Subtitles: applies to every subtitle track of this session. */
    fun applySubtitleStyle(fontSizePercent: Int, position: Int, borderStyle: String) {
        MPVLib.setPropertyString("sub-font-size", fontSizePercent.toString())
        MPVLib.setPropertyString("sub-pos", position.toString())
        MPVLib.setPropertyString("sub-border-style", borderStyle)
    }

    fun attachSurface(surface: Surface) {
        MPVLib.attachSurface(surface)
    }

    fun detachSurface() {
        MPVLib.detachSurface()
    }

    fun surfaceSize(width: Int, height: Int) {
        MPVLib.setPropertyString("android-surface-size", "${width}x$height")
    }

    override fun load(source: String, startPositionMs: Long) {
        fileLoaded = false
        pendingStartMs = startPositionMs
        MPVLib.setOptionString("start", if (startPositionMs > 0L) seconds(startPositionMs) else "none")
        MPVLib.command("loadfile", source, "replace")
    }

    override fun play() {
        MPVLib.setPropertyBoolean("pause", false)
    }

    override fun pause() {
        MPVLib.setPropertyBoolean("pause", true)
    }

    override fun seekTo(positionMs: Long) {
        MPVLib.command("seek", seconds(positionMs), "absolute", "exact")
    }

    override fun setSpeed(speed: Double) {
        MPVLib.setPropertyDouble("speed", speed)
    }

    override fun setVolume(volume: Float) {
        MPVLib.setPropertyDouble("volume", (volume.coerceIn(0f, 1f) * 100f).toDouble())
    }

    override fun setBrightness(brightness: Float) {
        // mpv brightness is -100..100 with 0 as untouched; UI level is 0..1.
        MPVLib.setPropertyDouble("brightness", ((brightness.coerceIn(0f, 1f) - 1f) * 100f).toDouble())
    }

    override fun addSubtitle(source: String) {
        MPVLib.command("sub-add", source, "select")
    }

    /** Position/duration in milliseconds, or nulls before the file is loaded. */
    fun timePositionMs(): Long? = MPVLib.getPropertyDouble("time-pos")?.let { (it * 1000.0).toLong() }

    fun durationMs(): Long? = MPVLib.getPropertyDouble("duration")?.let { (it * 1000.0).toLong() }

    override fun release() {
        runCatching { MPVLib.removeObserver(observer) }
        runCatching { MPVLib.command("stop") }
        runCatching { MPVLib.detachSurface() }
    }

    fun destroy() {
        runCatching { MPVLib.destroy() }
    }

    private fun seconds(ms: Long): String = String.format(Locale.US, "%.3f", ms / 1000.0)
}
