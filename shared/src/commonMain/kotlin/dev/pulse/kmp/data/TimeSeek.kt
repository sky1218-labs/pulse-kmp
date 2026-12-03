package dev.pulse.kmp.data

/**
 * Precise-seek time math, mirroring the Flutter original's TimeParser
 * (lib/core/utils/time_parser.dart): parses "SS", "MM:SS" and
 * "HH:MM:SS", builds a position from h/m/s wheel values, clamps to the
 * track duration, and formats positions the same way.
 */
object TimeSeek {

    /** Parse [text] ("SS", "MM:SS" or "HH:MM:SS") to milliseconds, null when invalid. */
    fun parse(text: String): Long? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split(':')
        val nums = parts.map { it.toLongOrNull() ?: return null }
        if (nums.any { it < 0 }) return null
        return when (nums.size) {
            1 -> nums[0] * 1000L
            2 -> {
                if (nums[1] >= 60) return null
                (nums[0] * 60 + nums[1]) * 1000L
            }
            3 -> {
                if (nums[1] >= 60 || nums[2] >= 60) return null
                ((nums[0] * 60 + nums[1]) * 60 + nums[2]) * 1000L
            }
            else -> null
        }
    }

    /** Position from wheel-picker values. */
    fun fromHms(hours: Int, minutes: Int, seconds: Int): Long =
        ((hours.coerceAtLeast(0) * 60L + minutes.coerceAtLeast(0)) * 60L +
            seconds.coerceAtLeast(0)) * 1000L

    /** Clamp a seek target into [0, durationMs] (duration 0 = unknown, only floor). */
    fun clamp(positionMs: Long, durationMs: Long): Long =
        if (durationMs > 0) positionMs.coerceIn(0L, durationMs) else positionMs.coerceAtLeast(0L)

    /** True when [positionMs] is a legal seek target for [durationMs]. */
    fun isValid(positionMs: Long, durationMs: Long): Boolean =
        positionMs >= 0 && (durationMs <= 0 || positionMs <= durationMs)

    /** "HH:MM:SS" for >= 1h, else "MM:SS" (Flutter TimeParser.format). */
    fun format(positionMs: Long): String {
        val totalSeconds = (positionMs.coerceAtLeast(0L) / 1000L)
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        fun pad(v: Long) = v.toString().padStart(2, '0')
        return if (h > 0) "${pad(h)}:${pad(m)}:${pad(s)}" else "${pad(m)}:${pad(s)}"
    }

    /** Split a position into wheel values. */
    fun toHms(positionMs: Long): Triple<Int, Int, Int> {
        val totalSeconds = (positionMs.coerceAtLeast(0L) / 1000L)
        return Triple(
            (totalSeconds / 3600).toInt(),
            ((totalSeconds % 3600) / 60).toInt(),
            (totalSeconds % 60).toInt(),
        )
    }
}
