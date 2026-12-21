package dev.katsumi.data

import android.content.Context
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.katsumi.data.anilist.AniListSession
import dev.katsumi.data.anilist.AniListTokenCipher
import dev.katsumi.data.anilist.TokenCipher
import dev.katsumi.data.update.UpdateInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.prefs by preferencesDataStore("katsumi")
private val FOLDER_URI = stringPreferencesKey("media_folder_uri")

/** Debug-only: filesystem folder seeded by the `dev.katsumi.extra.FOLDER` intent extra. */
private val DEBUG_FOLDER_PATH = stringPreferencesKey("debug_folder_path")

/** AniList session (Wave 4). Token value is ciphertext (`enc:v1:…`) or legacy plaintext. */
internal val ANILIST_TOKEN = stringPreferencesKey("anilist_access_token")
private val ANILIST_EXPIRES_AT = longPreferencesKey("anilist_expires_at")
private val ANILIST_VIEWER_ID = longPreferencesKey("anilist_viewer_id")
private val ANILIST_VIEWER_NAME = stringPreferencesKey("anilist_viewer_name")
private val ANILIST_LIST_SEEDED = booleanPreferencesKey("anilist_list_seeded")

/** Pre-release channel opt-in (Wave 4 self-update). */
private val INCLUDE_PRERELEASES = booleanPreferencesKey("include_prereleases")

/** Local-only library: no AniList/Kitsu calls (matching, sync, details, search). */
private val LOCAL_ONLY = booleanPreferencesKey("local_only")

/** Update found by the daily worker, shown on the About card. */
private val UPDATE_VERSION = stringPreferencesKey("update_version")
private val UPDATE_NOTES = stringPreferencesKey("update_notes")
private val UPDATE_APK_URL = stringPreferencesKey("update_apk_url")
private val UPDATE_APK_NAME = stringPreferencesKey("update_apk_name")

class SettingsRepository(
    private val ctx: Context,
    private val tokenCipher: TokenCipher = AniListTokenCipher.create(),
    private val storeOverride: DataStore<Preferences>? = null,
) {
    private val ds: DataStore<Preferences> get() = storeOverride ?: ctx.prefs

    /**
     * Preferences flow that never crashes the app: an unreadable/corrupt store
     * (IOException, e.g. disk full or a damaged file) falls back to empty
     * preferences, so every consumer sees defaults instead of an uncaught
     * exception in a coroutine. Any other failure still propagates.
     */
    private val data: Flow<Preferences> = ds.data.catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
    }

    val folderUri: Flow<Uri?> = data.map { it[FOLDER_URI]?.let(Uri::parse) }

    val debugFolderPath: Flow<String?> = data.map { it[DEBUG_FOLDER_PATH] }

    /** Decrypted AniList token, or null when signed out / undecryptable. */
    val anilistToken: Flow<String?> = data.map { it.decryptedToken() }
    val anilistViewerId: Flow<Long?> = data.map { it[ANILIST_VIEWER_ID] }
    val anilistViewerName: Flow<String?> = data.map { it[ANILIST_VIEWER_NAME] }
    val anilistListSeeded: Flow<Boolean> = data.map { it[ANILIST_LIST_SEEDED] ?: false }

    val includePrereleases: Flow<Boolean> = data.map { it[INCLUDE_PRERELEASES] ?: false }

    /** When true the library never talks to AniList or Kitsu. */
    val localOnly: Flow<Boolean> = data.map { it[LOCAL_ONLY] ?: false }

    /** Pending update stored by the daily worker, or null. */
    val pendingUpdate: Flow<UpdateInfo?> = data.map { prefs ->
        val version = prefs[UPDATE_VERSION] ?: return@map null
        val url = prefs[UPDATE_APK_URL] ?: return@map null
        UpdateInfo(
            version = version,
            notes = prefs[UPDATE_NOTES].orEmpty(),
            apkUrl = url,
            apkName = prefs[UPDATE_APK_NAME].orEmpty(),
        )
    }

    val anilistSession: Flow<AniListSession?> = data.map { prefs ->
        val token = prefs.decryptedToken() ?: return@map null
        AniListSession(accessToken = token, expiresAtMs = prefs[ANILIST_EXPIRES_AT])
    }

    private fun Preferences.decryptedToken(): String? {
        val stored = this[ANILIST_TOKEN] ?: return null
        return tokenCipher.decrypt(stored)?.takeIf { it.isNotBlank() }
    }

    suspend fun setFolder(uri: Uri) {
        ctx.contentResolver.takePersistableUriPermission(
            uri,
            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
        ds.edit { it[FOLDER_URI] = uri.toString() }
    }

    suspend fun clearFolder() {
        ds.edit { it.remove(FOLDER_URI) }
    }

    suspend fun setDebugFolder(path: String?) {
        ds.edit {
            if (path == null) it.remove(DEBUG_FOLDER_PATH) else it[DEBUG_FOLDER_PATH] = path
        }
    }

    /**
     * Stores the token encrypted at rest. Returns false (and stores nothing,
     * never plaintext) when encryption is unavailable.
     */
    suspend fun saveAniListToken(token: String, expiresAtMs: Long?): Boolean {
        val stored = runCatching { tokenCipher.encrypt(token) }.getOrNull()
            ?.takeIf { it.isNotBlank() && it != token } ?: return false
        ds.edit {
            it[ANILIST_TOKEN] = stored
            if (expiresAtMs != null) it[ANILIST_EXPIRES_AT] = expiresAtMs else it.remove(ANILIST_EXPIRES_AT)
        }
        return true
    }

    /**
     * Encrypts a token an older build left in plaintext, in place. Reads already
     * accept legacy plaintext, so the user stays signed in throughout.
     * Returns true when a plaintext value was rewritten as ciphertext.
     */
    suspend fun migrateLegacyAniListToken(): Boolean {
        val raw = data.first()[ANILIST_TOKEN] ?: return false
        if (TokenCipher.isEncrypted(raw)) return false
        val encrypted = runCatching { tokenCipher.encrypt(raw) }.getOrNull()
            ?.takeIf { it.isNotBlank() && it != raw } ?: return false
        ds.edit { it[ANILIST_TOKEN] = encrypted }
        return true
    }

    suspend fun saveAniListViewer(id: Long, name: String) {
        ds.edit {
            it[ANILIST_VIEWER_ID] = id
            it[ANILIST_VIEWER_NAME] = name
        }
    }

    suspend fun setListSeeded(seeded: Boolean) {
        ds.edit { it[ANILIST_LIST_SEEDED] = seeded }
    }

    suspend fun clearAniListSession() {
        ds.edit {
            it.remove(ANILIST_TOKEN)
            it.remove(ANILIST_EXPIRES_AT)
            it.remove(ANILIST_VIEWER_ID)
            it.remove(ANILIST_VIEWER_NAME)
            it.remove(ANILIST_LIST_SEEDED)
        }
    }

    suspend fun setIncludePrereleases(enabled: Boolean) {
        ds.edit { it[INCLUDE_PRERELEASES] = enabled }
    }

    suspend fun setLocalOnly(enabled: Boolean) {
        ds.edit { it[LOCAL_ONLY] = enabled }
    }

    suspend fun savePendingUpdate(info: UpdateInfo) {
        ds.edit {
            it[UPDATE_VERSION] = info.version
            it[UPDATE_NOTES] = info.notes
            it[UPDATE_APK_URL] = info.apkUrl
            it[UPDATE_APK_NAME] = info.apkName
        }
    }

    suspend fun clearPendingUpdate() {
        ds.edit {
            it.remove(UPDATE_VERSION)
            it.remove(UPDATE_NOTES)
            it.remove(UPDATE_APK_URL)
            it.remove(UPDATE_APK_NAME)
        }
    }
}
