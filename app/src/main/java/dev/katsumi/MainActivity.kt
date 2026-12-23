package dev.katsumi

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.katsumi.ui.ContinueScreen
import dev.katsumi.ui.LibraryScreen
import dev.katsumi.ui.LibraryViewModel
import dev.katsumi.ui.ReviewScreen
import dev.katsumi.ui.ScanState
import dev.katsumi.ui.UiFormat
import dev.katsumi.data.ThemeMode
import dev.katsumi.data.update.UpdateInfo
import dev.katsumi.data.update.UpdateInstaller
import dev.katsumi.data.update.UpdateUiState

private data class Tab(val label: String, @DrawableRes val icon: Int)

private val TABS = listOf(
    Tab("Library", R.drawable.ic_library),
    Tab("Continue", R.drawable.ic_history),
    Tab("Review", R.drawable.ic_warning),
    Tab("Settings", R.drawable.ic_settings),
)

private enum class SettingsPage { List, Appearance, Library, Playback, Subtitles, Statistics, Account, About }

class MainActivity : ComponentActivity() {
    private val vm: LibraryViewModel by viewModels()

    private val debuggable: Boolean by lazy {
        (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    private val rescanReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            vm.rescan()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (debuggable) {
            // Debug-only seed hook: adb shell am start -n dev.katsumi/.MainActivity \
            //   --es dev.katsumi.extra.FOLDER /sdcard/Download/Anime
            intent?.getStringExtra(EXTRA_FOLDER)?.takeIf { it.isNotBlank() }?.let { vm.setDebugFolder(it) }
            ContextCompat.registerReceiver(
                this,
                rescanReceiver,
                IntentFilter(ACTION_RESCAN),
                ContextCompat.RECEIVER_EXPORTED,
            )
        }
        handleOAuthIntent(intent)
        setContent {
            val ctx = LocalContext.current
            val appearance by vm.appearance.collectAsStateWithLifecycle()
            val dark = when (appearance.theme) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            // Material You when enabled and available (Android 12+), else the app scheme.
            var scheme = when {
                appearance.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                    if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            if (appearance.amoled && dark) {
                scheme = scheme.copy(
                    background = Color.Black,
                    surface = Color.Black,
                    surfaceContainer = Color(0xFF0A0A0A),
                )
            }
            MaterialTheme(colorScheme = scheme) {
                var tab by remember { mutableStateOf(0) }
                val libraryState by vm.library.state.collectAsStateWithLifecycle()
                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            TABS.forEachIndexed { i, t ->
                                NavigationBarItem(
                                    selected = tab == i,
                                    onClick = { tab = i },
                                    icon = {
                                        val badgeCount = if (t.label == "Review") libraryState.reviewCount else 0
                                        if (badgeCount > 0) {
                                            BadgedBox(
                                                badge = { Badge { Text(badgeCount.toString()) } },
                                            ) {
                                                Icon(painterResource(t.icon), contentDescription = null)
                                            }
                                        } else {
                                            Icon(painterResource(t.icon), contentDescription = null)
                                        }
                                    },
                                    label = { Text(t.label) },
                                )
                            }
                        }
                    }
                ) { pad ->
                    Box(Modifier.padding(pad).fillMaxSize()) {
                        when (tab) {
                            0 -> LibraryScreen(vm)
                            1 -> ContinueScreen(vm)
                            2 -> ReviewScreen(vm)
                            3 -> SettingsScreen(vm, debuggable)
                        }
                    }
                }
                // "What's new" after an update (once per version), or from About.
                val whatsNew by vm.whatsNew.collectAsStateWithLifecycle()
                whatsNew?.let { entry ->
                    AlertDialog(
                        onDismissRequest = vm::dismissWhatsNew,
                        title = { Text("What's new in ${entry.version}") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                entry.items.forEach { item ->
                                    Text("•  $item", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = vm::dismissWhatsNew) { Text("Got it") }
                        },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (debuggable) {
            intent.getStringExtra(EXTRA_FOLDER)?.takeIf { it.isNotBlank() }?.let { vm.setDebugFolder(it) }
        }
        handleOAuthIntent(intent)
    }

    /** AniList OAuth redirect: katsumi://oauth/anilist#access_token=… */
    private fun handleOAuthIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "katsumi" && data.host == "oauth") vm.handleOAuthRedirect(data)
    }

    override fun onDestroy() {
        if (debuggable) {
            try {
                unregisterReceiver(rescanReceiver)
            } catch (_: Exception) {
            }
        }
        super.onDestroy()
    }

    companion object {
        /** Debug-only: filesystem folder path to scan instead of the SAF picker. */
        const val EXTRA_FOLDER = "dev.katsumi.extra.FOLDER"

        /** Debug-only: broadcast this action to re-run the current scan. */
        const val ACTION_RESCAN = "dev.katsumi.RESCAN"
    }
}

private fun appVersion(ctx: Context): String =
    runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "unknown"

@Composable
private fun SettingsScreen(vm: LibraryViewModel, debuggable: Boolean) {
    var page by remember { mutableStateOf(SettingsPage.List) }
    when (page) {
        SettingsPage.List -> SettingsList(vm, onOpen = { page = it })
        SettingsPage.Appearance -> SettingsAppearancePage(vm, onBack = { page = SettingsPage.List })
        SettingsPage.Library -> SettingsLibraryPage(vm, debuggable, onBack = { page = SettingsPage.List })
        SettingsPage.Playback -> SettingsPlaybackPage(vm, onBack = { page = SettingsPage.List })
        SettingsPage.Subtitles -> SettingsSubtitlesPage(vm, onBack = { page = SettingsPage.List })
        SettingsPage.Statistics -> SettingsStatisticsPage(vm, onBack = { page = SettingsPage.List })
        SettingsPage.Account -> SettingsAccountPage(vm, onBack = { page = SettingsPage.List })
        SettingsPage.About -> SettingsAboutPage(vm, onBack = { page = SettingsPage.List })
    }
}

@Composable
private fun SettingsList(vm: LibraryViewModel, onOpen: (SettingsPage) -> Unit) {
    val version = appVersion(LocalContext.current)
    val account by vm.account.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().padding(top = 20.dp)) {
        Text(
            "Settings",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(16.dp))
        SettingsRow(R.drawable.ic_settings, "Appearance", "Theme, colours, AMOLED") { onOpen(SettingsPage.Appearance) }
        SettingsRow(R.drawable.ic_library, "Library", "Media folder, rescan, local-only") { onOpen(SettingsPage.Library) }
        SettingsRow(R.drawable.ic_play, "Playback", "Auto-hide, seek step, hold 2×") { onOpen(SettingsPage.Playback) }
        SettingsRow(R.drawable.ic_info, "Subtitles", "Size, position, background") { onOpen(SettingsPage.Subtitles) }
        SettingsRow(R.drawable.ic_history, "Statistics", "Episodes watched, time watched") { onOpen(SettingsPage.Statistics) }
        SettingsRow(
            R.drawable.ic_info,
            "Account",
            if (account.signedIn) "AniList: ${account.viewerName ?: "signed in"}" else "AniList sign-in, sync",
        ) { onOpen(SettingsPage.Account) }
        SettingsRow(R.drawable.ic_info, "About", "Katsumi $version") { onOpen(SettingsPage.About) }
    }
}

@Composable
private fun SettingsAppearancePage(vm: LibraryViewModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val appearance by vm.appearance.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        PageHeader("Appearance", onBack)
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Theme", style = MaterialTheme.typography.titleMedium)
            OptionChips(
                options = listOf(ThemeMode.SYSTEM to "System", ThemeMode.LIGHT to "Light", ThemeMode.DARK to "Dark"),
                selected = appearance.theme,
                onSelect = vm::setThemeMode,
            )
            SwitchRow(
                "Material You colours",
                "Use the phone's wallpaper palette (Android 12+)",
                appearance.dynamicColor,
                vm::setDynamicColor,
            )
            SwitchRow("AMOLED black", "Pure black background in dark theme", appearance.amoled, vm::setAmoled)
        }
    }
}

@Composable
private fun SettingsPlaybackPage(vm: LibraryViewModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val prefs by vm.playerPrefs.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        PageHeader("Playback", onBack)
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Controls auto-hide", style = MaterialTheme.typography.titleMedium)
            OptionChips(
                options = listOf(2_000L to "2 s", 3_000L to "3 s", 5_000L to "5 s", 0L to "Never"),
                selected = prefs.autoHideMs,
                onSelect = vm::setAutoHideMs,
            )
            Text("Double-tap seek step", style = MaterialTheme.typography.titleMedium)
            OptionChips(
                options = listOf(5_000L to "5 s", 10_000L to "10 s", 30_000L to "30 s"),
                selected = prefs.seekStepMs,
                onSelect = vm::setSeekStepMs,
            )
            SwitchRow("Hold for 2× speed", "Long-press while playing", prefs.holdFor2x, vm::setHoldFor2x)
        }
    }
}

@Composable
private fun SettingsSubtitlesPage(vm: LibraryViewModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val prefs by vm.playerPrefs.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        PageHeader("Subtitles", onBack)
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Font size", style = MaterialTheme.typography.titleMedium)
            OptionChips(
                options = listOf(80 to "80%", 100 to "100%", 120 to "120%", 150 to "150%"),
                selected = prefs.subtitleSize,
                onSelect = vm::setSubtitleSize,
            )
            Text("Position", style = MaterialTheme.typography.titleMedium)
            OptionChips(
                options = listOf(100 to "Bottom", 90 to "Default", 75 to "Low", 50 to "Middle"),
                selected = prefs.subtitlePosition,
                onSelect = vm::setSubtitlePosition,
            )
            Text("Background", style = MaterialTheme.typography.titleMedium)
            OptionChips(
                options = listOf(
                    "outline" to "Outline",
                    "background-box" to "Box",
                    "shadow" to "Shadow",
                    "none" to "None",
                ),
                selected = prefs.subtitleBackground,
                onSelect = vm::setSubtitleBackground,
            )
        }
    }
}

@Composable
private fun SettingsStatisticsPage(vm: LibraryViewModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val stats by vm.stats.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        PageHeader("Statistics", onBack)
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            StatRow("Shows in library", stats.shows.toString())
            StatRow("Episodes watched", stats.watchedEpisodes.toString())
            StatRow("Episodes in progress", stats.inProgressEpisodes.toString())
            StatRow("Time watched", UiFormat.duration(stats.watchedMs))
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> OptionChips(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) ->
            FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(label) })
        }
    }
}

@Composable
private fun SettingsAccountPage(vm: LibraryViewModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val account by vm.account.collectAsStateWithLifecycle()
    val localOnly by vm.localOnly.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize()) {
        PageHeader("Account", onBack)
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("AniList", style = MaterialTheme.typography.titleMedium)
            if (localOnly) {
                Text(
                    "Local-only library is on (Settings → Library) — sign-in and sync are paused.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!account.signedIn) {
                Text(
                    "Sign in to pull your AniList list and sync your watch progress.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = { openAniListAuth(ctx, vm.authorizeUrl()) }, enabled = !localOnly) {
                    Text("Sign in with AniList")
                }
            } else {
                Text(
                    "Signed in${account.viewerName?.let { " as $it" } ?: ""}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    if (account.listSeeded) "AniList list pulled — library seeded" else "List not pulled yet",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.syncNow() }, enabled = !account.syncing && !localOnly) {
                        Text(if (account.syncing) "Syncing…" else "Sync now")
                    }
                    OutlinedButton(onClick = { vm.signOut() }) { Text("Sign out") }
                }
            }
            account.message?.let { message ->
                Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun openAniListAuth(ctx: Context, url: String) {
    val uri = Uri.parse(url)
    try {
        CustomTabsIntent.Builder().build().launchUrl(ctx, uri)
    } catch (_: Exception) {
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
    }
}

@Composable
private fun SettingsRow(@DrawableRes icon: Int, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(icon),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(26.dp),
        )
        Spacer(Modifier.width(24.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PageHeader(title: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(painterResource(R.drawable.ic_arrow_left), contentDescription = "Back")
        }
        Text(title, style = MaterialTheme.typography.headlineSmall)
    }
}

@Composable
private fun SettingsLibraryPage(vm: LibraryViewModel, debuggable: Boolean, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val folder by vm.folderUri.collectAsStateWithLifecycle()
    val state by vm.scan.collectAsStateWithLifecycle()
    val libraryState by vm.library.state.collectAsStateWithLifecycle()
    val localOnly by vm.localOnly.collectAsStateWithLifecycle()
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree(),
    ) { uri -> if (uri != null) vm.setFolder(uri) }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Library", onBack)
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Media folder", style = MaterialTheme.typography.titleMedium)
            Text(folder?.toString() ?: "none picked", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { picker.launch(null) }) { Text("Change folder") }
                OutlinedButton(onClick = { vm.rescan() }, enabled = folder != null || debuggable) { Text("Rescan") }
            }
            val count = (state as? ScanState.Done)?.files?.size
            if (count != null) Text("$count video files indexed")
            Text(
                "${libraryState.matchedFiles} matched · ${libraryState.reviewCount} unmatched (need review)",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Local-only library", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "No AniList matching, sync, details or search. Scans, playback and saved overrides still work.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = localOnly, onCheckedChange = vm::setLocalOnly)
            }
        }
    }
}

@Composable
private fun SettingsAboutPage(vm: LibraryViewModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val version = appVersion(LocalContext.current)
    val ctx = LocalContext.current
    val includePre by vm.includePrereleases.collectAsStateWithLifecycle()
    val update by vm.updateController.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        PageHeader("About", onBack)
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Katsumi", style = MaterialTheme.typography.titleLarge)
            Text("Version $version", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { vm.openWhatsNew() }) { Text("What's new") }
            Spacer(Modifier.height(8.dp))
            Text("Updates", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Include pre-releases", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = includePre, onCheckedChange = vm::setIncludePrereleases)
            }
            OutlinedButton(onClick = { vm.checkUpdates() }) { Text("Check for updates") }
            when (val u = update) {
                UpdateUiState.Idle -> {}
                UpdateUiState.Checking -> Text("Checking…", style = MaterialTheme.typography.bodySmall)
                UpdateUiState.UpToDate -> Text("You're on the latest version", style = MaterialTheme.typography.bodySmall)
                is UpdateUiState.Available -> UpdateCard(vm, u.info, ctx)
                is UpdateUiState.Downloading -> Text(
                    "Downloading ${u.info.version}… ${(u.progress * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                )
                is UpdateUiState.Ready -> {
                    Text("Downloaded ${u.info.version}", style = MaterialTheme.typography.bodySmall)
                    if (!UpdateInstaller.canInstall(ctx)) {
                        Text(
                            "Android will ask you to allow Katsumi to install apps first.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(onClick = { UpdateInstaller.install(ctx, u.file) }) { Text("Install update") }
                }
            }
        }
    }
}

@Composable
private fun UpdateCard(vm: LibraryViewModel, info: UpdateInfo, ctx: Context) {
    androidx.compose.material3.ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Update available: ${info.version}", style = MaterialTheme.typography.titleSmall)
            if (info.notes.isNotBlank()) {
                Text(info.notes, style = MaterialTheme.typography.bodySmall, maxLines = 8)
            }
            Button(onClick = { vm.downloadUpdate(info) }) { Text("Download & install") }
        }
    }
}
