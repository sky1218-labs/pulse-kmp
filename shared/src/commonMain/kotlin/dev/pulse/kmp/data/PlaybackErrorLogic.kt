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

    /** Verified state of the file behind a FILE_NOT_FOUND error. */
    enum class FileState { EXISTS, GONE, UNKNOWN }

    enum class MissingFileAction {
        /** Verifiably gone under a mounted volume: remove the row. */
        REMOVE_AND_ADVANCE,

        /** Cannot prove it gone (unmounted/unknown): skip, keep the row. */
        SKIP,

        /** File exists but its MediaStore URI is dead: clear the URI
         *  and play by path instead of deleting a live track. */
        REPAIR_URI_AND_RETRY,
    }

    /**
     * A FILE_NOT_FOUND from the player is not proof the file is gone:
     * the content URI can be dead while the file sits on disk, and an
     * unmounted SD card makes every track on it "missing". Only a
     * verified-gone file under a mounted volume may delete the row —
     * the same guard the rescan reconciliation uses (DECISIONS (bb)).
     */
    fun missingFileAction(state: FileState, underMountedRoot: Boolean): MissingFileAction =
        when (state) {
            FileState.EXISTS -> MissingFileAction.REPAIR_URI_AND_RETRY
            FileState.UNKNOWN -> MissingFileAction.SKIP
            FileState.GONE ->
                if (underMountedRoot) MissingFileAction.REMOVE_AND_ADVANCE
                else MissingFileAction.SKIP
        }
}
