package dev.katsumi.data.update

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * QA follow-up 2: the in-app updater hands a downloaded APK to the installer
 * only when it is signed with the release certificate; any mismatch (wrong
 * key, unsigned, unreadable) is deleted and stays silent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class UpdateFingerprintTest {
    private val info = UpdateInfo("v0.2.0", "Notes", "https://dl/a.apk", "a.apk")

    private fun tempFile(name: String = "update.apk"): File =
        File.createTempFile(name.removeSuffix(".apk"), ".apk").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
            deleteOnExit()
        }

    @Test
    fun W4F1_releaseCertificatePassesInAnyHexForm() {
        assertEquals(
            UpdateSignatureGate.RELEASE_CERT_SHA256,
            UpdateSignatureGate.normalize(" ${UpdateSignatureGate.RELEASE_CERT_SHA256.uppercase()} "),
        )
        val coloned = UpdateSignatureGate.RELEASE_CERT_SHA256.chunked(2).joinToString(":")
        assertTrue(UpdateSignatureGate.isTrusted(listOf(UpdateSignatureGate.RELEASE_CERT_SHA256)))
        assertTrue(UpdateSignatureGate.isTrusted(listOf(coloned.uppercase())))
    }

    @Test
    fun W4F2_wrongMissingOrExtraSignerIsRejected() {
        assertFalse(UpdateSignatureGate.isTrusted(emptyList()))
        assertFalse(UpdateSignatureGate.isTrusted(listOf("00".repeat(32))))
        assertFalse(
            UpdateSignatureGate.isTrusted(
                listOf(UpdateSignatureGate.RELEASE_CERT_SHA256, "ab".repeat(32)),
            ),
        )
        assertTrue(UpdateSignatureGate.isTrusted(listOf("aa".repeat(32)), trusted = setOf("AA".repeat(32))))
    }

    @Test
    fun W4F3_mismatchDeletesDownloadedApkAndMatchKeepsIt() {
        val good = tempFile("good")
        val goodSigner = ApkSigner { listOf(UpdateSignatureGate.RELEASE_CERT_SHA256) }
        assertSame(good, UpdateSignatureGate.verifyOrDelete(good, goodSigner))
        assertTrue(good.exists())
        good.delete()

        val bad = tempFile("bad")
        val wrongSigner = ApkSigner { listOf("11".repeat(32)) }
        assertNull(UpdateSignatureGate.verifyOrDelete(bad, wrongSigner))
        assertFalse("rejected APK must be deleted", bad.exists())

        // An unreadable / unsigned APK (signer returns nothing) is rejected too.
        val unsigned = tempFile("unsigned")
        assertNull(UpdateSignatureGate.verifyOrDelete(unsigned, ApkSigner { emptyList() }))
        assertFalse(unsigned.exists())

        // A signer that throws is treated as unverifiable, never as trusted.
        val throwing = tempFile("throwing")
        assertNull(UpdateSignatureGate.verifyOrDelete(throwing, ApkSigner { error("unreadable") }))
        assertFalse(throwing.exists())
    }

    @Test
    fun W4F4_sha256HexMatchesKnownVectors() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            sha256Hex(ByteArray(0)),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            sha256Hex("abc".toByteArray(Charsets.UTF_8)),
        )
    }

    @Test
    fun W4F5_rejectedDownloadLeavesUpdateControllerIdleSilently() = runTest {
        val bad = tempFile("rejected")
        val wrongSigner = ApkSigner { listOf("22".repeat(32)) }
        val controller = UpdateController(
            scope = this,
            currentVersion = "0.1.0",
            includePrereleases = { false },
            check = { _, _ -> info },
            download = { _, _ -> UpdateSignatureGate.verifyOrDelete(bad, wrongSigner) },
        )
        controller.checkNow(visible = true)
        advanceUntilIdle()
        assertEquals(UpdateUiState.Available(info), controller.state.value)

        controller.download(info)
        advanceUntilIdle()
        assertEquals(UpdateUiState.Idle, controller.state.value) // silent: no Ready, no error
        assertFalse(bad.exists())
    }

    @Test
    fun W4F6_acceptedDownloadReachesReady() = runTest {
        val good = tempFile("accepted")
        val signer = ApkSigner { listOf(UpdateSignatureGate.RELEASE_CERT_SHA256) }
        val controller = UpdateController(
            scope = this,
            currentVersion = "0.1.0",
            includePrereleases = { false },
            check = { _, _ -> info },
            download = { _, _ -> UpdateSignatureGate.verifyOrDelete(good, signer) },
        )
        controller.download(info)
        advanceUntilIdle()
        val ready = controller.state.value as UpdateUiState.Ready
        assertEquals(good.absolutePath, ready.file.absolutePath)
        assertNotNull(ready.file)
        good.delete()
    }

    @Test
    fun W4F7_installerRefusesMismatchWithoutStartingAnything() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val bad = tempFile("installer-bad")
        val wrongSigner = ApkSigner { listOf("33".repeat(32)) }

        val result = UpdateInstaller.install(app, bad, signer = wrongSigner)

        assertFalse(result)
        assertNull("no installer or settings intent may be started", shadowOf(app).nextStartedActivity)
        assertFalse(bad.exists())
    }
}
