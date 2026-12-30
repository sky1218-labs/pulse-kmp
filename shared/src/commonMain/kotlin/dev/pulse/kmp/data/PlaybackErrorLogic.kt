package dev.pulse.kmp.data

/**
 * What a player error means for the queue (docs/DECISIONS.md (bb)).
 * Error codes are Media3 PlaybackException values, passed as ints so
 * this stays pure shared logic.
 */
object PlaybackErrorLogic {

    // Media3 ERROR_CODE_IO_FILE_NOT_FOUND / NO_PERMISSION /
    // READ_POSITION_OUT_OF_RANGE.
    const val IO_FILE_NOT_FOUND = 2005
    const val IO_NO_PERMISSION = 2006
    const val IO_READ_POSITION_OUT_OF_RANGE = 2008

    enum class Action {
        /** Surface the error and stay; skipping would not help. */
        STAY,

        /** Skip to the next track; keep the library row. */
        SKIP,

        /** File is gone: remove the dead row and advance. */
        REMOVE_AND_ADVANCE,
    }

    /**
     * Only a definitively missing file removes the library row. A
     * permission error can be a revoked grant — skipping keeps the
     * queue moving without destroying favourites/positions. Decoder
     * and other errors stay visible instead of silently burning
     * through the whole queue.
     */
    fun actionFor(errorCode: Int): Action = when (errorCode) {
        IO_FILE_NOT_FOUND -> Action.REMOVE_AND_ADVANCE
        IO_NO_PERMISSION, IO_READ_POSITION_OUT_OF_RANGE -> Action.SKIP
        else -> Action.STAY
    }
}
