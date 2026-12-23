package dev.katsumi.ui

import android.app.Application
import android.content.pm.ApplicationInfo
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.katsumi.data.AppearancePrefs
import dev.katsumi.data.MediaFile
import dev.katsumi.data.PlayerPrefs
import dev.katsumi.data.Scanner
import dev.katsumi.data.SettingsRepository
import dev.katsumi.data.ThemeMode
import dev.katsumi.data.anilist.AniListClient
import dev.katsumi.data.anilist.AniListOAuth
import dev.katsumi.data.anilist.AniListSyncApi
import dev.katsumi.data.anilist.AniListTracker
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.changelog.ChangelogEntry
import dev.katsumi.data.changelog.ChangelogRepository
import dev.katsumi.data.db.KatsumiDatabase
import dev.katsumi.data.details.ShowDetailsRepository
import dev.katsumi.data.episodes.EpisodeSynopsisFiller
import dev.katsumi.data.kitsu.KitsuClient
import dev.katsumi.data.library.LibraryRepository
import dev.katsumi.data.library.LibraryStats
import dev.katsumi.data.library.RoomLibraryRepository
import dev.katsumi.data.library.ScannedFile
import dev.katsumi.data.match.MatchResolver
import dev.katsumi.data.match.Matcher
import dev.katsumi.data.match.OverrideStore
import dev.katsumi.data.match.ScanImporter
import dev.katsumi.data.sync.AniListSeeder
import dev.katsumi.data.sync.ListRepuller
import dev.katsumi.data.sync.OutboxScheduler
import dev.katsumi.data.sync.RepullOutcome
import dev.katsumi.data.sync.SyncClock
import dev.katsumi.data.sync.TwoWaySyncer
import dev.katsumi.data.update.UpdateChecker
import dev.katsumi.data.update.UpdateController
import dev.katsumi.data.update.UpdateDownloader
import dev.katsumi.data.update.UpdateInfo
import dev.katsumi.data.update.ApkSigner
import dev.katsumi.data.update.PackageManagerApkSigner
import dev.katsumi.data.update.UpdateInstaller
import dev.katsumi.data.update.UpdateSignatureGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

sealed interface ScanState {
    data object NoFolder : ScanState
    data object Scanning : ScanState
    data class Done(val files: List<MediaFile>) : ScanState
}

/** Settings -> Account (AniList sign-in) state. */
data class AccountUiState(
    val signedIn: Boolean = false,
    val viewerName: String? = null,
    val listSeeded: Boolean = false,
    val syncing: Boolean = false,
    val message: String? = null,
)

/**
 * Composition root for the app: owns the Room database, the AniList client,
 * the repository and the Wave 2 UI controllers, plus the folder scan flow.
 */
class LibraryViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = SettingsRepository(app)
    private val debuggable: Boolean =
        (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private val db = KatsumiDatabase.get(app)
    private val dao = db.libraryDao()

    /** Local-only library switch: no AniList/Kitsu calls anywhere when true. */
    val localOnly: StateFlow<Boolean> =
        settings.localOnly.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Settings -> Appearance (theme, Material You, AMOLED). */
    val appearance: StateFlow<AppearancePrefs> =
        settings.appearance.stateIn(viewModelScope, SharingStarted.Eagerly, AppearancePrefs())

    /** Settings -> Playback + Subtitles, applied by the player. */
    val playerPrefs: StateFlow<PlayerPrefs> =
        settings.playerPrefs.stateIn(viewModelScope, SharingStarted.Eagerly, PlayerPrefs())

    private val overrides = OverrideStore(dao)
    /** Server−device clock offset learned from AniList HTTP Date headers (QA follow-up 4). */
    private val syncClock = SyncClock()
    private val client = AniListClient(onServerTime = { syncClock.observeServerTime(it) })
    private val tracker: AniListTracker = client
    private val syncApi: AniListSyncApi = client
    private val seeder = AniListSeeder(dao)
    private val matcher = Matcher()
    private val detailsRepo = ShowDetailsRepository(dao, client, enabled = { !localOnly.value })
    /** Keyless secondary source for per-episode synopses (AniList has none). */
    private val synopsisFiller = EpisodeSynopsisFiller(dao, KitsuClient(), enabled = { !localOnly.value })
    private val twoWay = TwoWaySyncer(dao, db.outboxDao(), serverOffsetMs = { syncClock.offsetMs })
    private val repuller = ListRepuller(syncApi, seeder, twoWay)
    val repository: LibraryRepository = RoomLibraryRepository(
        dao = dao,
        overrides = overrides,
        importer = ScanImporter(
            dao,
            MatchResolver(overrides, tracker, matcher, relations = client, localOnly = { localOnly.value }),
        ),
        tracker = tracker,
        matcher = matcher,
        details = detailsRepo,
        synopses = synopsisFiller,
        outboxDao = db.outboxDao(),
    )

    /** Settings -> Statistics totals. */
    val stats: StateFlow<LibraryStats> =
        repository.observeStats().stateIn(viewModelScope, SharingStarted.Eagerly, LibraryStats())

    val library = LibraryController(repository, viewModelScope)
    val review = ReviewQueueController(repository, viewModelScope, localOnly = { localOnly.value })
    val continueWatching = ContinueController(repository, viewModelScope)

    // ---------------------------------------------------------------- Wave 4
    private val includePre = settings.includePrereleases.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private val syncing = MutableStateFlow(false)
    private val authMessage = MutableStateFlow<String?>(null)

    /** True while an AniList re-pull / sync runs (drives pull-to-refresh). */
    val syncingState: StateFlow<Boolean> = syncing.asStateFlow()

    val account: StateFlow<AccountUiState> = combine(
        settings.anilistToken,
        settings.anilistViewerName,
        settings.anilistListSeeded,
        syncing,
        authMessage,
    ) { token, name, seeded, isSyncing, message ->
        AccountUiState(
            signedIn = !token.isNullOrBlank(),
            viewerName = name,
            listSeeded = seeded,
            syncing = isSyncing,
            message = message,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, AccountUiState())

    val includePrereleases: StateFlow<Boolean> = includePre

    private val updateChecker = UpdateChecker()
    private val updateDownloader = UpdateDownloader()
    private val updateSigner: ApkSigner = PackageManagerApkSigner(app)

    val updateController: UpdateController = UpdateController(
        scope = viewModelScope,
        currentVersion = runCatching {
            app.packageManager.getPackageInfo(app.packageName, 0).versionName
        }.getOrNull() ?: "0.0.0",
        includePrereleases = { includePre.value },
        check = { current, pre -> updateChecker.check(current, pre) },
        download = { info, onProgress ->
            val name = info.apkName.ifBlank { "katsumi-${info.version}.apk" }
            val file = updateDownloader.download(info, File(UpdateInstaller.updatesDir(getApplication()), name), onProgress)
            // QA follow-up: only a release-signed APK is surfaced; a mismatch is deleted silently.
            UpdateSignatureGate.verifyOrDelete(file, updateSigner)
        },
    )

    // -------------------------------------------------------- What's new
    private val changelog = ChangelogRepository(app)
    private val _whatsNew = MutableStateFlow<ChangelogEntry?>(null)

    /** Set once after an update (never on a first install); About can reopen it. */
    val whatsNew: StateFlow<ChangelogEntry?> = _whatsNew.asStateFlow()

    private fun currentVersion(): String? = runCatching {
        getApplication<Application>().packageManager
            .getPackageInfo(getApplication<Application>().packageName, 0).versionName
    }.getOrNull()

    fun dismissWhatsNew() {
        _whatsNew.value = null
    }

    fun openWhatsNew() {
        viewModelScope.launch { _whatsNew.value = currentVersion()?.let { changelog.entryFor(it) } }
    }

    private val detailControllers = mutableMapOf<Long, ShowDetailController>()

    /** One detail controller per show, reused across navigations. */
    fun showDetail(mediaId: Long): ShowDetailController =
        detailControllers.getOrPut(mediaId) {
            ShowDetailController(repository, mediaId, viewModelScope, onRefresh = { repullSilently() })
        }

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

    /**
     * Last source whose scan actually finished. It is set only after the scan
     * completes: [collectLatest] cancels an in-flight scan on the next
     * DataStore emission, and marking the source early would make the
     * restarted collector skip it and leave the library empty forever.
     */
    private var scanned: Source? = null

    init {
        // Wave 4: background sync + daily update check scheduling; silent launch check.
        runCatching { OutboxScheduler.schedule(getApplication()) }
        runCatching {
            dev.katsumi.data.update.UpdateScheduler.schedule(getApplication())
            OutboxScheduler.kick(getApplication())
        }
        viewModelScope.launch {
            settings.pendingUpdate.collect { info -> if (info != null) updateController.showAvailable(info) }
        }
        updateController.checkNow(visible = false)
        // Changelog: show this version's notes once after an update. A first
        // install only records the version (no dialog for a brand-new user).
        viewModelScope.launch {
            val version = currentVersion() ?: return@launch
            val lastSeen = settings.lastSeenVersion.first()
            runCatching { settings.setLastSeenVersion(version) }
            if (lastSeen != null && lastSeen != version) {
                _whatsNew.value = changelog.entryFor(version)
            }
        }
        // Wave 5: re-pull the AniList list at app open when signed in; silent
        // when offline or on failure (local data is never touched on failure).
        // QA follow-up: a plaintext token from an older build is encrypted in
        // place first (reads already accept legacy plaintext, so no sign-out).
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { settings.migrateLegacyAniListToken() }
            repullSilently()
        }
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
                        scanned = null
                        _scan.value = ScanState.NoFolder
                    }
                    source != scanned -> {
                        current = source
                        runScan(source)
                        scanned = source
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

    // ------------------------------------------------------- AniList sign-in

    fun authorizeUrl(): String = AniListOAuth.authorizeUrl()

    /** Handles the `katsumi://oauth/anilist#access_token=…` redirect from the Custom Tab. */
    fun handleOAuthRedirect(uri: Uri) {
        when (val redirect = AniListOAuth.parseRedirect(uri.toString())) {
            is AniListOAuth.Redirect.Token -> {
                viewModelScope.launch(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    val expiresAt = redirect.expiresInSeconds?.let { now + it * 1000L }
                    // A storage failure must surface as a message, never as a crash.
                    val saved = runCatching { settings.saveAniListToken(redirect.accessToken, expiresAt) }
                        .getOrDefault(false)
                    if (!saved) {
                        authMessage.value = "AniList sign-in failed — try again"
                        return@launch
                    }
                    authMessage.value = "Signed in — pulling your AniList list…"
                    pullListAndSeed(redirect.accessToken)
                }
            }
            AniListOAuth.Redirect.Denied -> authMessage.value = "AniList sign-in was cancelled"
            AniListOAuth.Redirect.Invalid -> authMessage.value = "AniList sign-in failed — try again"
        }
    }

    fun signOut() {
        viewModelScope.launch {
            settings.clearAniListSession()
            authMessage.value = null
        }
    }

    /** Manual re-pull of the AniList list (two-way) + outbox kick. */
    fun syncNow() {
        // Off the main thread: seeding/matching touches many Room rows.
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (localOnly.value) {
                    authMessage.value = "Local-only library is on"
                    return@launch
                }
                val token = settings.anilistToken.first()
                if (token.isNullOrBlank()) {
                    authMessage.value = "Sign in with AniList first"
                    return@launch
                }
                runCatching { OutboxScheduler.kick(getApplication()) }
                val viewerId = viewerIdFor(token)
                if (viewerId == null) {
                    authMessage.value = "Signed in, but AniList did not answer — try again"
                    return@launch
                }
                syncing.value = true
                try {
                    when (val out = repuller.repull(viewerId, token)) {
                        is RepullOutcome.Applied -> authMessage.value = "Synced with AniList"
                        is RepullOutcome.Failed ->
                            authMessage.value = "Signed in, but the list pull failed: ${out.error.userMessage()}"
                        RepullOutcome.SignedOut -> authMessage.value = "Sign in with AniList first"
                    }
                } finally {
                    syncing.value = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                syncing.value = false
                authMessage.value = "Sync failed: ${e.message ?: "unknown error"}"
            }
        }
    }

    /** Wave 5 manual refresh on Library / Show detail: re-pull, silent on failure. */
    fun refreshFromAniList() {
        viewModelScope.launch(Dispatchers.IO) { repullSilently() }
    }

    /**
     * Wave 5 re-pull (app open, manual refresh, after a drain): pulls the list
     * and applies remote progress with newest-change-wins. Returns true when
     * AniList answered; offline/failure is silent and leaves Room untouched.
     */
    private suspend fun repullSilently(): Boolean {
        if (localOnly.value) return false
        return try {
            val token = settings.anilistToken.first()?.takeIf { it.isNotBlank() } ?: return false
            val viewerId = viewerIdFor(token) ?: return false
            syncing.value = true
            try {
                when (repuller.repull(viewerId, token)) {
                    is RepullOutcome.Applied -> true
                    else -> false
                }
            } finally {
                syncing.value = false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Silent re-pull: offline, storage or DB failure leaves local data as is.
            false
        }
    }

    /** Stored AniList viewer id, or asks AniList once and stores it. */
    private suspend fun viewerIdFor(token: String): Long? {
        settings.anilistViewerId.first()?.let { return it }
        return when (val viewer = syncApi.viewer(token)) {
            is ApiResult.Success -> {
                settings.saveAniListViewer(viewer.value.id, viewer.value.name)
                viewer.value.id
            }
            is ApiResult.Failure -> null
        }
    }

    private suspend fun pullListAndSeed(token: String) {
        syncing.value = true
        try {
            when (val viewer = syncApi.viewer(token)) {
                is ApiResult.Failure -> {
                    authMessage.value = viewer.error.userMessage().let { "Signed in, but AniList did not answer: $it" }
                }
                is ApiResult.Success -> {
                    val me = viewer.value
                    settings.saveAniListViewer(me.id, me.name)
                    when (val list = syncApi.mediaList(me.id, token)) {
                        is ApiResult.Success -> {
                            val seeded = seeder.seed(list.value)
                            settings.setListSeeded(true)
                            authMessage.value = "Synced $seeded shows from your AniList list"
                        }
                        is ApiResult.Failure -> {
                            authMessage.value = "Signed in, but the list pull failed: ${list.error.userMessage()}"
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            authMessage.value = "Signed in, but the list pull failed: ${e.message ?: "unknown error"}"
        } finally {
            syncing.value = false
        }
    }

    // ------------------------------------------------------------ Self-update

    fun setIncludePrereleases(enabled: Boolean) {
        viewModelScope.launch { settings.setIncludePrereleases(enabled) }
    }

    fun setLocalOnly(enabled: Boolean) {
        viewModelScope.launch { settings.setLocalOnly(enabled) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settings.setThemeMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { settings.setDynamicColor(enabled) }
    }

    fun setAmoled(enabled: Boolean) {
        viewModelScope.launch { settings.setAmoled(enabled) }
    }

    fun setAutoHideMs(ms: Long) {
        viewModelScope.launch { settings.setAutoHideMs(ms) }
    }

    fun setSeekStepMs(ms: Long) {
        viewModelScope.launch { settings.setSeekStepMs(ms) }
    }

    fun setHoldFor2x(enabled: Boolean) {
        viewModelScope.launch { settings.setHoldFor2x(enabled) }
    }

    fun setSubtitleSize(percent: Int) {
        viewModelScope.launch { settings.setSubtitleSize(percent) }
    }

    fun setSubtitlePosition(position: Int) {
        viewModelScope.launch { settings.setSubtitlePosition(position) }
    }

    fun setSubtitleBackground(style: String) {
        viewModelScope.launch { settings.setSubtitleBackground(style) }
    }

    fun checkUpdates() {
        updateController.checkNow(visible = true)
    }

    fun downloadUpdate(info: UpdateInfo) {
        updateController.download(info)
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
            // A per-file or DB failure must not take the app down mid-scan.
            runCatching {
                repository.importScan(
                    files.map { ScannedFile(fileUri = it.uri.toString(), fileName = it.name, parsed = it.parsed) },
                )
            }
        }
    }
}

