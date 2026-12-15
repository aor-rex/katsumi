package dev.katsumi

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.katsumi.data.MediaFile
import dev.katsumi.ui.LibraryViewModel
import dev.katsumi.ui.PlayerActivity
import dev.katsumi.ui.ScanState

private data class Tab(val label: String, @DrawableRes val icon: Int)

private val TABS = listOf(
    Tab("Library", R.drawable.ic_library),
    Tab("Continue", R.drawable.ic_history),
    Tab("Review", R.drawable.ic_warning),
    Tab("Settings", R.drawable.ic_settings),
)

private enum class SettingsPage { List, Library, About }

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
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                var tab by remember { mutableIntStateOf(0) }
                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            TABS.forEachIndexed { i, t ->
                                NavigationBarItem(
                                    selected = tab == i,
                                    onClick = { tab = i },
                                    icon = { Icon(painterResource(t.icon), contentDescription = null) },
                                    label = { Text(t.label) },
                                )
                            }
                        }
                    }
                ) { pad ->
                    Box(Modifier.padding(pad).fillMaxSize()) {
                        when (tab) {
                            0 -> LibraryScreen(vm)
                            1 -> PlaceholderScreen("Nothing in progress yet")
                            2 -> PlaceholderScreen("Review queue is empty")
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

@Composable
private fun PlaceholderScreen(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp)) { Text(text) }
}

@Composable
private fun LibraryScreen(vm: LibraryViewModel) {
    val state by vm.scan.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Library", style = MaterialTheme.typography.headlineMedium)
        when (val s = state) {
            is ScanState.NoFolder -> Text("No folder picked — open Settings and point Katsumi at your anime.")
            is ScanState.Scanning -> CircularProgressIndicator()
            is ScanState.Done -> {
                Text("${s.files.size} files", style = MaterialTheme.typography.bodyMedium)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(s.files, key = { it.uri.toString() }) { f -> FileRow(f) }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Button(onClick = { ctx.startActivity(PlayerActivity.intent(ctx)) }) {
            Icon(painterResource(R.drawable.ic_play), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Play bundled sample")
        }
    }
}

@Composable
private fun FileRow(f: MediaFile) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(f.name, style = MaterialTheme.typography.bodyLarge)
            Text(
                "S${f.parsed.season}E${f.parsed.episode} · " +
                    "${f.parsed.resolution ?: "—"} · ${f.parsed.group ?: "—"} · ${f.parsed.title}",
                style = MaterialTheme.typography.bodySmall,
            )
            if (f.breadcrumbs.isNotEmpty()) {
                Text(f.breadcrumbs, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private fun appVersion(ctx: Context): String =
    runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "unknown"

@Composable
private fun SettingsScreen(vm: LibraryViewModel, debuggable: Boolean) {
    var page by remember { mutableStateOf(SettingsPage.List) }
    when (page) {
        SettingsPage.List -> SettingsList(onOpen = { page = it })
        SettingsPage.Library -> SettingsLibraryPage(vm, debuggable, onBack = { page = SettingsPage.List })
        SettingsPage.About -> SettingsAboutPage(onBack = { page = SettingsPage.List })
    }
}

@Composable
private fun SettingsList(onOpen: (SettingsPage) -> Unit) {
    val version = appVersion(LocalContext.current)
    Column(Modifier.fillMaxSize().padding(top = 20.dp)) {
        Text(
            "Settings",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(16.dp))
        SettingsRow(R.drawable.ic_library, "Library", "Media folder, rescan") { onOpen(SettingsPage.Library) }
        SettingsRow(R.drawable.ic_info, "About", "Katsumi $version") { onOpen(SettingsPage.About) }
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
        }
    }
}

@Composable
private fun SettingsAboutPage(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val version = appVersion(LocalContext.current)
    Column(Modifier.fillMaxSize()) {
        PageHeader("About", onBack)
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Katsumi", style = MaterialTheme.typography.titleLarge)
            Text("Version $version", style = MaterialTheme.typography.bodyMedium)
        }
    }
}
