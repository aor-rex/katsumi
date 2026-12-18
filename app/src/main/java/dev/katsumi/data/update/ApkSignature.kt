package dev.katsumi.data.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.security.MessageDigest

/** Reads the signing-certificate SHA-256 digests (lowercase hex) of an APK; empty when unreadable/unsigned. */
fun interface ApkSigner {
    fun signingCertSha256s(apk: File): List<String>
}

/** Android [ApkSigner] backed by [PackageManager.getPackageArchiveInfo]. */
class PackageManagerApkSigner(private val ctx: Context) : ApkSigner {
    @Suppress("DEPRECATION")
    override fun signingCertSha256s(apk: File): List<String> = runCatching {
        val pm = ctx.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
                ?: return emptyList()
            val signers = info.signingInfo?.apkContentsSigners ?: return emptyList()
            signers.map { sha256Hex(it.toByteArray()) }
        } else {
            val info = pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNATURES)
                ?: return emptyList()
            val signers = info.signatures ?: return emptyList()
            signers.map { sha256Hex(it.toByteArray()) }
        }
    }.getOrDefault(emptyList())
}

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * In-app update fingerprint gate (QA follow-up): a downloaded APK is handed to
 * the system installer only when every signer certificate is the Katsumi
 * release certificate. Anything unsigned, unreadable or signed with another
 * key (e.g. a debug key) is deleted and rejected silently — no installer
 * intent, no error UI.
 */
object UpdateSignatureGate {
    /**
     * SHA-256 of the release signing certificate
     * (DN CN=Katsumi, OU=Release, O=aor-rex), as printed by
     * `apksigner verify --print-certs` on the release workflow's APK.
     */
    const val RELEASE_CERT_SHA256 = "a2978368b47c6300154f267ba62731004a7386abe97f34857adc3e51355210a1"

    fun normalize(hex: String): String = hex.trim().replace(":", "").replace(" ", "").lowercase()

    fun isTrusted(
        certSha256s: List<String>,
        trusted: Set<String> = setOf(RELEASE_CERT_SHA256),
    ): Boolean {
        if (certSha256s.isEmpty()) return false
        val expected = trusted.map(::normalize).toSet()
        return certSha256s.all { normalize(it) in expected }
    }

    /** True only when [signer] reports at least one signer cert and all match [trusted]. */
    fun verify(
        apk: File,
        signer: ApkSigner,
        trusted: Set<String> = setOf(RELEASE_CERT_SHA256),
    ): Boolean = runCatching { isTrusted(signer.signingCertSha256s(apk), trusted) }.getOrDefault(false)

    /** Returns [apk] when it verifies; otherwise deletes it silently and returns null. */
    fun verifyOrDelete(
        apk: File?,
        signer: ApkSigner,
        trusted: Set<String> = setOf(RELEASE_CERT_SHA256),
    ): File? {
        if (apk == null) return null
        if (verify(apk, signer, trusted)) return apk
        runCatching { apk.delete() }
        return null
    }
}
