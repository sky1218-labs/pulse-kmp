package dev.pulse.kmp.data

/** Precise-seek time math: parse/format "SS" / "MM:SS" / "HH:MM:SS", clamp to duration. */
object TimeSeek {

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

    fun fromHms(hours: Int, minutes: Int, seconds: Int): Long =
        ((hours.coerceAtLeast(0) * 60L + minutes.coerceAtLeast(0)) * 60L +
            seconds.coerceAtLeast(0)) * 1000L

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
