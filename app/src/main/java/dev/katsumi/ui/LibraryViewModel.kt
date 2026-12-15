package dev.katsumi.ui

import android.app.Application
import android.content.pm.ApplicationInfo
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.katsumi.data.MediaFile
import dev.katsumi.data.Scanner
import dev.katsumi.data.SettingsRepository
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File

sealed interface ScanState {
    data object NoFolder : ScanState
    data object Scanning : ScanState
    data class Done(val files: List<MediaFile>) : ScanState
}

class LibraryViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = SettingsRepository(app)
    private val debuggable: Boolean =
        (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private sealed interface Source {
        data class Tree(val uri: Uri) : Source
        data class DebugPath(val path: String) : Source
    }

    val folderUri: StateFlow<Uri?> = repo.folderUri.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val debugFolderPath: StateFlow<String?> =
        repo.debugFolderPath.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _scan = MutableStateFlow<ScanState>(ScanState.NoFolder)
    val scan: StateFlow<ScanState> = _scan.asStateFlow()
    private var current: Source? = null

    init {
        viewModelScope.launch {
            combine(repo.folderUri, repo.debugFolderPath) { uri, debugPath ->
                when {
                    debuggable && !debugPath.isNullOrBlank() -> Source.DebugPath(debugPath)
                    uri != null -> Source.Tree(uri)
                    else -> null
                }
            }.collectLatest { source ->
                when {
                    source == null -> {
                        current = null
                        _scan.value = ScanState.NoFolder
                    }
                    source != current -> {
                        current = source
                        runScan(source)
                    }
                }
            }
        }
    }

    fun setFolder(uri: Uri) {
        viewModelScope.launch {
            repo.setFolder(uri)
        }
    }

    /** Debug-only seed: bypass the SAF picker by scanning a filesystem path. */
    fun setDebugFolder(path: String) {
        if (!debuggable) return
        viewModelScope.launch { repo.setDebugFolder(path) }
    }

    fun rescan() {
        val source = current ?: return
        viewModelScope.launch { runScan(source) }
    }

    private suspend fun runScan(source: Source) {
        _scan.value = ScanState.Scanning
        val files = when (source) {
            is Source.Tree -> Scanner.scan(getApplication(), source.uri)
            is Source.DebugPath -> Scanner.scanPath(getApplication(), File(source.path))
        }
        _scan.value = ScanState.Done(files)
    }
}
