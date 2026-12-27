package dev.pulse.kmp.data

/** Precise-seek time math: parse/format "SS" / "MM:SS" / "HH:MM:SS", clamp to duration. */
object TimeSeek {

    fun parse(text: String): Long? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split(':')
        // Digits only: "+5"/"-5"/inner spaces are not times. Overflow of the
        // millisecond result is null, never a wrapped negative/small value.
        if (parts.any { part -> part.isEmpty() || part.any { !it.isDigit() } }) return null
        val nums = parts.map { it.toLongOrNull() ?: return null }
        val totalSeconds = when (nums.size) {
            1 -> nums[0]
            2 -> {
                if (nums[1] >= 60) return null
                if (nums[0] > (Long.MAX_VALUE / 1000L - nums[1]) / 60L) return null
                nums[0] * 60L + nums[1]
            }
            3 -> {
                if (nums[1] >= 60 || nums[2] >= 60) return null
                if (nums[0] > (Long.MAX_VALUE / 1000L - nums[1] * 60L - nums[2]) / 3600L) return null
                (nums[0] * 60L + nums[1]) * 60L + nums[2]
            }
            else -> return null
        }
        if (totalSeconds > Long.MAX_VALUE / 1000L) return null
        return totalSeconds * 1000L
    }

    fun fromHms(hours: Int, minutes: Int, seconds: Int): Long {
        val h = hours.coerceAtLeast(0).toLong()
        val m = minutes.coerceAtLeast(0).toLong()
        val s = seconds.coerceAtLeast(0).toLong()
        // Saturate instead of wrapping on absurd wheel values.
        if (h > (Long.MAX_VALUE / 1000L - m * 60L - s) / 3600L) return Long.MAX_VALUE
        return ((h * 60L + m) * 60L + s) * 1000L
    }

    /** Duration 0 = unknown (only floor at 0). */
    fun clamp(positionMs: Long, durationMs: Long): Long =
        if (durationMs > 0) positionMs.coerceIn(0L, durationMs) else positionMs.coerceAtLeast(0L)

    fun isValid(positionMs: Long, durationMs: Long): Boolean =
        positionMs >= 0 && (durationMs <= 0 || positionMs <= durationMs)

    fun format(positionMs: Long): String {
        val totalSeconds = (positionMs.coerceAtLeast(0L) / 1000L)
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        fun pad(v: Long) = v.toString().padStart(2, '0')
        return if (h > 0) "${pad(h)}:${pad(m)}:${pad(s)}" else "${pad(m)}:${pad(s)}"
    }

    fun toHms(positionMs: Long): Triple<Int, Int, Int> {
        val totalSeconds = (positionMs.coerceAtLeast(0L) / 1000L)
        return Triple(
            (totalSeconds / 3600).toInt(),
            ((totalSeconds % 3600) / 60).toInt(),
            (totalSeconds % 60).toInt(),
        )
    }
}
