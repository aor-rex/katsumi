package dev.katsumi.data.update

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class UpdateDownloaderTest {
    private val info = UpdateInfo(
        version = "v0.2.0",
        notes = "",
        apkUrl = "https://dl/katsumi-v0.2.0.apk",
        apkName = "katsumi-v0.2.0.apk",
    )

    private fun tempDest(): File {
        val dir = File(System.getProperty("java.io.tmpdir"), "katsumi-dl-${System.nanoTime()}")
        return File(dir, info.apkName)
    }

    @Test
    fun W4U6_downloadsApkBytesAndReportsProgress() = runTest {
        val bytes = ByteArray(150_000) { (it % 251).toByte() }
        val engine = MockEngine { respond(bytes, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, bytes.size.toString())) }
        val http = HttpClient(engine) { expectSuccess = false }
        val progress = mutableListOf<Float>()
        val dest = tempDest()
        val file = UpdateDownloader(http).download(info, dest) { progress += it }
        assertNotNull(file)
        assertArrayEquals(bytes, file!!.readBytes())
        assertTrue(progress.isNotEmpty())
        assertEquals(1f, progress.last()!!, 0.0f)
    }

    @Test
    fun W4U7_failedDownloadReturnsNullAndLeavesNoFile() = runTest {
        val badStatus = HttpClient(MockEngine { respond("nope", HttpStatusCode.NotFound) }) { expectSuccess = false }
        val dest = tempDest()
        assertNull(UpdateDownloader(badStatus).download(info, dest))
        assertFalse(dest.exists())

        val offline = HttpClient(MockEngine { throw IOException("offline") }) { expectSuccess = false }
        val dest2 = tempDest()
        assertNull(UpdateDownloader(offline).download(info, dest2))
        assertFalse(dest2.exists())
    }
}
