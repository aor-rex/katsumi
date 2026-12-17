package dev.katsumi.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wave 4 version compare: tagName vs VERSION_NAME. */
class VersionCompareTest {
    @Test
    fun W4V1_numericCoreComparisonAndVPrefix() {
        assertTrue(UpdateVersion.isNewer("0.2.0", "0.1.0-alpha"))
        assertTrue(UpdateVersion.isNewer("v0.2.0", "0.1.0"))
        assertTrue(UpdateVersion.isNewer("0.2.0", "v0.2.0") .not())
        assertEquals(0, UpdateVersion.compare("v1.2.3", "1.2.3"))
        assertEquals(0, UpdateVersion.compare("1.2", "1.2.0"))
        assertTrue(UpdateVersion.isNewer("1.2.1", "1.2"))
        assertFalse(UpdateVersion.isNewer("0.1.0", "0.1.0"))
        assertFalse(UpdateVersion.isNewer("0.0.9", "0.1.0"))
        // numeric, not lexical: 0.10 > 0.9
        assertTrue(UpdateVersion.isNewer("0.10.0", "0.9.0"))
        assertTrue(UpdateVersion.compare("0.10.0", "0.9.9") > 0)
    }

    @Test
    fun W4V2_prereleaseOrdering() {
        assertTrue(UpdateVersion.isNewer("1.0.0", "1.0.0-rc.1"))
        assertFalse(UpdateVersion.isNewer("1.0.0-rc.1", "1.0.0"))
        assertTrue(UpdateVersion.isNewer("1.0.0-rc.2", "1.0.0-rc.1"))
        assertTrue(UpdateVersion.isNewer("1.0.0-beta", "1.0.0-alpha"))
        assertTrue(UpdateVersion.isNewer("1.0.0-alpha.1", "1.0.0-alpha"))
        assertFalse(UpdateVersion.isNewer("1.0.0-1", "1.0.0-alpha")) // numeric < alphanumeric
        assertTrue(UpdateVersion.isNewer("1.0.0-alpha", "1.0.0-1"))
        assertTrue(UpdateVersion.isNewer("0.2.0-beta", "0.1.0"))
        assertTrue(UpdateVersion.isPrerelease("0.2.0-beta"))
        assertTrue(UpdateVersion.isPrerelease("v1.0.0-rc.1"))
        assertFalse(UpdateVersion.isPrerelease("v1.0.0"))
        // build metadata ignored
        assertEquals(0, UpdateVersion.compare("1.0.0+build5", "1.0.0+build9"))
    }

    @Test
    fun W4V3_malformedInputNeverThrows() {
        assertTrue(UpdateVersion.isNewer("1.0.0", ""))
        assertTrue(UpdateVersion.isNewer("1.0.0", "not-a-version"))
        assertTrue(UpdateVersion.isNewer("0.0.1", "abc"))
        assertTrue(UpdateVersion.isNewer("0.0.1", "v"))
        assertEquals(0, UpdateVersion.compare("abc", "def"))
        assertFalse(UpdateVersion.isNewer("1..2", "1.0.2"))
        assertTrue(UpdateVersion.isNewer("1.2", "1.x"))
        assertTrue(UpdateVersion.isNewer("0.1.0", "0.0.0-"))
    }
}
