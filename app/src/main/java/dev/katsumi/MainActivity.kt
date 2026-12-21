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
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

private enum class SettingsPage { List, Library, Account, About }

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
            // Material You when the phone has it (Android 12+), else the app's dark scheme.
            val ctx = LocalContext.current
            val scheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                dynamicDarkColorScheme(ctx)
            } else {
                darkColorScheme()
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
        SettingsPage.Library -> SettingsLibraryPage(vm, debuggable, onBack = { page = SettingsPage.List })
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
        SettingsRow(R.drawable.ic_library, "Library", "Media folder, rescan") { onOpen(SettingsPage.Library) }
        SettingsRow(
            R.drawable.ic_info,
            "Account",
            if (account.signedIn) "AniList: ${account.viewerName ?: "signed in"}" else "AniList sign-in, sync",
        ) { onOpen(SettingsPage.Account) }
        SettingsRow(R.drawable.ic_info, "About", "Katsumi $version") { onOpen(SettingsPage.About) }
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
