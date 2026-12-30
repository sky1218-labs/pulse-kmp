package dev.pulse.kmp.data

/** Precise-seek time math: parse/format "SS" / "MM:SS" / "HH:MM:SS", clamp to duration. */
object TimeSeek {

    private const val MILLIS_PER_SECOND = 1_000L
    private const val SECONDS_PER_MINUTE = 60L
    private const val SECONDS_PER_HOUR = 3_600L

    fun parse(text: String): Long? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split(':')
        // Digits only: "+5"/"-5"/inner spaces are not times. Overflow of the
        // millisecond result is null, never a wrapped negative/small value.
        if (parts.any { part -> part.isEmpty() || part.any { !it.isDigit() } }) return null
        val components = parts.map { it.toLongOrNull() ?: return null }
        val totalSeconds = when (components.size) {
            1 -> components[0]
            2 -> {
                if (components[1] >= SECONDS_PER_MINUTE) return null
                if (components[0] >
                    (Long.MAX_VALUE / MILLIS_PER_SECOND - components[1]) / SECONDS_PER_MINUTE
                ) return null
                components[0] * SECONDS_PER_MINUTE + components[1]
            }
            3 -> {
                if (components[1] >= SECONDS_PER_MINUTE ||
                    components[2] >= SECONDS_PER_MINUTE
                ) return null
                if (components[0] > (Long.MAX_VALUE / MILLIS_PER_SECOND -
                        components[1] * SECONDS_PER_MINUTE - components[2]) / SECONDS_PER_HOUR
                ) return null
                (components[0] * SECONDS_PER_MINUTE + components[1]) *
                    SECONDS_PER_MINUTE + components[2]
            }
            else -> return null
        }
        if (totalSeconds > Long.MAX_VALUE / MILLIS_PER_SECOND) return null
        return totalSeconds * MILLIS_PER_SECOND
    }

    fun fromHms(hours: Int, minutes: Int, seconds: Int): Long {
        val hoursValue = hours.coerceAtLeast(0).toLong()
        val minutesValue = minutes.coerceAtLeast(0).toLong()
        val secondsValue = seconds.coerceAtLeast(0).toLong()
        // Saturate instead of wrapping on absurd wheel values.
        if (hoursValue > (Long.MAX_VALUE / MILLIS_PER_SECOND -
                minutesValue * SECONDS_PER_MINUTE - secondsValue) / SECONDS_PER_HOUR
        ) return Long.MAX_VALUE
        return ((hoursValue * SECONDS_PER_MINUTE + minutesValue) *
            SECONDS_PER_MINUTE + secondsValue) * MILLIS_PER_SECOND
    }

    /** Duration 0 = unknown (only floor at 0). */
    fun clamp(positionMs: Long, durationMs: Long): Long =
        if (durationMs > 0) positionMs.coerceIn(0L, durationMs) else positionMs.coerceAtLeast(0L)

    fun isValid(positionMs: Long, durationMs: Long): Boolean =
        positionMs >= 0 && (durationMs <= 0 || positionMs <= durationMs)

    fun format(positionMs: Long): String {
        val totalSeconds = positionMs.coerceAtLeast(0L) / MILLIS_PER_SECOND
        val hours = totalSeconds / SECONDS_PER_HOUR
        val minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
        val seconds = totalSeconds % SECONDS_PER_MINUTE
        fun pad(value: Long) = value.toString().padStart(2, '0')
        return if (hours > 0) {
            "${pad(hours)}:${pad(minutes)}:${pad(seconds)}"
        } else {
            "${pad(minutes)}:${pad(seconds)}"
        }
    }

    fun toHms(positionMs: Long): Triple<Int, Int, Int> {
        val totalSeconds = positionMs.coerceAtLeast(0L) / MILLIS_PER_SECOND
        return Triple(
            (totalSeconds / SECONDS_PER_HOUR).toInt(),
            ((totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE).toInt(),
            (totalSeconds % SECONDS_PER_MINUTE).toInt(),
        )
    }
}
