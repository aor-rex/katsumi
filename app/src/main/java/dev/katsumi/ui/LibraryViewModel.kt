package dev.katsumi.ui

import android.app.Application
import android.content.pm.ApplicationInfo
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.katsumi.data.MediaFile
import dev.katsumi.data.Scanner
import dev.katsumi.data.SettingsRepository
import dev.katsumi.data.anilist.AniListClient
import dev.katsumi.data.anilist.AniListTracker
import dev.katsumi.data.db.KatsumiDatabase
import dev.katsumi.data.library.LibraryRepository
import dev.katsumi.data.library.RoomLibraryRepository
import dev.katsumi.data.library.ScannedFile
import dev.katsumi.data.match.MatchResolver
import dev.katsumi.data.match.Matcher
import dev.katsumi.data.match.OverrideStore
import dev.katsumi.data.match.ScanImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

sealed interface ScanState {
    data object NoFolder : ScanState
    data object Scanning : ScanState
    data class Done(val files: List<MediaFile>) : ScanState
}

/**
 * Composition root for the app: owns the Room database, the AniList client,
 * the repository and the Wave 2 UI controllers, plus the folder scan flow.
 */
class LibraryViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = SettingsRepository(app)
    private val debuggable: Boolean =
        (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private val dao = KatsumiDatabase.get(app).libraryDao()
    private val overrides = OverrideStore(dao)
    private val tracker: AniListTracker = AniListClient()
    private val matcher = Matcher()
    val repository: LibraryRepository = RoomLibraryRepository(
        dao = dao,
        overrides = overrides,
        importer = ScanImporter(dao, MatchResolver(overrides, tracker, matcher)),
        tracker = tracker,
        matcher = matcher,
    )

    val library = LibraryController(repository, viewModelScope)
    val review = ReviewQueueController(repository, viewModelScope)
    val continueWatching = ContinueController(repository, viewModelScope)

    private val detailControllers = mutableMapOf<Long, ShowDetailController>()

    /** One detail controller per show, reused across navigations. */
    fun showDetail(mediaId: Long): ShowDetailController =
        detailControllers.getOrPut(mediaId) { ShowDetailController(repository, mediaId, viewModelScope) }

    private sealed interface Source {
        data class Tree(val uri: Uri) : Source
        data class DebugPath(val path: String) : Source
    }

    val folderUri: StateFlow<Uri?> = settings.folderUri.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val debugFolderPath: StateFlow<String?> =
        settings.debugFolderPath.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _scan = MutableStateFlow<ScanState>(ScanState.NoFolder)
    val scan: StateFlow<ScanState> = _scan.asStateFlow()
    private var current: Source? = null

    init {
        viewModelScope.launch {
            combine(settings.folderUri, settings.debugFolderPath) { uri, debugPath ->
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
            settings.setFolder(uri)
        }
    }

    /** Debug-only seed: bypass the SAF picker by scanning a filesystem path. */
    fun setDebugFolder(path: String) {
        if (!debuggable) return
        viewModelScope.launch { settings.setDebugFolder(path) }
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
        // Wave 2: parsed files are imported into Room (override -> AniList match ->
        // review queue). Runs off the main thread; the library/review Flows update
        // as each row lands.
        viewModelScope.launch(Dispatchers.IO) {
            repository.importScan(
                files.map { ScannedFile(fileUri = it.uri.toString(), fileName = it.name, parsed = it.parsed) },
            )
        }
    }
}

