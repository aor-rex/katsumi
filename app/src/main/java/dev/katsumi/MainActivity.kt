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
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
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
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.katsumi.ui.ContinueScreen
import dev.katsumi.ui.LibraryScreen
import dev.katsumi.ui.LibraryViewModel
import dev.katsumi.ui.ReviewScreen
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
    val libraryState by vm.library.state.collectAsStateWithLifecycle()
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
