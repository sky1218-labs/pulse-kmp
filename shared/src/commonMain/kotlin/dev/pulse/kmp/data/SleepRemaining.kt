package dev.pulse.kmp.data

/** Sleep-timer display math; the timer itself runs in the service/alarm (AGENTS.md). */
object SleepRemaining {

    private const val MILLIS_PER_SECOND = 1_000L

    fun remainingMs(deadlineMs: Long, nowMs: Long): Long =
        if (deadlineMs <= 0L) 0L else (deadlineMs - nowMs).coerceAtLeast(0L)

    fun isActive(deadlineMs: Long, nowMs: Long): Boolean =
        remainingMs(deadlineMs, nowMs) > 0L

    /** Null when unset/expired; end-of-track mode never goes through here. */
    fun format(deadlineMs: Long, nowMs: Long): String? {
        val remaining = remainingMs(deadlineMs, nowMs)
        // Ceil to whole seconds: still-armed must never read 00:00.
        return if (remaining <= 0L) null
        else TimeSeek.format((remaining + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND * MILLIS_PER_SECOND)
    }
}
