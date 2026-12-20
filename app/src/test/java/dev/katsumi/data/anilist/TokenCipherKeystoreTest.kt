package dev.katsumi.data.anilist

import java.security.InvalidAlgorithmParameterException
import java.security.AlgorithmParameters
import java.security.Key
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.spec.AlgorithmParameterSpec
import javax.crypto.Cipher
import javax.crypto.CipherSpi
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Regression for Rex's v0.1.0-alpha device report ("AniList sign-in failed").
 *
 * AndroidKeyStore AES keys are randomized-encryption keys by default: they
 * refuse a caller-supplied IV on ENCRYPT_MODE with
 * InvalidAlgorithmParameterException. The other TokenEncryptionTest cases use a
 * plain-JVM SecretKeySpec, which has no such rule, so the failure was invisible.
 *
 * This test registers a JCE provider that applies the AndroidKeyStore rule
 * (caller IV on encrypt -> refused; no IV on encrypt -> the cipher picks a
 * random one and exposes it through Cipher.getIV()), then runs the app's own
 * AesGcmTokenCipher against it. It fails if encrypt passes its own IV to
 * Cipher.init(ENCRYPT_MODE, ...) or swallows the failure into null.
 */
class TokenCipherKeystoreTest {

    private val provider = StrictGcmProvider()

    @Before
    fun installProvider() {
        StrictGcmProvider.reset()
        Security.insertProviderAt(provider, 1)
    }

    @After
    fun removeProvider() {
        Security.removeProvider(StrictGcmProvider.NAME)
    }

    private fun cipher(): AesGcmTokenCipher =
        AesGcmTokenCipher(key = { SecretKeySpec(ByteArray(32) { 7 }, "AES") })

    @Test
    fun W4E6_encryptLetsTheKeystoreChooseTheIvAndRoundTrips() {
        val c = cipher()
        val token = "anilist-secret-token-123"

        val stored = c.encrypt(token)

        val touchedStrictProvider = StrictGcmProvider.callerIvAttempts + StrictGcmProvider.randomIvInits
        assertTrue(
            "The strict keystore-like provider was never used; test cannot see the bug",
            touchedStrictProvider > 0,
        )
        assertEquals(
            "encrypt handed a caller-supplied IV to ENCRYPT_MODE; AndroidKeyStore refuses this on real phones",
            0,
            StrictGcmProvider.callerIvAttempts,
        )
        assertNotNull(
            "encrypt returned null (caller-IV refusal swallowed) — this is the 'AniList sign-in failed' bug",
            stored,
        )
        assertTrue(stored!!.startsWith(TokenCipher.PREFIX))
        assertEquals(token, c.decrypt(stored))

        // Fresh IV per encryption: the cipher (not the caller) picks it.
        val second = c.encrypt(token)
        assertNotNull(second)
        assertNotEquals(stored, second)
        assertEquals(token, c.decrypt(second!!))
    }

    /**
     * Mimics an AndroidKeyStore AES-256-GCM key: refuses caller-provided IVs on
     * encryption (randomized encryption required, the default), allows them on
     * decryption, and exposes the generated IV via getIV().
     */
    class StrictGcmProvider : Provider(NAME, 1.0, "AndroidKeyStore-like GCM rules for tests") {
        init {
            put("Cipher.AES/GCM/NoPadding", StrictGcmSpi::class.java.name)
        }

        class StrictGcmSpi : CipherSpi() {
            private val delegate: Cipher = Cipher.getInstance("AES/GCM/NoPadding", "SunJCE")

            override fun engineSetMode(mode: String) = Unit
            override fun engineSetPadding(padding: String) = Unit
            override fun engineGetBlockSize(): Int = delegate.blockSize
            override fun engineGetOutputSize(inputLen: Int): Int = delegate.getOutputSize(inputLen)
            override fun engineGetIV(): ByteArray = delegate.iv
            override fun engineGetParameters(): AlgorithmParameters = delegate.parameters

            override fun engineInit(opmode: Int, key: Key, random: SecureRandom?) {
                handleInit(opmode, key, null, random)
            }

            override fun engineInit(opmode: Int, key: Key, params: AlgorithmParameterSpec?, random: SecureRandom?) {
                handleInit(opmode, key, params, random)
            }

            override fun engineInit(opmode: Int, key: Key, params: AlgorithmParameters?, random: SecureRandom?) {
                delegate.init(opmode, key, params, random)
            }

            private fun handleInit(opmode: Int, key: Key, params: AlgorithmParameterSpec?, random: SecureRandom?) {
                if (opmode == Cipher.ENCRYPT_MODE) {
                    if (params is GCMParameterSpec) {
                        callerIvAttempts++
                        throw InvalidAlgorithmParameterException(
                            "Caller-provided IV not permitted on encryption for a randomized AndroidKeyStore key",
                        )
                    }
                    randomIvInits++
                    val rng = random ?: SecureRandom()
                    val iv = ByteArray(12).also(rng::nextBytes)
                    delegate.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv), rng)
                } else {
                    delegate.init(opmode, key, params, random)
                }
            }

            override fun engineUpdate(input: ByteArray, inputOffset: Int, inputLen: Int): ByteArray =
                delegate.update(input, inputOffset, inputLen)

            override fun engineUpdate(input: ByteArray, inputOffset: Int, inputLen: Int, output: ByteArray, outputOffset: Int): Int =
                delegate.update(input, inputOffset, inputLen, output, outputOffset)

            override fun engineDoFinal(input: ByteArray, inputOffset: Int, inputLen: Int): ByteArray =
                delegate.doFinal(input, inputOffset, inputLen)

            override fun engineDoFinal(input: ByteArray, inputOffset: Int, inputLen: Int, output: ByteArray, outputOffset: Int): Int =
                delegate.doFinal(input, inputOffset, inputLen, output, outputOffset)
        }

        companion object {
            const val NAME = "KatsumiStrictKeystoreGCM"
            @Volatile var callerIvAttempts = 0
            @Volatile var randomIvInits = 0

            fun reset() {
                callerIvAttempts = 0
                randomIvInits = 0
            }
        }
    }
}
