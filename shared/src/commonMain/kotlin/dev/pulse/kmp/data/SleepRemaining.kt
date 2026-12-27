package dev.pulse.kmp.data

/** Sleep-timer display math from the stored deadline (timer itself runs in service/alarm; see AGENTS.md). */
object SleepRemaining {

    fun remainingMs(deadlineMs: Long, nowMs: Long): Long =
        if (deadlineMs <= 0L) 0L else (deadlineMs - nowMs).coerceAtLeast(0L)

    fun isActive(deadlineMs: Long, nowMs: Long): Boolean =
        remainingMs(deadlineMs, nowMs) > 0L

    /** Formatted remaining, or null when unset/expired (end-of-track mode never goes through here). */
    fun format(deadlineMs: Long, nowMs: Long): String? {
        val remaining = remainingMs(deadlineMs, nowMs)
        // Ceil: 500ms left must read 00:01, never 00:00 while still armed.
        return if (remaining <= 0L) null else TimeSeek.format((remaining + 999L) / 1000L * 1000L)
    }
}
