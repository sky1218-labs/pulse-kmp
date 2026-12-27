package dev.pulse.kmp.data

/** Semver-ish comparison for the update hint ("0.3.0" vs "1.0.0"). */
object VersionCompare {

    private class Parsed(val core: List<String>, val prerelease: List<String>?)

    private fun parse(raw: String): Parsed {
        var v = raw.trim()
        if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1)
        // Build metadata never affects precedence.
        v = v.substringBefore('+')
        val dash = v.indexOf('-')
        val corePart = if (dash >= 0) v.substring(0, dash) else v
        val prePart = if (dash >= 0) v.substring(dash + 1) else null
        return Parsed(
            core = corePart.split('.'),
            prerelease = prePart?.split('.')?.filter { it.isNotEmpty() },
        )
    }

    /** Numeric identifiers compare by value without overflow (length, then lexically). */
    private fun compareNumeric(a: String, b: String): Int {
        val na = a.trimStart('0').ifEmpty { "0" }
        val nb = b.trimStart('0').ifEmpty { "0" }
        if (na.length != nb.length) return na.length.compareTo(nb.length)
        return na.compareTo(nb)
    }

    private fun isNumeric(s: String): Boolean = s.isNotEmpty() && s.all { it.isDigit() }

    fun compare(a: String, b: String): Int {
        val pa = parse(a)
        val pb = parse(b)
        val n = maxOf(pa.core.size, pb.core.size)
        for (i in 0 until n) {
            val x = pa.core.getOrElse(i) { "0" }
            val y = pb.core.getOrElse(i) { "0" }
            val c = when {
                isNumeric(x) && isNumeric(y) -> compareNumeric(x, y)
                isNumeric(x) -> 1
                isNumeric(y) -> -1
                else -> x.compareTo(y)
            }
            if (c != 0) return c
        }
        // A prerelease precedes the release itself: 1.0.0-beta < 1.0.0.
        val preA = pa.prerelease
        val preB = pb.prerelease
        if (preA == null && preB == null) return 0
        if (preA == null) return 1
        if (preB == null) return -1
        val m = maxOf(preA.size, preB.size)
        for (i in 0 until m) {
            // Shorter prerelease list precedes the longer when all equal so far.
            if (i >= preA.size) return -1
            if (i >= preB.size) return 1
            val x = preA[i]
            val y = preB[i]
            val c = when {
                isNumeric(x) && isNumeric(y) -> compareNumeric(x, y)
                isNumeric(x) -> -1 // numeric identifiers precede alphanumeric
                isNumeric(y) -> 1
                else -> x.compareTo(y)
            }
            if (c != 0) return c
        }
        return 0
    }
}
