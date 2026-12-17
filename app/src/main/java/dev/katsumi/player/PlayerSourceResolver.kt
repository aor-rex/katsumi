package dev.katsumi.player

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * Turns a SAF `content://` file (or a debug `file://` path) into something
 * libmpv can open.
 *
 * Wave 3 fd spike: this mpv build has no content-resolver bridge of its own,
 * but libmpv registers the `fd://` protocol (verified in `libmpv.so`). So the
 * primary path is:
 *   contentResolver.openFileDescriptor(uri, "r") -> "fd://<fd>"
 * and the [ParcelFileDescriptor] is kept open by [ResolvedSource] until the
 * player stops with it. When no descriptor can be opened, the file is copied
 * into the cache directory and its path is played instead (fallback).
 */
class PlayerSourceResolver(
    private val contentResolver: ContentResolver,
    private val cacheDir: File,
    private val openFd: (Uri) -> ParcelFileDescriptor? = { contentResolver.openFileDescriptor(it, "r") },
    private val openStream: (Uri) -> InputStream? = { contentResolver.openInputStream(it) },
) {
    /** One resolved playback source; close it when playback of that file ends. */
    class ResolvedSource(
        val source: String,
        private val descriptor: ParcelFileDescriptor? = null,
        val viaFd: Boolean = descriptor != null,
        val copiedFile: File? = null,
    ) : AutoCloseable {
        override fun close() {
            runCatching { descriptor?.close() }
        }
    }

    fun resolve(uri: Uri): ResolvedSource {
        if (uri.scheme == null || uri.scheme == "file") {
            val path = uri.path
            if (!path.isNullOrBlank()) return ResolvedSource(path)
        }
        val pfd = runCatching { openFd(uri) }.getOrNull()
        if (pfd != null) return ResolvedSource("fd://${pfd.fd}", descriptor = pfd)
        return copyToCache(uri)
    }

    /** Fallback: copy the stream into cacheDir so mpv gets a plain path. */
    fun copyToCache(uri: Uri): ResolvedSource {
        val dir = File(cacheDir, "player").apply { mkdirs() }
        val name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "media.bin"
        val out = File(dir, "${sha1(uri.toString()).take(16)}-${name.replace('/', '_')}")
        if (!out.exists() || out.length() == 0L) {
            val input = openStream(uri)
                ?: throw IllegalStateException("Cannot open $uri")
            input.use { ins -> out.outputStream().use { outs -> ins.copyTo(outs) } }
        }
        return ResolvedSource(out.absolutePath, copiedFile = out)
    }

    private fun sha1(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}
