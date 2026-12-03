package dev.pulse.kmp.data

/**
 * Sleep-timer remaining-time math for display. The timer itself runs
 * in the playback service/alarm (AGENTS.md: background timing never
 * lives in UI timers); this only derives what the UI shows from the
 * stored deadline so the countdown label can tick without touching
 * the timer.
 */
object SleepRemaining {

    /** Milliseconds left until [deadlineMs]; 0 when unset or expired. */
    fun remainingMs(deadlineMs: Long, nowMs: Long): Long =
        if (deadlineMs <= 0L) 0L else (deadlineMs - nowMs).coerceAtLeast(0L)

    /** True while a timed sleep deadline is still in the future. */
    fun isActive(deadlineMs: Long, nowMs: Long): Boolean =
        remainingMs(deadlineMs, nowMs) > 0L

    /**
     * "MM:SS" / "HH:MM:SS" remaining, or null when no timed countdown
     * is running (unset or expired) — callers show nothing then, and
     * end-of-track mode never goes through here (no fake countdown).
     */
    fun format(deadlineMs: Long, nowMs: Long): String? {
        val remaining = remainingMs(deadlineMs, nowMs)
        return if (remaining <= 0L) null else TimeSeek.format(remaining)
    }
}
