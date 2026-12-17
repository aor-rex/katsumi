package dev.katsumi.data.update

/**
 * Semver-ish version comparison for release tagName vs VERSION_NAME (Wave 4):
 *  - optional `v`/`V` prefix is ignored;
 *  - build metadata (`+…`) is ignored;
 *  - numeric core segments compare numerically (`0.10` > `0.9`);
 *  - missing core segments count as 0 (`1.2` == `1.2.0`);
 *  - a release (`1.0.0`) is newer than a pre-release (`1.0.0-rc.1`);
 *  - pre-releases compare identifier by identifier: numeric < alphanumeric,
 *    numbers numerically, strings lexically, shorter < longer;
 *  - malformed input never throws: non-numeric segments count as 0.
 */
object UpdateVersion {
    fun isPrerelease(version: String): Boolean {
        val noBuild = version.trim().removePrefix("v").removePrefix("V").substringBefore('+')
        return noBuild.contains('-')
    }

    fun isNewer(candidate: String, current: String): Boolean = compare(candidate, current) > 0

    fun compare(a: String, b: String): Int {
        val pa = parse(a)
        val pb = parse(b)
        val n = maxOf(pa.core.size, pb.core.size)
        for (i in 0 until n) {
            val x = pa.core.getOrElse(i) { 0 }
            val y = pb.core.getOrElse(i) { 0 }
            if (x != y) return if (x > y) 1 else -1
        }
        return comparePrerelease(pa.pre, pb.pre)
    }

    private data class Parsed(val core: List<Int>, val pre: List<String>?)

    private fun parse(raw: String): Parsed {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V").substringBefore('+')
        val dash = cleaned.indexOf('-')
        val corePart = if (dash >= 0) cleaned.substring(0, dash) else cleaned
        val prePart = if (dash >= 0) cleaned.substring(dash + 1) else null
        val core = corePart.split('.').map { segment ->
            val numeric = segment.takeWhile { it.isDigit() }
            numeric.toIntOrNull() ?: 0
        }
        val pre = prePart?.takeIf { it.isNotEmpty() }?.split('.')
        return Parsed(core = if (core.isEmpty()) listOf(0) else core, pre = pre)
    }

    private fun comparePrerelease(a: List<String>?, b: List<String>?): Int {
        if (a == null && b == null) return 0
        if (a == null) return 1 // release > pre-release
        if (b == null) return -1
        val n = maxOf(a.size, b.size)
        for (i in 0 until n) {
            val x = a.getOrNull(i) ?: return -1 // shorter pre-release is older
            val y = b.getOrNull(i) ?: return 1
            val xn = x.toIntOrNull()
            val yn = y.toIntOrNull()
            val cmp = when {
                xn != null && yn != null -> xn.compareTo(yn)
                xn != null -> -1 // numeric identifier < alphanumeric
                yn != null -> 1
                else -> x.compareTo(y)
            }
            if (cmp != 0) return if (cmp > 0) 1 else -1
        }
        return 0
    }
}
