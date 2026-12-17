package dev.katsumi.parser

import java.util.Locale

/**
 * Result of Katsumi's parser pipeline for one video file.
 *
 * [resolution] and [group] are null when absent; [season] and [episode] are
 * 1-based and always present.
 */
data class ParsedMedia(
    val title: String,
    val season: Int,
    val episode: Int,
    val resolution: String?,
    val group: String?,
) {
    /** Stable `key=value` rendering shared by the logcat line and the evaluator. */
    fun fields(): String =
        "title=$title season=$season episode=$episode " +
            "resolution=${resolution ?: "-"} group=${group ?: "-"}"

    companion object {
        /** The five video extensions from docs/spec.md (authoritative). */
        val VIDEO_EXTENSIONS: Set<String> = setOf("mkv", "mp4", "webm", "avi", "m4v")
    }
}

/** Minimal JS engine seam: QuickJS on Android, GraalJS in the JVM evaluator. */
fun interface JsScript {
    fun eval(script: String): Any?
}

/** Raw fields read from the vendored Parsium bundle before Katsumi's wrapper rules. */
data class RawParse(
    val title: String,
    val seasons: List<Int>,
    val episodes: List<Int>,
    val resolution: String,
    val group: String,
)

/**
 * Parsium running on an injected JS engine, plus Katsumi's path-aware wrapper
 * (parent-folder fallback, season folders, bracket balancing, 1-based defaults).
 *
 * Input is a relative path as the scanner sees it: `Folder/Sub folder/file.mkv`
 * with `/` separators, path included verbatim (no trimming). Only the filename
 * and folder names are consulted; media contents are never read.
 */
class Parsium(private val js: JsScript) {

    init {
        js.eval(BUNDLE)
    }

    fun rawParse(fileName: String): RawParse {
        val script = "(function(){try{var r=Parsium.parse(" + jsQuote(fileName) + ");" +
            "var s=(r.seasons||[]).map(function(x){return String(x)});" +
            "var e=(r.episodes||[]).map(function(x){return String(x)});" +
            "return JSON.stringify([r.title==null?'':String(r.title)," +
            "s.join(','),e.join(',')," +
            "r.resolution==null?'':String(r.resolution)," +
            "r.releaseGroup==null?'':String(r.releaseGroup)]);" +
            "}catch(err){return JSON.stringify(['','','','','']);}})()"
        val out = parseJsonStringArray(js.eval(script) as? String ?: "")
        if (out == null || out.size < 5) return RawParse("", emptyList(), emptyList(), "", "")
        return RawParse(
            title = out[0],
            seasons = intList(out[1]),
            episodes = intList(out[2]),
            resolution = out[3],
            group = out[4],
        )
    }

    /** Full Katsumi parse for one path relative to the scan root. */
    fun parsePath(path: String): ParsedMedia {
        val segments = path.split('/').filter { it.isNotEmpty() }
        val fileName = segments.lastOrNull() ?: path
        val folders = if (segments.size > 1) segments.dropLast(1) else emptyList()
        return compose(fileName, folders, rawParse(fileName))
    }

    private fun compose(fileName: String, folders: List<String>, raw: RawParse): ParsedMedia {
        val rawTitle = raw.title.trim()
        val resolution = raw.resolution.trim().lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
        val group = balanceBrackets(raw.group.trim()).takeIf { it.isNotEmpty() }

        // Folder signals, nearest ancestor first. Season markers never act as titles.
        val folderSeason = folders.asReversed().firstNotNullOfOrNull { f ->
            SEASON_DIR.matchEntire(f.trim())?.groupValues?.get(1)?.toIntOrNull()
        }
        val folderTitle = folders.asReversed().firstNotNullOfOrNull { f ->
            if (SEASON_DIR.matches(f.trim())) null
            else cleanFolderTitle(f).takeIf { it.isNotEmpty() }
        }

        // Bare numeric stem ("03.mkv", "123456.mkv"): the number is the episode,
        // and the title comes from the folder (AC-3.2 / AC-3.3).
        val stem = fileName.substringBeforeLast('.', fileName).trim()
        val numericStem = if (DIGITS.matches(stem)) stem.toIntOrNull() else null

        val titleHasLetter = rawTitle.any { it.isLetter() }
        val titleHasAlnum = rawTitle.any { it.isLetterOrDigit() }
        val rawTitleUsable = titleHasLetter && titleHasAlnum && numericStem == null

        val title = if (rawTitleUsable) {
            rawTitle
        } else {
            folderTitle
                ?: rawTitle.takeIf { it.any { ch -> ch.isLetter() } }
                ?: UNKNOWN_TITLE
        }

        val season = raw.seasons.firstOrNull() ?: folderSeason ?: 1
        val episode = raw.episodes.firstOrNull() ?: numericStem ?: 1

        return ParsedMedia(
            title = title.trim(),
            season = season,
            episode = episode,
            resolution = resolution,
            group = group,
        )
    }

    private fun cleanFolderTitle(folder: String): String =
        folder.trim().replace(VIDEO_EXT_SUFFIX, "").trim()

    /** Raw Parsium can drop a closing bracket from nested release groups. */
    private fun balanceBrackets(value: String): String {
        var out = value
        for ((open, close) in BRACKET_PAIRS) {
            val missing = out.count { it == open } - out.count { it == close }
            if (missing > 0) out += close.toString().repeat(missing)
        }
        return out
    }

    private fun intList(csv: String): List<Int> =
        if (csv.isBlank()) emptyList() else csv.split(',').mapNotNull { it.trim().toIntOrNull() }

    companion object {
        /** Pinned parser identity (see third_party/parsium/README.md). */
        const val VERSION = "parsium-media 1.1.1 (vendored, commit 4f5250a3f623ee96b83186c677c161573a7d23d6)"

        const val UNKNOWN_TITLE = "Unknown"

        private const val RESOURCE = "/dev/katsumi/parser/parsium.js"
        private val BUNDLE: String by lazy {
            Parsium::class.java.getResourceAsStream(RESOURCE)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                ?: error("Missing parser bundle resource $RESOURCE")
        }

        private val DIGITS = Regex("^\\d+$")
        private val SEASON_DIR = Regex("(?i)^season\\s*0*(\\d+)$")
        private val VIDEO_EXT_SUFFIX = Regex("(?i)\\.(mkv|mp4|webm|avi|m4v)$")
        private val BRACKET_PAIRS = listOf('[' to ']', '(' to ')', '{' to '}')

        internal fun jsQuote(s: String): String {
            val sb = StringBuilder("\"")
            for (ch in s) {
                when {
                    ch == '\\' -> sb.append("\\\\")
                    ch == '"' -> sb.append("\\\"")
                    ch == '\n' -> sb.append("\\n")
                    ch == '\r' -> sb.append("\\r")
                    ch == '\t' -> sb.append("\\t")
                    ch == '\u2028' -> sb.append("\\u2028")
                    ch == '\u2029' -> sb.append("\\u2029")
                    ch < ' ' -> sb.append("\\u").append(String.format(Locale.ROOT, "%04x", ch.code))
                    else -> sb.append(ch)
                }
            }
            sb.append('"')
            return sb.toString()
        }

        /** Parses a JSON array of strings (what the JS bridge returns). */
        internal fun parseJsonStringArray(json: String): List<String>? {
            var i = 0
            val n = json.length
            fun skipWs() {
                while (i < n && json[i].isWhitespace()) i++
            }
            skipWs()
            if (i >= n || json[i] != '[') return null
            i++
            val out = ArrayList<String>()
            skipWs()
            if (i < n && json[i] == ']') return out
            while (true) {
                skipWs()
                if (i >= n || json[i] != '"') return null
                i++
                val sb = StringBuilder()
                var closed = false
                while (i < n) {
                    val c = json[i++]
                    if (c == '"') {
                        closed = true
                        break
                    }
                    if (c == '\\') {
                        if (i >= n) return null
                        when (val esc = json[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > n) return null
                                val code = json.substring(i, i + 4).toIntOrNull(16) ?: return null
                                i += 4
                                sb.append(code.toChar())
                            }
                            else -> sb.append(esc)
                        }
                    } else {
                        sb.append(c)
                    }
                }
                if (!closed) return null
                out.add(sb.toString())
                skipWs()
                if (i < n && json[i] == ',') {
                    i++
                    continue
                }
                if (i < n && json[i] == ']') return out
                return null
            }
        }
    }
}
