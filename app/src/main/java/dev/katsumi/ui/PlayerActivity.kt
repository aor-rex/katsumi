package dev.katsumi.ui

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dev.katsumi.R
import dev.katsumi.data.SettingsRepository
import dev.katsumi.data.db.KatsumiDatabase
import dev.katsumi.data.playback.KickingPlaybackStore
import dev.katsumi.data.playback.RoomPlaybackStore
import dev.katsumi.data.sync.OutboxScheduler
import dev.katsumi.player.MpvEngine
import dev.katsumi.player.PlaybackRequest
import dev.katsumi.player.PlaybackState
import dev.katsumi.player.PlayerController
import dev.katsumi.player.PlayerSourceResolver
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Wave 3 player: plays a scanned SAF file (fd:// or local copy fallback) in
 * libmpv, resumes from Room, writes progress + outbox, auto-marks watched at
 * 85%, gestures (tap / double-tap zones / swipe brightness+volume / hold 2x),
 * audio focus, media notification and a subtitle picker.
 */
class PlayerActivity : ComponentActivity() {

    private lateinit var engine: MpvEngine
    private lateinit var resolver: PlayerSourceResolver
    private lateinit var controller: PlayerController
    private var resolved: PlayerSourceResolver.ResolvedSource? = null
    private val extraSubtitleSources = mutableListOf<PlayerSourceResolver.ResolvedSource>()
    private var started = false
    private var focusRequest: AudioFocusRequest? = null
    private var audioManager: AudioManager? = null

    private val subtitlePicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) addSubtitle(uri)
        }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val notificationReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_TOGGLE -> controller.togglePlayPause()
                ACTION_BACK10 -> controller.seekBy(-10_000L)
                ACTION_FWD10 -> controller.seekBy(10_000L)
            }
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            if (controller.state.value.playing) controller.togglePlayPause()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Player settings are a tiny DataStore read; blocking here keeps the
        // engine/controller construction synchronous with sane defaults.
        val playerPrefs = runBlocking { SettingsRepository(applicationContext).playerPrefs.first() }
        engine = MpvEngine().also { it.init(applicationContext) }
        engine.applySubtitleStyle(
            playerPrefs.subtitleSize,
            playerPrefs.subtitlePosition,
            playerPrefs.subtitleBackground,
        )
        resolver = PlayerSourceResolver(contentResolver, cacheDir)
        val db = KatsumiDatabase.get(application)
        // Kick the outbox drain after each progress write (5 s throttle in the
        // controller; ExistingWorkPolicy.KEEP keeps kicks from stacking).
        val store = KickingPlaybackStore(RoomPlaybackStore(db.libraryDao(), db.outboxDao())) {
            runCatching { OutboxScheduler.kick(application) }
        }
        controller = PlayerController(
            engine,
            store,
            lifecycleScope,
            seekStepMs = playerPrefs.seekStepMs,
            holdFor2xEnabled = playerPrefs.holdFor2x,
        )
        engine.onEnded = { controller.onEngineEnded() }

        val mediaId = intent.getLongExtra(EXTRA_MEDIA_ID, -1L)
        val episode = intent.getIntExtra(EXTRA_EPISODE, 1)
        val fileUri = intent.getStringExtra(EXTRA_FILE_URI)
        val showTitle = intent.getStringExtra(EXTRA_SHOW_TITLE) ?: ""
        val episodeTitle = intent.getStringExtra(EXTRA_EPISODE_TITLE)
        if (mediaId <= 0L || fileUri.isNullOrBlank()) {
            finish()
            return
        }

        ContextCompat.registerReceiver(
            this,
            notificationReceiver,
            IntentFilter().apply {
                addAction(ACTION_TOGGLE)
                addAction(ACTION_BACK10)
                addAction(ACTION_FWD10)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        createNotificationChannel()
        audioManager = getSystemService(AudioManager::class.java)

        lifecycleScope.launch {
            controller.state.collect { state -> updateNotification(state) }
        }

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PlayerScreen(
                    controller = controller,
                    autoHideMs = playerPrefs.autoHideMs,
                    onBack = { finish() },
                    onPickSubtitle = { subtitlePicker.launch(arrayOf("*/*")) },
                    surface = { view ->
                        SurfaceView(view).also { surface ->
                            surface.holder.addCallback(object : android.view.SurfaceHolder.Callback {
                                override fun surfaceCreated(h: android.view.SurfaceHolder) {
                                    engine.attachSurface(surface.holder.surface)
                                    onSurfaceReady(mediaId, episode, fileUri, showTitle, episodeTitle)
                                }

                                override fun surfaceChanged(h: android.view.SurfaceHolder, f: Int, w: Int, h2: Int) {
                                    engine.surfaceSize(w, h2)
                                }

                                override fun surfaceDestroyed(h: android.view.SurfaceHolder) {
                                    engine.detachSurface()
                                }
                            })
                        }
                    },
                )
            }
        }
    }

    private fun onSurfaceReady(mediaId: Long, episode: Int, fileUri: String, showTitle: String, episodeTitle: String?) {
        if (started) return
        started = true
        val uri = Uri.parse(fileUri)
        val source = runCatching { resolver.resolve(uri) }.getOrNull()
        if (source == null) {
            finish()
            return
        }
        resolved = source
        requestAudioFocus()
        requestNotificationPermission()
        lifecycleScope.launch {
            controller.open(
                PlaybackRequest(
                    mediaId = mediaId,
                    episode = episode,
                    source = source.source,
                    fileUri = fileUri,
                    showTitle = showTitle,
                    episodeTitle = episodeTitle,
                ),
            )
        }
        lifecycleScope.launch {
            while (isActive) {
                val pos = engine.timePositionMs()
                val dur = engine.durationMs()
                if (pos != null && dur != null && dur > 0L) controller.tick(pos, dur)
                delay(500L)
            }
        }
    }

    private fun addSubtitle(uri: Uri) {
        val source = runCatching { resolver.resolve(uri) }.getOrNull() ?: return
        extraSubtitleSources += source
        val label = uri.lastPathSegment?.substringAfterLast('/') ?: "subtitle"
        controller.addExternalSubtitle(source.source, label)
    }

    private fun requestAudioFocus() {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        focusRequest = request
        runCatching { audioManager?.requestAudioFocus(request) }
    }

    private fun abandonAudioFocus() {
        focusRequest?.let { runCatching { audioManager?.abandonAudioFocusRequest(it) } }
        focusRequest = null
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL_ID, "Playback", NotificationManager.IMPORTANCE_LOW)
        manager.createNotificationChannel(channel)
    }

    private fun updateNotification(state: PlaybackState) {
        if (state.mediaId == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = getSystemService(NotificationManager::class.java)
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, PlayerActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val toggle = actionIntent(ACTION_TOGGLE, 1)
        val back = actionIntent(ACTION_BACK10, 2)
        val fwd = actionIntent(ACTION_FWD10, 3)
        val text = listOfNotNull(
            "EP ${state.episode}",
            state.episodeTitle,
            state.subtitleLabel,
        ).joinToString(" · ")
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_play)
            .setContentTitle(state.showTitle.ifBlank { "Katsumi" })
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .addAction(R.drawable.ic_play, "Back 10s", back)
            .addAction(
                if (state.playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (state.playing) "Pause" else "Play",
                toggle,
            )
            .addAction(R.drawable.ic_play, "Forward 10s", fwd)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    private fun actionIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            this,
            requestCode,
            Intent(action).setPackage(packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    override fun onStop() {
        super.onStop()
        if (::controller.isInitialized && started) {
            lifecycleScope.launch { controller.onBackground() }
        }
    }

    override fun onDestroy() {
        if (::controller.isInitialized && started) {
            lifecycleScope.launch { controller.release() }
        }
        abandonAudioFocus()
        runCatching { unregisterReceiver(notificationReceiver) }
        runCatching { getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID) }
        resolved?.close()
        extraSubtitleSources.forEach { it.close() }
        if (::engine.isInitialized) engine.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_MEDIA_ID = "dev.katsumi.extra.MEDIA_ID"
        const val EXTRA_EPISODE = "dev.katsumi.extra.EPISODE"
        const val EXTRA_FILE_URI = "dev.katsumi.extra.FILE_URI"
        const val EXTRA_SHOW_TITLE = "dev.katsumi.extra.SHOW_TITLE"
        const val EXTRA_EPISODE_TITLE = "dev.katsumi.extra.EPISODE_TITLE"

        const val ACTION_TOGGLE = "dev.katsumi.player.TOGGLE"
        const val ACTION_BACK10 = "dev.katsumi.player.BACK10"
        const val ACTION_FWD10 = "dev.katsumi.player.FWD10"

        private const val CHANNEL_ID = "playback"
        private const val NOTIFICATION_ID = 1001

        fun intent(
            ctx: Context,
            mediaId: Long,
            episode: Int,
            fileUri: String,
            showTitle: String,
            episodeTitle: String? = null,
        ): Intent = Intent(ctx, PlayerActivity::class.java)
            .putExtra(EXTRA_MEDIA_ID, mediaId)
            .putExtra(EXTRA_EPISODE, episode)
            .putExtra(EXTRA_FILE_URI, fileUri)
            .putExtra(EXTRA_SHOW_TITLE, showTitle)
            .putExtra(EXTRA_EPISODE_TITLE, episodeTitle)
    }
}

@Composable
private fun PlayerScreen(
    controller: PlayerController,
    autoHideMs: Long,
    onBack: () -> Unit,
    onPickSubtitle: () -> Unit,
    surface: (Context) -> SurfaceView,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)
    // Auto-hide the overlay while playing (0 = never); any tap brings it back.
    LaunchedEffect(state.controlsVisible, state.playing) {
        if (state.controlsVisible && state.playing && autoHideMs > 0L) {
            delay(autoHideMs)
            controller.hideControls()
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(controller) {
                playerGestures(controller)
            },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = surface,
        )
        // Brightness: dim overlay (1 = untouched).
        if (state.brightness < 1f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = (1f - state.brightness) * 0.7f)),
            )
        }
        if (state.holdSpeedActive) {
            Surface(
                color = MaterialTheme.colorScheme.primary,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 96.dp),
            ) {
                Text(
                    "2×",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                )
            }
        }
        // Swipe HUD: "Volume 60%" / "Brightness 35%", gone 900 ms after the last change.
        var hudVisible by remember { mutableStateOf(false) }
        LaunchedEffect(state.gestureSeq) {
            if (state.gestureHud != null) {
                hudVisible = true
                delay(900L)
                hudVisible = false
            }
        }
        if (hudVisible && state.gestureHud != null) {
            Surface(
                color = Color(0xCC000000),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 96.dp),
            ) {
                Text(
                    state.gestureHud!!,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                )
            }
        }
        if (state.controlsVisible && !state.playing) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                IconButton(onClick = { controller.togglePlayPause() }, modifier = Modifier.size(72.dp)) {
                    Icon(
                        painterResource(if (state.playing) R.drawable.ic_pause else R.drawable.ic_play),
                        contentDescription = if (state.playing) "Pause" else "Play",
                        tint = Color.White,
                        modifier = Modifier.size(56.dp),
                    )
                }
            }
        }
        if (state.controlsVisible) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xCC000000))
                        .padding(start = 4.dp, end = 16.dp, top = 24.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            painterResource(R.drawable.ic_arrow_left),
                            contentDescription = "Back",
                            tint = Color.White,
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            state.showTitle,
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val sub = listOfNotNull(
                            "EP ${state.episode}",
                            state.episodeTitle,
                            state.subtitleLabel,
                        ).joinToString(" · ")
                        Text(
                            sub,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFCCCCCC),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(Color(0xCC000000))
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                ) {
                    // Seek on release, not on every drag frame: one engine seek and
                    // one progress write instead of dozens while the thumb moves.
                    var dragging by remember { mutableStateOf(false) }
                    var dragFraction by remember { mutableFloatStateOf(0f) }
                    Slider(
                        value = if (dragging) dragFraction else state.progressFraction,
                        onValueChange = { fraction ->
                            dragging = true
                            dragFraction = fraction
                        },
                        onValueChangeFinished = {
                            dragging = false
                            if (state.durationMs > 0L) controller.seekTo((dragFraction * state.durationMs).toLong())
                        },
                        enabled = state.durationMs > 0L,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        val shownPosition =
                            if (dragging && state.durationMs > 0L) (dragFraction * state.durationMs).toLong() else state.positionMs
                        Text(UiFormat.clock(shownPosition), color = Color(0xFFDDDDDD), style = MaterialTheme.typography.labelMedium)
                        Text(UiFormat.clock(state.durationMs), color = Color(0xFFDDDDDD), style = MaterialTheme.typography.labelMedium)
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = { controller.seekBy(-10_000L) }) { Text("−10s", color = Color.White) }
                        IconButton(onClick = { controller.togglePlayPause() }) {
                            Icon(
                                painterResource(if (state.playing) R.drawable.ic_pause else R.drawable.ic_play),
                                contentDescription = if (state.playing) "Pause" else "Play",
                                tint = Color.White,
                                modifier = Modifier.size(40.dp),
                            )
                        }
                        TextButton(onClick = { controller.seekBy(10_000L) }) { Text("+10s", color = Color.White) }
                        TextButton(onClick = onPickSubtitle) { Text("CC", color = Color.White) }
                    }
                }
            }
        }
    }
}

/**
 * Gesture layer:
 *  - tap: toggle controls (delayed 260 ms so a double tap does not flash them)
 *  - double tap: left third -10 s, right third +10 s, middle nothing
 *  - vertical swipe: left half brightness, right half volume
 *  - hold: 2x speed until release (restores prior speed); threshold is the system
 *    long-press timeout (ViewConfiguration.longPressTimeoutMillis, typically ~500 ms)
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.playerGestures(controller: PlayerController) {
    kotlinx.coroutines.coroutineScope {
        var lastTapAt = 0L
        var lastTapX = 0f
        var lastTapY = 0f
        var tapSeq = 0
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val width = size.width.toFloat().coerceAtLeast(1f)
            val height = size.height.toFloat().coerceAtLeast(1f)
            val downX = down.position.x
            val downY = down.position.y
            var held = false
            var swiped = false
            var swipeAccum = 0f
            var dragging = false
            val holdJob = launch {
                delay(viewConfiguration.longPressTimeoutMillis)
                if (!swiped) {
                    held = true
                    controller.onHoldStart()
                }
            }
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    if (!held && !swiped) {
                        val now = System.currentTimeMillis()
                        if (now - lastTapAt <= 300L &&
                            kotlin.math.abs(change.position.x - lastTapX) < width * 0.25f &&
                            kotlin.math.abs(change.position.y - lastTapY) < height * 0.25f
                        ) {
                            tapSeq++
                            lastTapAt = 0L
                            controller.onDoubleTap(downX / width)
                        } else {
                            lastTapAt = now
                            lastTapX = change.position.x
                            lastTapY = change.position.y
                            val seq = ++tapSeq
                            launch {
                                delay(260L)
                                if (tapSeq == seq) controller.onTap()
                            }
                        }
                    }
                    break
                }
                val dy = change.positionChange().y
                if (!held) {
                    swipeAccum += dy
                    if (!swiped && kotlin.math.abs(swipeAccum) > viewConfiguration.touchSlop * 4) {
                        swiped = true
                        holdJob.cancel()
                    }
                    if (swiped) {
                        controller.swipeVertical(change.position.x / width, -dy / height * 2f)
                        change.consume()
                    }
                    dragging = dragging || swiped
                } else {
                    change.consume()
                }
            }
            holdJob.cancel()
            if (held) controller.onHoldEnd()
        }
    }
}
