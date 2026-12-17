package dev.katsumi.player

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Wave 3 fd spike + fallback (Robolectric SDK 33):
 * SAF content:// -> fd://<n> with the descriptor kept open for playback;
 * when no descriptor can be opened -> local copy in cache; file:// -> path.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PlayerSourceResolverTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private fun tempDir(): File = File(ctx.cacheDir, "resolver-test-${System.nanoTime()}").apply { mkdirs() }

    private fun tempFile(bytes: ByteArray): File {
        val f = File.createTempFile("media", ".mkv", ctx.cacheDir)
        f.writeBytes(bytes)
        return f
    }

    @Test
    fun W3F1_contentUriResolvesToFdProtocolAndKeepsDescriptorOpen() {
        val backing = tempFile("video-bytes".toByteArray())
        val opened = ParcelFileDescriptor.open(backing, ParcelFileDescriptor.MODE_READ_ONLY)
        val uri = Uri.parse("content://com.android.externalstorage.documents/document/primary%3AAnime%2Fep01.mkv")
        val resolver = PlayerSourceResolver(ctx.contentResolver, tempDir(), openFd = { opened })

        val resolved = resolver.resolve(uri)
        assertEquals("fd://${opened.fd}", resolved.source)
        assertTrue(resolved.viaFd)
        assertNull(resolved.copiedFile)
        assertTrue(opened.fd >= 0)
        resolved.close()
        // closing twice is safe
        resolved.close()
    }

    @Test
    fun W3F2_fallsBackToLocalCopyWhenNoDescriptorIsAvailable() {
        val bytes = "fallback-video-bytes".toByteArray()
        val uri = Uri.parse("content://com.example.docs/document/movie.mkv")
        val cache = tempDir()
        val resolver = PlayerSourceResolver(
            ctx.contentResolver,
            cache,
            openFd = { null },
            openStream = { ByteArrayInputStream(bytes) },
        )

        val resolved = resolver.resolve(uri)
        assertFalse(resolved.viaFd)
        val copied = resolved.copiedFile
        assertNotNull(copied)
        assertTrue(copied!!.exists())
        assertEquals(copied.absolutePath, resolved.source)
        assertArrayEquals(bytes, copied.readBytes())
        assertTrue(copied.absolutePath.startsWith(File(cache, "player").absolutePath))
    }

    @Test
    fun W3F3_openDescriptorFailureFallsBackToLocalCopy() {
        val bytes = "secure-fallback".toByteArray()
        val uri = Uri.parse("content://com.example.docs/document/protected.mkv")
        val resolver = PlayerSourceResolver(
            ctx.contentResolver,
            tempDir(),
            openFd = { throw SecurityException("no permission") },
            openStream = { ByteArrayInputStream(bytes) },
        )

        val resolved = resolver.resolve(uri)
        assertFalse(resolved.viaFd)
        assertArrayEquals(bytes, resolved.copiedFile!!.readBytes())
    }

    @Test
    fun W3F4_fileUriPlaysThePathDirectly() {
        val file = tempFile("plain".toByteArray())
        val resolver = PlayerSourceResolver(ctx.contentResolver, tempDir())
        val resolved = resolver.resolve(Uri.fromFile(file))
        assertEquals(file.absolutePath, resolved.source)
        assertFalse(resolved.viaFd)
        assertNull(resolved.copiedFile)
    }
}
