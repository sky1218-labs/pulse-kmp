package dev.pulse.kmp.data

/**
 * Small playback safety decisions kept pure so they can be unit tested
 * without a player: seek-increment clamping and the consecutive
 * error-skip budget.
 */
object PlaybackGuardLogic {

    const val MIN_SKIP_SECONDS = 1
    const val MAX_SKIP_SECONDS = 3_600

    // A corrupted settings file must never hand the player a zero or
    // negative seek increment, which it rejects by throwing.
    fun clampedSkipMs(seconds: Int): Long =
        seconds.coerceIn(MIN_SKIP_SECONDS, MAX_SKIP_SECONDS) * 1_000L

    fun clampedSkipMsFromMs(milliseconds: Long): Long =
        milliseconds.coerceIn(MIN_SKIP_SECONDS * 1_000L, MAX_SKIP_SECONDS * 1_000L)

    // Seeking past the end ends the track and clears its saved
    // position; an unknown duration only bounds the target below.
    fun clampedSeekTargetMs(targetMs: Long, durationMs: Long): Long =
        if (durationMs > 0L) targetMs.coerceIn(0L, durationMs)
        else targetMs.coerceAtLeast(0L)

    // Playback must run this long before the error-skip budget refills;
    // a track that merely reaches READY and then errors again has not
    // proved the queue is healthy.
    const val SUSTAINED_PLAYBACK_RESET_MS = 5_000L

    fun shouldResetErrorSkips(playedContinuouslyMs: Long): Boolean =
        playedContinuouslyMs >= SUSTAINED_PLAYBACK_RESET_MS

    /**
     * Budget of consecutive error-driven advances. One unit is spent
     * per actual advance or removal, never per verification step, so a
     * verified-missing file costs the same as a plain skip.
     */
    class ErrorSkipBudget(private val maxSkips: Int) {

        var consecutiveSkips: Int = 0
            private set

        val hasReachedLimit: Boolean
            get() = consecutiveSkips >= maxSkips

        /** Spends one skip; false when the budget is already spent. */
        fun tryConsume(): Boolean {
            if (hasReachedLimit) return false
            consecutiveSkips++
            return true
        }

        fun reset() {
            consecutiveSkips = 0
        }
    }
}
