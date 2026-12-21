package dev.katsumi.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * Crash-safety: an unreadable/corrupt preferences store must surface as
 * defaults, never as an uncaught exception inside a coroutine (which kills
 * the app). Only IOException is swallowed; any other failure still propagates.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SettingsRepositoryTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private class FakeDataStore(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val next = transform(state.value)
            state.value = next
            return next
        }
    }

    private class FailingDataStore(private val error: Exception = IOException("disk gone")) : DataStore<Preferences> {
        override val data: Flow<Preferences> = flow { throw error }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = throw error
    }

    @Test
    fun datastoreReadFailureFallsBackToDefaultsInsteadOfCrashing() = runBlocking {
        val repo = SettingsRepository(ctx, storeOverride = FailingDataStore())

        assertNull(repo.folderUri.first())
        assertNull(repo.debugFolderPath.first())
        assertNull(repo.anilistToken.first())
        assertNull(repo.anilistSession.first())
        assertNull(repo.pendingUpdate.first())
        assertFalse(repo.includePrereleases.first())
        assertFalse(repo.migrateLegacyAniListToken())
    }

    @Test(expected = IllegalStateException::class)
    fun nonIoFailureStillPropagates() {
        runBlocking {
            val repo = SettingsRepository(ctx, storeOverride = FailingDataStore(IllegalStateException("bug")))
            repo.folderUri.first()
        }
    }

    @Test
    fun normalStoreStillMapsValues() = runBlocking {
        val repo = SettingsRepository(ctx, storeOverride = FakeDataStore())
        repo.setIncludePrereleases(true)
        assertTrue(repo.includePrereleases.first())

        assertFalse(repo.localOnly.first())
        repo.setLocalOnly(true)
        assertTrue(repo.localOnly.first())
    }
}
