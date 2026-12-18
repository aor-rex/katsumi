package dev.katsumi.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import dev.katsumi.data.anilist.AesGcmTokenCipher
import dev.katsumi.data.anilist.TokenCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.spec.SecretKeySpec

/**
 * QA follow-up 1: the AniList OAuth token is encrypted at rest (AES-256-GCM),
 * a plaintext token from an older build stays readable and is migrated in
 * place, and an encryption failure never falls back to storing plaintext.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TokenEncryptionTest {
    private lateinit var dir: File
    private lateinit var scope: CoroutineScope
    private lateinit var store: DataStore<Preferences>
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        dir = File(ctx.cacheDir, "token-enc-${System.nanoTime()}").apply { mkdirs() }
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        store = PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(dir, "test.preferences_pb") })
    }

    @After
    fun tearDown() {
        scope.cancel()
        dir.deleteRecursively()
    }

    private fun cipher(seed: Byte = 7): AesGcmTokenCipher =
        AesGcmTokenCipher(key = { SecretKeySpec(ByteArray(32) { seed }, "AES") })

    private fun repo(c: TokenCipher = cipher()): SettingsRepository =
        SettingsRepository(ctx, tokenCipher = c, storeOverride = store)

    @Test
    fun W4E1_aesGcmRoundTripsHidesPlaintextAndRejectsTampering() {
        val c = cipher()
        val token = "anilist-secret-token-123"
        val first = c.encrypt(token)
        val second = c.encrypt(token)
        assertNotNull(first)
        assertTrue(first!!.startsWith(TokenCipher.PREFIX))
        assertNotEquals(token, first)
        assertFalse(first.contains(token))
        assertNotEquals(first, second) // fresh IV per encryption
        assertEquals(token, c.decrypt(first))
        assertEquals(token, c.decrypt(second!!))

        // legacy / non-prefixed value is plaintext and read as-is
        assertEquals("plain-old-token", c.decrypt("plain-old-token"))

        // tampered ciphertext fails closed (null), never returns garbage or plaintext
        val tampered = first.dropLast(2) + (if (first.endsWith("A=")) "B=" else "A=")
        assertNull(c.decrypt(tampered))
        assertNull(c.decrypt("enc:v1:not-base64!!!"))
        assertNull(c.decrypt("enc:v1:")) // empty body
    }

    @Test
    fun W4E2_savedTokenIsCiphertextAtRestAndStillReadsBack() = runBlocking {
        val r = repo()
        val token = "anilist-secret-token-123"
        assertTrue(r.saveAniListToken(token, expiresAtMs = 9_999_999_999_000L))

        val raw = store.data.first()[ANILIST_TOKEN]!!
        assertTrue(raw.startsWith(TokenCipher.PREFIX))
        assertFalse(raw.contains(token))
        val fileBytes = File(dir, "test.preferences_pb").readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("plaintext token found in preferences file", fileBytes.contains(token))

        assertEquals(token, r.anilistToken.first())
        val session = r.anilistSession.first()!!
        assertEquals(token, session.accessToken)
        assertEquals(9_999_999_999_000L, session.expiresAtMs)
    }

    @Test
    fun W4E3_legacyPlaintextTokenStaysSignedInAndIsMigratedInPlace() = runBlocking {
        store.edit { it[ANILIST_TOKEN] = "legacy-plain-token" }
        val r = repo()

        // Before migration the user is still signed in: plaintext reads through.
        assertEquals("legacy-plain-token", r.anilistToken.first())
        assertEquals("legacy-plain-token", r.anilistSession.first()!!.accessToken)

        assertTrue(r.migrateLegacyAniListToken())
        val raw = store.data.first()[ANILIST_TOKEN]!!
        assertTrue(raw.startsWith(TokenCipher.PREFIX))
        assertFalse(raw.contains("legacy-plain-token"))
        assertEquals("legacy-plain-token", r.anilistToken.first())

        // Second call is a no-op; encrypted value untouched.
        assertFalse(r.migrateLegacyAniListToken())
        assertEquals(raw, store.data.first()[ANILIST_TOKEN])
    }

    @Test
    fun W4E4_corruptCiphertextReadsAsSignedOutWithoutCrashing() = runBlocking {
        store.edit { it[ANILIST_TOKEN] = "enc:v1:AAAA-garbage" }
        val r = repo()
        assertNull(r.anilistToken.first())
        assertNull(r.anilistSession.first())
        assertFalse(r.migrateLegacyAniListToken()) // never re-encrypts or touches ciphertext
        assertEquals("enc:v1:AAAA-garbage", store.data.first()[ANILIST_TOKEN])
    }

    @Test
    fun W4E5_encryptionFailureStoresNothingAndNeverPlaintext() = runBlocking {
        val failing = object : TokenCipher {
            override fun encrypt(plain: String): String? = null
            override fun decrypt(stored: String): String? = stored
        }
        val r = repo(failing)
        assertFalse(r.saveAniListToken("anilist-secret-token-123", expiresAtMs = null))
        assertNull(store.data.first()[ANILIST_TOKEN])
        assertNull(r.anilistToken.first())

        // A cipher that echoes plaintext back is also refused (no plaintext at rest).
        val echo = object : TokenCipher {
            override fun encrypt(plain: String): String = plain
            override fun decrypt(stored: String): String = stored
        }
        val r2 = repo(echo)
        assertFalse(r2.saveAniListToken("anilist-secret-token-123", expiresAtMs = null))
        assertNull(store.data.first()[ANILIST_TOKEN])
    }
}
