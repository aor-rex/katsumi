package dev.katsumi.data.anilist

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts the AniList OAuth token at rest.
 *
 * Stored form is [TokenCipher.PREFIX] + base64(iv || ciphertext). A value
 * without the prefix is a plaintext token written by an older build: [decrypt]
 * still returns it (so the upgrade never signs anyone out) and
 * `SettingsRepository.migrateLegacyAniListToken()` rewrites it encrypted.
 */
interface TokenCipher {
    /** Stored form for [plain], or null when encryption failed (plaintext is never returned). */
    fun encrypt(plain: String): String?

    /** Plaintext for a stored value; null when an encrypted value cannot be decrypted. */
    fun decrypt(stored: String): String?

    companion object {
        const val PREFIX = "enc:v1:"

        fun isEncrypted(stored: String): Boolean = stored.startsWith(PREFIX)
    }
}

/**
 * AES-256-GCM: fresh 12-byte IV per encryption, 128-bit tag. Pure JVM (no
 * Android types) so the round-trip is unit-tested; the key comes from the
 * Android Keystore in the app ([AniListTokenCipher]).
 */
class AesGcmTokenCipher(
    private val key: () -> SecretKey,
    private val random: SecureRandom = SecureRandom(),
) : TokenCipher {

    override fun encrypt(plain: String): String? = runCatching {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, iv))
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        TokenCipher.PREFIX + Base64.getEncoder().encodeToString(iv + body)
    }.getOrNull()

    override fun decrypt(stored: String): String? {
        if (!TokenCipher.isEncrypted(stored)) return stored
        return runCatching {
            val raw = Base64.getDecoder().decode(stored.removePrefix(TokenCipher.PREFIX))
            require(raw.size > IV_BYTES) { "ciphertext too short" }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, raw, 0, IV_BYTES))
            String(cipher.doFinal(raw, IV_BYTES, raw.size - IV_BYTES), Charsets.UTF_8)
        }.getOrNull()
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}

/**
 * App default: an AES-256-GCM key generated once inside AndroidKeyStore and
 * never exported. No user authentication is required so the background drain
 * worker can decrypt the token too.
 */
object AniListTokenCipher {
    private const val KEYSTORE = "AndroidKeyStore"
    const val KEY_ALIAS = "katsumi_anilist_token_v1"

    fun create(): TokenCipher = AesGcmTokenCipher(key = { loadOrCreateKey() })

    @Synchronized
    private fun loadOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }
}
