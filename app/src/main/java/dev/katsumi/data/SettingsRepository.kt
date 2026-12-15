package dev.katsumi.data

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.prefs by preferencesDataStore("katsumi")
private val FOLDER_URI = stringPreferencesKey("media_folder_uri")

/** Debug-only: filesystem folder seeded by the `dev.katsumi.extra.FOLDER` intent extra. */
private val DEBUG_FOLDER_PATH = stringPreferencesKey("debug_folder_path")

class SettingsRepository(private val ctx: Context) {
    val folderUri: Flow<Uri?> = ctx.prefs.data.map { it[FOLDER_URI]?.let(Uri::parse) }

    val debugFolderPath: Flow<String?> = ctx.prefs.data.map { it[DEBUG_FOLDER_PATH] }

    suspend fun setFolder(uri: Uri) {
        ctx.contentResolver.takePersistableUriPermission(
            uri,
            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
        ctx.prefs.edit { it[FOLDER_URI] = uri.toString() }
    }

    suspend fun clearFolder() {
        ctx.prefs.edit { it.remove(FOLDER_URI) }
    }

    suspend fun setDebugFolder(path: String?) {
        ctx.prefs.edit {
            if (path == null) it.remove(DEBUG_FOLDER_PATH) else it[DEBUG_FOLDER_PATH] = path
        }
    }
}
