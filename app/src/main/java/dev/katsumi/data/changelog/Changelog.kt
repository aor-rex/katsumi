package dev.katsumi.data.changelog

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One version's release notes from CHANGELOG.md. */
data class ChangelogEntry(val version: String, val items: List<String>)

/**
 * Parses the bundled CHANGELOG.md: `## v<version>` headings, `- ` bullets.
 * The app ships a copy of the repository changelog as an asset (see
 * `ChangelogRepository.ASSET`).
 */
object Changelog {
    private val HEADING = Regex("^##\\s+\\[?(v?)([^\\]\\s]+)")

    fun parse(markdown: String): List<ChangelogEntry> {
        val entries = mutableListOf<ChangelogEntry>()
        var version: String? = null
        var items = mutableListOf<String>()

        fun flush() {
            version?.let { entries += ChangelogEntry(it, items.toList()) }
            items = mutableListOf()
        }

        for (raw in markdown.lineSequence()) {
            val line = raw.trim()
            val heading = HEADING.find(line)
            when {
                heading != null -> {
                    flush()
                    version = heading.groupValues[2]
                }
                line.startsWith("- ") && version != null -> items += line.removePrefix("- ").trim()
            }
        }
        flush()
        return entries
    }

    /** The entry for [version] (a leading "v" on either side is ignored), or null. */
    fun entryFor(entries: List<ChangelogEntry>, version: String): ChangelogEntry? {
        val want = version.trim().removePrefix("v")
        return entries.firstOrNull { it.version.removePrefix("v") == want }
    }
}

/** Reads the bundled changelog asset. Never throws: a missing/bad asset means no entry. */
class ChangelogRepository(private val ctx: Context) {
    suspend fun entryFor(version: String): ChangelogEntry? = withContext(Dispatchers.IO) {
        runCatching {
            val markdown = ctx.assets.open(ASSET).bufferedReader().use { it.readText() }
            Changelog.entryFor(Changelog.parse(markdown), version)
        }.getOrNull()
    }

    companion object {
        /** Copy of the repository CHANGELOG.md; keep the two in sync. */
        const val ASSET = "changelog.md"
    }
}
