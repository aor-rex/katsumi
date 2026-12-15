package dev.katsumi.parsereval

import dev.katsumi.parser.JsScript
import dev.katsumi.parser.ParsedMedia
import dev.katsumi.parser.Parsium
import org.graalvm.polyglot.Context
import java.io.File
import kotlin.system.exitProcess

private const val DEFAULT_CORPUS = "parser-eval/corpus.tsv"

private data class Row(
    val lineNo: Int,
    val path: String,
    val expected: ParsedMedia,
    val review: Boolean,
)

fun main(args: Array<String>) {
    val corpusArg = args.firstOrNull { it.startsWith("--corpus=") }
        ?.substringAfter("--corpus=")
        ?.takeIf { it.isNotBlank() }
        ?: DEFAULT_CORPUS
    val cwd = File("").absoluteFile
    val corpusFile = File(corpusArg).let { if (it.isAbsolute) it else File(cwd, corpusArg) }

    if (!corpusFile.isFile) {
        System.err.println("parserEval: corpus not found: ${corpusFile.path} (cwd=${cwd.path})")
        exitProcess(2)
    }

    val rows = try {
        parseCorpus(corpusFile)
    } catch (e: Exception) {
        System.err.println("parserEval: cannot read corpus ${corpusFile.path}: ${e.message}")
        exitProcess(2)
    }

    println("Katsumi parser evaluation gate")
    println("Parser:  ${Parsium.VERSION}")
    println("Corpus:  $corpusArg -> ${corpusFile.canonicalPath} (cwd=$cwd)")
    println("Rows:    ${rows.size} (strict=${rows.count { !it.review }}, review=${rows.count { it.review }})")
    println()

    var passed = 0
    var failed = 0
    var reviewed = 0
    val robustnessFailures = mutableListOf<String>()

    Context.newBuilder("js").allowAllAccess(false).build().use { ctx ->
        val js = JsScript { script ->
            val value = ctx.eval("js", script)
            if (value != null && value.isString) value.asString() else null
        }
        val parser = Parsium(js)

        for (row in rows) {
            val parsed: ParsedMedia? = try {
                parser.parsePath(row.path)
            } catch (t: Throwable) {
                robustnessFailures += "line ${row.lineNo}: parse threw ${t::class.java.simpleName}: ${t.message}"
                null
            }
            if (parsed == null) {
                failed++
                println("FAIL   ${row.path} | parsed: <threw> | expected: ${row.expected.fields()}")
                continue
            }

            // AC-5.3: same input twice must give identical output.
            val again = try {
                parser.parsePath(row.path)
            } catch (t: Throwable) {
                robustnessFailures += "line ${row.lineNo}: second parse threw ${t::class.java.simpleName}"
                null
            }
            if (again != parsed) {
                robustnessFailures += "line ${row.lineNo}: non-deterministic parse for '${row.path}'"
            }

            val ok = parsed == row.expected
            val label = when {
                row.review -> "REVIEW"
                ok -> "PASS  "
                else -> "FAIL  "
            }
            println("$label ${row.path} | parsed: ${parsed.fields()} | expected: ${row.expected.fields()}")
            if (!ok && !row.review) {
                println("       mismatch: ${describeMismatch(parsed, row.expected)}")
            }
            when {
                row.review -> reviewed++
                ok -> passed++
                else -> failed++
            }
        }

        // AC-5.1/AC-5.2: deterministic truncation fuzz + empty/whitespace/10 KB.
        var fuzzChecks = 0
        fun probe(input: String, label: String) {
            fuzzChecks++
            try {
                val result = parser.parsePath(input)
                // touch every field; any exception counts as a robustness failure
                result.title.length
                result.season
                result.episode
                // parsed twice: identical output required (determinism, AC-5.3)
                val again = parser.parsePath(input)
                if (again != result && robustnessFailures.size < 20) {
                    robustnessFailures += "$label non-deterministic parse"
                }
            } catch (t: Throwable) {
                if (robustnessFailures.size < 20) {
                    robustnessFailures += "$label threw ${t::class.java.simpleName}: ${t.message}"
                }
            }
        }
        for (row in rows) {
            val path = row.path
            for (len in 1..path.length) probe(path.substring(0, len), "prefix(${row.lineNo},$len)")
        }
        probe("", "empty")
        probe("   ", "whitespace")
        probe("x".repeat(10240), "10KB-plain")
        probe("[Group] " + "Show - ".repeat(1500) + "01.mkv", "10KB-structured")
    }

    val strictTotal = rows.count { !it.review }
    println()
    println("Robustness: ${if (robustnessFailures.isEmpty()) "PASS" else "FAIL"} " +
        "(prefix fuzz, empty, whitespace, 10 KB; no throws, deterministic)")
    robustnessFailures.take(20).forEach { println("  robustness: $it") }
    println("Summary: $passed/$strictTotal passed, $failed failed, $reviewed review")
    val okAll = failed == 0 && robustnessFailures.isEmpty() && passed == strictTotal
    println(if (okAll) "RESULT: PASS" else "RESULT: FAIL")
    exitProcess(if (okAll) 0 else 1)
}

private fun describeMismatch(parsed: ParsedMedia, expected: ParsedMedia): String {
    val diffs = mutableListOf<String>()
    if (parsed.title != expected.title) diffs += "title parsed='${parsed.title}' expected='${expected.title}'"
    if (parsed.season != expected.season) diffs += "season parsed=${parsed.season} expected=${expected.season}"
    if (parsed.episode != expected.episode) diffs += "episode parsed=${parsed.episode} expected=${expected.episode}"
    if (parsed.resolution != expected.resolution) {
        diffs += "resolution parsed=${parsed.resolution ?: "-"} expected=${expected.resolution ?: "-"}"
    }
    if (parsed.group != expected.group) {
        diffs += "group parsed=${parsed.group ?: "-"} expected=${expected.group ?: "-"}"
    }
    return diffs.joinToString("; ")
}

/**
 * Corpus: UTF-8 TSV, header `path title season episode resolution group`
 * (+ optional 7th column `mode`: `strict` (default) or `review`).
 * Paths are kept verbatim (no trimming); empty resolution/group = null.
 */
private fun parseCorpus(file: File): List<Row> {
    val rows = ArrayList<Row>()
    var lineNo = 0
    file.forEachLine(Charsets.UTF_8) { rawLine ->
        lineNo++
        var line = rawLine
        if (lineNo == 1 && line.startsWith("\uFEFF")) line = line.removePrefix("\uFEFF")
        line = line.removeSuffix("\r")
        if (line.isBlank()) return@forEachLine
        val cols = line.split('\t')
        if (cols.size < 6) {
            throw IllegalArgumentException("line $lineNo: expected at least 6 tab-separated columns, got ${cols.size}")
        }
        if (cols[0] == "path" && cols[1] == "title") return@forEachLine
        val season = cols[2].trim().toIntOrNull()
            ?: throw IllegalArgumentException("line $lineNo: bad season '${cols[2]}'")
        val episode = cols[3].trim().toIntOrNull()
            ?: throw IllegalArgumentException("line $lineNo: bad episode '${cols[3]}'")
        val mode = cols.getOrNull(6)?.trim()?.lowercase().orEmpty()
        rows += Row(
            lineNo = lineNo,
            path = cols[0],
            expected = ParsedMedia(
                title = cols[1],
                season = season,
                episode = episode,
                resolution = cols[4].ifEmpty { null },
                group = cols[5].ifEmpty { null },
            ),
            review = mode == "review",
        )
    }
    return rows
}
