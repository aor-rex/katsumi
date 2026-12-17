package dev.katsumi.data.update

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Wave 4 update state machine (pure JVM, virtual time). */
@OptIn(ExperimentalCoroutinesApi::class)
class UpdateControllerTest {
    private val info = UpdateInfo("v0.2.0", "Notes", "https://dl/a.apk", "a.apk")

    private fun controller(
        scope: TestScope,
        currentVersion: String = "0.1.0",
        includePre: Boolean = false,
        check: suspend (String, Boolean) -> UpdateInfo?,
        download: suspend (UpdateInfo, (Float) -> Unit) -> File? = { _, _ -> null },
    ) = UpdateController(
        scope = scope,
        currentVersion = currentVersion,
        includePrereleases = { includePre },
        check = check,
        download = download,
    )

    @Test
    fun W4C1_checkFindsUpdateAndDownloadReachesReady() = runTest {
        var checkedVersion = ""
        var checkedPre = true
        val controller = controller(
            scope = this,
            includePre = true,
            check = { v, pre ->
                checkedVersion = v
                checkedPre = pre
                info
            },
            download = { _, onProgress ->
                onProgress(0.5f)
                File("katsumi-0.2.0.apk")
            },
        )
        controller.checkNow(visible = true)
        assertEquals(UpdateUiState.Checking, controller.state.value)
        advanceUntilIdle()
        assertEquals(UpdateUiState.Available(info), controller.state.value)
        assertEquals("0.1.0", checkedVersion)
        assertTrue(checkedPre)

        controller.download(info)
        assertEquals(UpdateUiState.Downloading(info, 0f), controller.state.value)
        advanceUntilIdle()
        val ready = controller.state.value as UpdateUiState.Ready
        assertEquals(info, ready.info)
        assertEquals("katsumi-0.2.0.apk", ready.file.name)
    }

    @Test
    fun W4C2_visibleCheckWithNoUpdateShowsUpToDate_silentCheckStaysIdle() = runTest {
        val c = controller(scope = this, check = { _, _ -> null })
        c.checkNow(visible = false)
        advanceUntilIdle()
        assertEquals(UpdateUiState.Idle, c.state.value)

        c.checkNow(visible = true)
        advanceUntilIdle()
        assertEquals(UpdateUiState.UpToDate, c.state.value)
        c.dismiss()
        assertEquals(UpdateUiState.Idle, c.state.value)
    }

    @Test
    fun W4C3_downloadFailureIsSilentBackToIdle() = runTest {
        val c = controller(
            scope = this,
            check = { _, _ -> info },
            download = { _, onProgress ->
                onProgress(0.3f)
                null
            },
        )
        c.checkNow()
        advanceUntilIdle()
        c.download(info)
        advanceUntilIdle()
        assertEquals(UpdateUiState.Idle, c.state.value)
    }

    @Test
    fun W4C4_showAvailableFromWorkerDoesNotOverrideDownload() = runTest {
        val c = controller(
            scope = this,
            check = { _, _ -> null },
            download = { _, _ -> File("x.apk") },
        )
        c.showAvailable(info)
        assertEquals(UpdateUiState.Available(info), c.state.value)
        c.download(info)
        advanceUntilIdle()
        assertTrue(c.state.value is UpdateUiState.Ready)
        c.showAvailable(UpdateInfo("v9.9.9", "", "u", "a"))
        assertEquals(info, (c.state.value as UpdateUiState.Ready).info)
    }
}
