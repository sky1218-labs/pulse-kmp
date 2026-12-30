package dev.pulse.kmp.data

/** Semver-ish comparison for the update hint ("0.3.0" vs "1.0.0"). */
object VersionCompare {

    private class Parsed(val core: List<String>, val prerelease: List<String>?)

    private fun parse(rawVersion: String): Parsed {
        var version = rawVersion.trim()
        if (version.startsWith("v") || version.startsWith("V")) {
            version = version.substring(1)
        }
        // Build metadata never affects precedence.
        version = version.substringBefore('+')
        val dashIndex = version.indexOf('-')
        val corePart = if (dashIndex >= 0) version.substring(0, dashIndex) else version
        val prereleasePart =
            if (dashIndex >= 0) version.substring(dashIndex + 1) else null
        return Parsed(
            core = corePart.split('.'),
            prerelease = prereleasePart?.split('.')?.filter { it.isNotEmpty() },
        )
    }

    /** Numeric identifiers compare by value without overflow (length, then lexically). */
    private fun compareNumeric(left: String, right: String): Int {
        val leftDigits = left.trimStart('0').ifEmpty { "0" }
        val rightDigits = right.trimStart('0').ifEmpty { "0" }
        if (leftDigits.length != rightDigits.length) {
            return leftDigits.length.compareTo(rightDigits.length)
        }
        return leftDigits.compareTo(rightDigits)
    }

    private fun isNumeric(identifier: String): Boolean =
        identifier.isNotEmpty() && identifier.all { it.isDigit() }

    fun compare(leftVersion: String, rightVersion: String): Int {
        val left = parse(leftVersion)
        val right = parse(rightVersion)
        val coreSize = maxOf(left.core.size, right.core.size)
        for (index in 0 until coreSize) {
            val leftPart = left.core.getOrElse(index) { "0" }
            val rightPart = right.core.getOrElse(index) { "0" }
            val comparison = when {
                isNumeric(leftPart) && isNumeric(rightPart) ->
                    compareNumeric(leftPart, rightPart)
                isNumeric(leftPart) -> 1
                isNumeric(rightPart) -> -1
                else -> leftPart.compareTo(rightPart)
            }
            if (comparison != 0) return comparison
        }
        // A prerelease precedes the release itself: 1.0.0-beta < 1.0.0.
        val leftPrerelease = left.prerelease
        val rightPrerelease = right.prerelease
        if (leftPrerelease == null && rightPrerelease == null) return 0
        if (leftPrerelease == null) return 1
        if (rightPrerelease == null) return -1
        val prereleaseSize = maxOf(leftPrerelease.size, rightPrerelease.size)
        for (index in 0 until prereleaseSize) {
            // Shorter prerelease list precedes the longer when all equal so far.
            if (index >= leftPrerelease.size) return -1
            if (index >= rightPrerelease.size) return 1
            val leftPart = leftPrerelease[index]
            val rightPart = rightPrerelease[index]
            val comparison = when {
                isNumeric(leftPart) && isNumeric(rightPart) ->
                    compareNumeric(leftPart, rightPart)
                isNumeric(leftPart) -> -1 // numeric identifiers precede alphanumeric
                isNumeric(rightPart) -> 1
                else -> leftPart.compareTo(rightPart)
            }
            if (comparison != 0) return comparison
        }
        return 0
    }
}
