package dev.katsumi.data.update

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/** Update card state on Settings -> About. */
sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data object UpToDate : UpdateUiState
    data class Available(val info: UpdateInfo) : UpdateUiState
    data class Downloading(val info: UpdateInfo, val progress: Float) : UpdateUiState
    data class Ready(val info: UpdateInfo, val file: File) : UpdateUiState
}

/**
 * Pure update state machine: check (silent on failure), download with progress,
 * ready-to-install. Failed checks and downloads fall back to [UpdateUiState.Idle]
 * without an error message (spec: update check is silent on failure).
 */
class UpdateController(
    private val scope: CoroutineScope,
    private val currentVersion: String,
    private val includePrereleases: () -> Boolean,
    private val check: suspend (currentVersion: String, includePrereleases: Boolean) -> UpdateInfo?,
    private val download: suspend (UpdateInfo, onProgress: (Float) -> Unit) -> File?,
) {
    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    private var checked = false

    /** [visible] false = silent launch check: nothing shown when there is no update or on failure. */
    fun checkNow(visible: Boolean = true) {
        if (_state.value is UpdateUiState.Checking || _state.value is UpdateUiState.Downloading) return
        _state.value = UpdateUiState.Checking
        scope.launch {
            val info = check(currentVersion, includePrereleases())
            checked = true
            _state.value = when {
                info != null -> UpdateUiState.Available(info)
                visible -> UpdateUiState.UpToDate
                else -> UpdateUiState.Idle
            }
        }
    }

    fun download(info: UpdateInfo) {
        if (_state.value is UpdateUiState.Downloading) return
        _state.value = UpdateUiState.Downloading(info, 0f)
        scope.launch {
            val file = download(info) { progress ->
                _state.value = UpdateUiState.Downloading(info, progress.coerceIn(0f, 1f))
            }
            _state.value = if (file != null) UpdateUiState.Ready(info, file) else UpdateUiState.Idle
        }
    }

    fun showAvailable(info: UpdateInfo) {
        if (_state.value is UpdateUiState.Idle || _state.value is UpdateUiState.UpToDate) {
            _state.value = UpdateUiState.Available(info)
        }
    }

    fun dismiss() {
        _state.value = UpdateUiState.Idle
    }
}
