package dev.katsumi.data.changelog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * CHANGELOG.md parsing for the "what's new" dialog: version sections, their
 * bullets, and lookup by the installed version.
 */
class ChangelogTest {
    private val md = """
        # Changelog

        Intro text.

        - a bullet before any version is ignored

        ## Unreleased

        - pending thing

        ## v0.2.0-alpha

        - first
        - second

        ## [v0.1.0-alpha]

        - older
    """.trimIndent()

    @Test
    fun parsesHeadingsAndBullets() {
        val entries = Changelog.parse(md)
        assertEquals(listOf("Unreleased", "0.2.0-alpha", "0.1.0-alpha"), entries.map { it.version })
        assertEquals(listOf("pending thing"), entries[0].items)
        assertEquals(listOf("first", "second"), entries[1].items)
        assertEquals(listOf("older"), entries[2].items)
    }

    @Test
    fun entryForIgnoresTheLeadingV() {
        val entries = Changelog.parse(md)
        assertEquals("first", Changelog.entryFor(entries, "v0.2.0-alpha")?.items?.first())
        assertEquals("first", Changelog.entryFor(entries, "0.2.0-alpha")?.items?.first())
    }

    @Test
    fun missingVersionIsNull() {
        assertNull(Changelog.entryFor(Changelog.parse(md), "9.9.9"))
    }

    @Test
    fun emptyInputParsesToNothing() {
        assertEquals(emptyList<ChangelogEntry>(), Changelog.parse(""))
    }
}
