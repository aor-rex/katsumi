package dev.katsumi.data.anilist

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The device-side proof the JVM tests can only simulate: a real
 * AndroidKeyStore AES-256-GCM key on an emulator or phone must encrypt,
 * store and decrypt an AniList token.
 *
 * On the pre-fix code (`Cipher.init(ENCRYPT_MODE, key, callerIv)`) this test
 * fails: the Keystore refuses a caller-supplied IV and encrypt() returns null.
 * It is the instrumented counterpart of TokenCipherKeystoreTest.W4E6.
 *
 * Run with an emulator/device attached:
 *   ./gradlew :app:connectedDebugAndroidTest
 */
@RunWith(AndroidJUnit4::class)
class TokenCipherKeystoreDeviceTest {

    @Test
    fun encryptDecryptRoundTripsOnARealAndroidKeyStoreKey() {
        val cipher = AniListTokenCipher.create()
        val token = "device-token-${System.currentTimeMillis()}"

        val stored = cipher.encrypt(token)

        assertNotNull("encrypt() returned null on a real AndroidKeyStore key", stored)
        assertTrue("stored value must carry the enc:v1 prefix", stored!!.startsWith(TokenCipher.PREFIX))
        assertEquals("decrypt must return the original token", token, cipher.decrypt(stored))

        // A second cipher instance reloads the same Keystore key: the token must
        // still decrypt after the app (or key handle) is recreated.
        assertEquals(token, AniListTokenCipher.create().decrypt(stored))
    }
}
