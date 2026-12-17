package dev.katsumi.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import app.cash.quickjs.QuickJs
import dev.katsumi.parser.ParsedMedia
import dev.katsumi.parser.Parsium
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class MediaFile(
    val uri: Uri,
    val name: String,
    val size: Long,
    val breadcrumbs: String,
    val parsed: ParsedMedia,
)

object Scanner {
    /** Logcat tag for per-file parse results (debug builds only). See docs/parser-eval.md. */
    const val PARSE_LOG_TAG = "KatsumiParse"

    /** docs/spec.md: video extensions are mkv, mp4, webm, avi, m4v. */
    internal val VIDEO_EXTS = ParsedMedia.VIDEO_EXTENSIONS

    suspend fun scan(ctx: Context, treeUri: Uri): List<MediaFile> = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(ctx, treeUri) ?: return@withContext emptyList()
        withParser { parser ->
            val out = mutableListOf<MediaFile>()
            val rootName = root.name.orEmpty().ifBlank { null }
            walk(root, rootName, "", out, ctx, parser)
            out.sortedWith(compareBy({ it.breadcrumbs }, { naturalKey(it.name) }))
        }
    }

    /** Filesystem-path scan, used by the debug-only seed hook (no SAF picker needed). */
    suspend fun scanPath(ctx: Context, root: File): List<MediaFile> = withContext(Dispatchers.IO) {
        if (!root.isDirectory) return@withContext emptyList()
        withParser { parser ->
            val out = mutableListOf<MediaFile>()
            val rootName = root.name.ifBlank { null }
            walkDir(root, rootName, "", out, ctx, parser)
            out.sortedWith(compareBy({ it.breadcrumbs }, { naturalKey(it.name) }))
        }
    }

    private inline fun <T> withParser(block: (Parsium) -> T): T {
        val qjs = QuickJs.create()
        try {
            val parser = Parsium { script -> qjs.evaluate(script) }
            return block(parser)
        } finally {
            qjs.close()
        }
    }

    private fun walk(
        dir: DocumentFile,
        rootName: String?,
        trail: String,
        out: MutableList<MediaFile>,
        ctx: Context,
        parser: Parsium,
    ) {
        val kids = try { dir.listFiles() } catch (_: Exception) { return }
        for (kid in kids) {
            if (kid.isDirectory) {
                walk(
                    kid,
                    rootName,
                    if (trail.isEmpty()) kid.name.orEmpty() else "$trail / ${kid.name}",
                    out,
                    ctx,
                    parser,
                )
            } else if (kid.isFile && isVideoName(kid.name.orEmpty())) {
                val name = kid.name.orEmpty()
                val rel = if (trail.isEmpty()) name else trail.split(" / ").joinToString("/") + "/" + name
                val parsePath = listOfNotNull(rootName, rel).joinToString("/")
                val parsed = parser.parsePath(parsePath)
                logParse(ctx, parsePath, parsed)
                out += MediaFile(kid.uri, name, kid.length(), trail, parsed)
            }
        }
    }

    private fun walkDir(
        dir: File,
        rootName: String?,
        trail: String,
        out: MutableList<MediaFile>,
        ctx: Context,
        parser: Parsium,
    ) {
        val kids = try { dir.listFiles() } catch (_: Exception) { null } ?: return
        for (kid in kids.sortedBy { it.name }) {
            if (kid.isDirectory) {
                walkDir(
                    kid,
                    rootName,
                    if (trail.isEmpty()) kid.name else "$trail / ${kid.name}",
                    out,
                    ctx,
                    parser,
                )
            } else if (kid.isFile && isVideoName(kid.name)) {
                val name = kid.name
                val rel = if (trail.isEmpty()) name else trail.split(" / ").joinToString("/") + "/" + name
                val parsePath = listOfNotNull(rootName, rel).joinToString("/")
                val parsed = parser.parsePath(parsePath)
                logParse(ctx, parsePath, parsed)
                out += MediaFile(Uri.fromFile(kid), name, kid.length(), trail, parsed)
            }
        }
    }

    internal fun isVideoName(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in VIDEO_EXTS

    internal fun isDebuggable(ctx: Context): Boolean =
        (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    /**
     * Debug builds log one line per parsed file:
     * `KatsumiParse: <path> -> title=... season=... episode=... resolution=... group=...` (null as `-`).
     */
    internal fun logParse(ctx: Context, path: String, parsed: ParsedMedia) {
        if (isDebuggable(ctx)) {
            Log.d(PARSE_LOG_TAG, "$path -> ${parsed.fields()}")
        }
    }

    /** Pads digit runs so Episode 2 sorts before Episode 15. */
    internal fun naturalKey(name: String): String =
        Regex("\\d+").replace(name.lowercase()) { it.value.padStart(8, '0') }
}
