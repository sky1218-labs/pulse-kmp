package dev.pulse.kmp.data

/**
 * What a player error means for the queue (DECISIONS (bb)). Error codes
 * are Media3 PlaybackException values, passed as ints to stay pure.
 */
object PlaybackErrorLogic {

    // Media3 ERROR_CODE_IO_* values.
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
     * Only a definitively missing file removes the row: a permission
     * error may be a revoked grant, and other errors stay visible
     * instead of silently burning through the queue.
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
     * FILE_NOT_FOUND is not proof the file is gone (dead content URI,
     * unmounted SD card). Only a verified-gone file under a mounted
     * volume may delete the row, as in rescan reconciliation (bb).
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
