package dev.pulse.kmp.playback

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import dev.pulse.kmp.data.Favorites
import dev.pulse.kmp.data.LibraryRepository
import dev.pulse.kmp.data.MediaPaths
import dev.pulse.kmp.data.PlaybackGuardLogic
import dev.pulse.kmp.data.PositionStore
import dev.pulse.kmp.data.QueueDiff
import dev.pulse.kmp.data.ResumeLogic
import dev.pulse.kmp.data.Settings
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// uri is the raw file path / URL.
data class QueueItemData(
    val id: String,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
)

fun QueueItemData.toMediaItem(): MediaItem {
    val mediaUri = MediaPaths.mediaUri(uri)
    return MediaItem.Builder()
        .setMediaId(id)
        .setUri(mediaUri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                // Artwork URI = audio URI; the loader extracts the embedded picture.
                .setArtworkUri(Uri.parse(mediaUri))
                .build()
        )
        .build()
}

fun List<QueueItemData>.toMediaItems(): List<MediaItem> = map { it.toMediaItem() }

data class PlaybackSnapshot(
    val isPlaying: Boolean = false,
    // Play intent (true while buffering/ducked): icons follow this, [isPlaying] is for animation.
    val playWhenReady: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val currentId: String = "",
    val hasEnded: Boolean = false,
    val volume: Float = 1f,
    val error: String? = null,
    // False = pending placeholder while binding; never persist it (ResumeLogic).
    val isPlayerBound: Boolean = false,
)

// Process-local playback state. The sleep deadline is enforced here
// (persisted + AlarmManager), never on a UI timer.
object PlaybackStore {

    private const val TAG = "PulsePlaybackStore"
    private const val PROMPT_SUPPRESSION_MS = 3_000L
    private const val SPEED_RECHECK_DELAY_MS = 400L
    private const val SPEED_TOLERANCE = 0.02f
    private const val MIN_PLAYBACK_SPEED = 0.5f
    private const val MAX_PLAYBACK_SPEED = 2f
    private const val SNAPSHOT_TIMEOUT_SECONDS = 2L
    private const val SLEEP_TICK_MS = 5_000L
    private const val SLEEP_FADE_TICK_MS = 250L
    private const val SLEEP_ALARM_TOLERANCE_MS = 500L

    // Position-save cadence; bounds loss on process death.
    private const val PERIODIC_PERSIST_MS = 10_000L

    @Volatile
    var player: ExoPlayer? = null

    // Full logical queue; the player's list may be a collapsed view.
    @Volatile
    var fullQueue: List<QueueItemData> = emptyList()
        private set

    fun restoreFullQueue(items: List<QueueItemData>) {
        fullQueue = items
    }

    // A setQueue that arrived before the service existed.
    @Volatile
    var pendingQueue: PendingQueue? = null

    data class PendingQueue(
        val items: List<QueueItemData>,
        val startIndex: Int,
        val startPositionMs: Long,
        val autoplay: Boolean,
        // Suppression is time-boxed, so it starts when the queue is
        // applied, not when it is parked before the service exists.
        val suppressPrompt: Boolean = false,
    )

    @Volatile
    var isStopAtTrackEndEnabled: Boolean = false

    @Volatile
    private var repeatModePreference: String = "all"

    @Volatile
    private var isShuffleEnabled: Boolean = false

    // Set when the UI pushes its preferences; persisted defaults must
    // not overwrite live values the user may have just changed.
    @Volatile
    private var hasLiveUiPreferences: Boolean = false

    // Off / ask / auto (DECISIONS (as)).
    @Volatile
    private var positionModePreference: ResumeLogic.PositionMode =
        ResumeLogic.PositionMode.AUTO

    // Mirror so skip/resume decisions need no disk read. Read-modify-
    // write paths (UI replace vs background fallback) share one lock.
    @Volatile
    private var savedPositions: Map<String, Long> = emptyMap()

    private val savedPositionsLock = Any()

    fun updatePositionModePreference(mode: ResumeLogic.PositionMode) {
        hasLiveUiPreferences = true
        positionModePreference = mode
    }

    fun updateSavedPositions(positions: Map<String, Long>) {
        synchronized(savedPositionsLock) { savedPositions = positions }
    }

    // Jump-or-restart prompt (DECISIONS (as)): timeout/default restarts,
    // only an explicit choice jumps. Lives here, not the UI, so external
    // skips in the background pause, ask and time out the same way.
    data class ResumePrompt(
        val trackId: String,
        val title: String,
        val savedPositionMs: Long,
        val promptDeadlineMs: Long,
    )

    @Volatile
    var pendingPrompt: ResumePrompt? = null
        private set

    // UI mirror; a null callback (background) still times out.
    @Volatile
    var onPromptChanged: ((ResumePrompt?) -> Unit)? = null

    // Restart chosen: let new progress overwrite the saved position.
    @Volatile
    var onPromptRestart: ((String) -> Unit)? = null

    // AUTO jumped: protect the target in the UI resume guard.
    @Volatile
    var onAutoJump: ((String, Long) -> Unit)? = null

    @Volatile
    private var promptAutoplay: Boolean = false

    @Volatile
    var promptRaisedAtMs: Long = 0L
        private set

    @Volatile
    private var promptTimeout: Runnable? = null

    // Next landing must not prompt (session restore, delete successor).
    // Time-boxed so a start with no transition cannot swallow a later prompt.
    @Volatile
    private var suppressPromptUntilMs: Long = 0L

    fun suppressNextPrompt() {
        suppressPromptUntilMs = System.currentTimeMillis() + PROMPT_SUPPRESSION_MS
    }

    private fun consumeSuppressPrompt(): Boolean {
        val until = suppressPromptUntilMs
        suppressPromptUntilMs = 0L
        return System.currentTimeMillis() <= until
    }

    // A track just became current; true when a prompt paused playback.
    fun onTrackLanded(itemId: String): Boolean {
        // A prompt for a track already left must not linger or fire its seek.
        val stalePrompt = pendingPrompt
        if (stalePrompt != null && stalePrompt.trackId != itemId) clearPendingPrompt()
        if (consumeSuppressPrompt()) return false
        val item = fullQueue.firstOrNull { it.id == itemId } ?: return false
        val landing = ResumeLogic.landing(
            savedPositions[itemId], item.durationMs, positionModePreference,
        )
        if (landing.action == ResumeLogic.LandingAction.RESTART) return false
        val targetPositionMs = landing.targetMs
        val currentPlayer = player ?: return false
        // Without a Xing/VBRI header Media3 guesses VBR duration from the
        // first frame, so its seek map can be far off; log both durations
        // so a field report can tell that apart from a position bug.
        val playerDurationMs = if (currentPlayer.duration == C.TIME_UNSET) 0L else currentPlayer.duration
        if (playerDurationMs > 0L && item.durationMs > 0L) {
            val durationRatio = playerDurationMs.toDouble() / item.durationMs.toDouble()
            if (durationRatio < 0.98 || durationRatio > 1.02) {
                Log.w(
                    TAG,
                    "duration mismatch id=$itemId playerDur=$playerDurationMs " +
                        "knownDur=${item.durationMs} durationRatio=$durationRatio targetPositionMs=$targetPositionMs",
                )
            }
        }
        // Only a fresh landing near 0 asks/jumps; a rebuild keeping the
        // current position must not interrupt.
        if (currentPlayer.currentPosition > ResumeLogic.NEAR_END_MS) return false
        if (landing.action == ResumeLogic.LandingAction.JUMP) {
            onAutoJump?.invoke(itemId, targetPositionMs)
            Log.i(TAG, "resume auto-jump id=$itemId saved=$targetPositionMs")
            withPlayer { it.seekTo(targetPositionMs) }
            notifyChanged()
            return false
        }
        promptAutoplay = currentPlayer.playWhenReady
        val prompt = ResumePrompt(
            trackId = itemId,
            title = item.title,
            savedPositionMs = targetPositionMs,
            promptDeadlineMs = System.currentTimeMillis() +
                ResumeLogic.PROMPT_TIMEOUT_MS,
        )
        pendingPrompt = prompt
        promptRaisedAtMs = System.currentTimeMillis()
        Log.i(TAG, "resume prompt id=$itemId saved=$targetPositionMs autoplay=$promptAutoplay")
        withPlayer { it.pause() }
        promptTimeout?.let { mainHandler.removeCallbacks(it) }
        val timeout = Runnable { answerPrompt(shouldJump = false) }
        promptTimeout = timeout
        mainHandler.postDelayed(
            timeout, ResumeLogic.PROMPT_TIMEOUT_MS,
        )
        onPromptChanged?.invoke(prompt)
        notifyChanged()
        return true
    }

    fun answerPrompt(shouldJump: Boolean) {
        val prompt = pendingPrompt ?: return
        pendingPrompt = null
        promptTimeout?.let { mainHandler.removeCallbacks(it) }
        promptTimeout = null
        onPromptChanged?.invoke(null)
        val autoplay = promptAutoplay
        if (!shouldJump) onPromptRestart?.invoke(prompt.trackId)
        Log.i(TAG, "resume prompt answered jump=$shouldJump id=${prompt.trackId}")
        withPlayer { player ->
            if (player.currentMediaItem?.mediaId == prompt.trackId) {
                player.seekTo(if (shouldJump) prompt.savedPositionMs else 0L)
                if (autoplay) player.play()
                enforceSpeedOn(player)
            }
        }
        notifyChanged()
    }

    // Play/seek while a prompt is up: restart wins.
    fun dismissPromptAsRestart() {
        val prompt = pendingPrompt ?: return
        onPromptRestart?.invoke(prompt.trackId)
        clearPendingPrompt()
    }

    fun clearPendingPrompt() {
        if (pendingPrompt == null) return
        pendingPrompt = null
        promptTimeout?.let { mainHandler.removeCallbacks(it) }
        promptTimeout = null
        onPromptChanged?.invoke(null)
    }

    // Player/session speed rewrites get put back to this.
    @Volatile
    private var desiredPlaybackSpeed: Float = 1f

    @Volatile
    private var isQueueCollapsed: Boolean = false

    @Volatile
    var onStateChanged: (() -> Unit)? = null

    // Surfaced via the snapshot; failures must never be silent (DECISIONS (i)).
    @Volatile
    private var lastError: String? = null

    fun reportError(error: PlaybackException) {
        lastError = "${error.errorCodeName}: ${error.message ?: "unknown"}"
        Log.e(TAG, "playback error: $lastError", error)
        notifyChanged()
    }

    fun clearError() {
        if (lastError != null) {
            lastError = null
            notifyChanged()
        }
    }

    fun notifyChanged() {
        val callback = onStateChanged ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) callback() else mainHandler.post(callback)
    }

    fun setQueue(
        items: List<QueueItemData>,
        startIndex: Int,
        startPositionMs: Long,
        autoplay: Boolean,
        suppressPrompt: Boolean = false,
    ) {
        if (autoplay) clearSleepHold()
        fullQueue = items
        val currentPlayer = player
        if (currentPlayer == null) {
            pendingQueue = PendingQueue(
                items, startIndex, startPositionMs, autoplay,
                suppressPrompt = suppressPrompt,
            )
            return
        }
        if (suppressPrompt) suppressNextPrompt()
        withPlayer { applyQueueInternal(it, items, startIndex, startPositionMs, autoplay, preserve = false) }
    }

    // Apply only the queue diff, never a rebuild (DECISIONS (ap)): deleting
    // or renaming a non-playing track must not pause the current one. A URI
    // change on the current item is deferred so a rename never interrupts it.
    fun syncQueue(items: List<QueueItemData>) {
        val previousQueue = fullQueue
        fullQueue = items
        if (isQueueCollapsed) return // restore re-applies the full queue
        if (previousQueue == items) return
        if (player == null) {
            // Keep the pending queue in step so pre-bind edits are not stale.
            pendingQueue?.let { pendingSnapshot ->
                val startTrackId = pendingSnapshot.items.getOrNull(pendingSnapshot.startIndex)?.id
                val newIndex = items.indexOfFirst { it.id == startTrackId }
                pendingQueue = when {
                    items.isEmpty() -> null
                    newIndex >= 0 -> pendingSnapshot.copy(items = items, startIndex = newIndex)
                    else -> pendingSnapshot.copy(
                        items = items,
                        startIndex = pendingSnapshot.startIndex.coerceIn(0, items.size - 1),
                        startPositionMs = 0L,
                    )
                }
            }
            return
        }
        withPlayer { player ->
            val playerIds = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
            if (playerIds != previousQueue.map { it.id }) {
                // Player queue differs from ours (resumption): preserving rebuild.
                applyQueueInternal(player, items, 0, 0L, autoplay = false, preserve = true)
                return@withPlayer
            }
            val currentIndex = player.currentMediaItemIndex
            val wasPlayerEmpty = player.mediaItemCount == 0
            val operations = QueueDiff.diff(previousQueue, items) { it.id }
            for (operation in operations) {
                when (operation) {
                    is QueueDiff.Op.Remove -> player.removeMediaItem(operation.index)
                    is QueueDiff.Op.Insert<*> ->
                        player.addMediaItem(operation.index, (operation.item as QueueItemData).toMediaItem())
                    is QueueDiff.Op.Move -> player.moveMediaItem(operation.fromIndex, operation.toIndex)
                    is QueueDiff.Op.Replace<*> -> {
                        val item = operation.item as QueueItemData
                        val isPlayingThisItem = operation.index == player.currentMediaItemIndex &&
                            player.currentMediaItem?.mediaId == item.id
                        val hasSameUri = previousQueue.firstOrNull { it.id == item.id }?.uri == item.uri
                        if (!isPlayingThisItem || hasSameUri) {
                            player.replaceMediaItem(operation.index, item.toMediaItem())
                        }
                    }
                }
            }
            if (wasPlayerEmpty && items.isNotEmpty()) player.prepare()
            if (currentIndex != player.currentMediaItemIndex) {
                Log.i(TAG, "syncQueue ops=${operations.size} current $currentIndex->${player.currentMediaItemIndex}")
            }
        }
    }

    // Refresh a renamed file's item before it becomes current.
    fun refreshItemIfStale(player: ExoPlayer, index: Int) {
        if (isQueueCollapsed || index !in 0 until player.mediaItemCount) return
        val desiredItem = fullQueue.getOrNull(index) ?: return
        val currentItem = player.getMediaItemAt(index)
        if (currentItem.mediaId != desiredItem.id) return
        val desiredUri = MediaPaths.mediaUri(desiredItem.uri)
        if (currentItem.localConfiguration?.uri?.toString() != desiredUri) {
            player.replaceMediaItem(index, desiredItem.toMediaItem())
        }
    }

    fun queueReadyForSeek(ids: List<String>): Boolean {
        val currentPlayer = player ?: return false
        if (isQueueCollapsed || ids.isEmpty()) return false
        if (fullQueue.map { it.id } != ids) return false
        return try {
            currentPlayer.mediaItemCount == ids.size
        } catch (t: Throwable) {
            false
        }
    }

    fun seekToIndex(index: Int, positionMs: Long, autoplay: Boolean) {
        if (autoplay) clearSleepHold()
        withPlayer { player ->
            if (index in 0 until player.mediaItemCount) {
                refreshItemIfStale(player, index)
                player.seekTo(index, positionMs)
                player.prepare()
                player.playWhenReady = autoplay
                if (autoplay) player.play()
                enforceSpeedOn(player)
            }
        }
    }

    // After sleep stops playback, external auto-play (headset reconnect)
    // must not restart it; the hold expires so explicit play still works.
    @Volatile
    private var isSleepHoldArmed: Boolean = false

    @Volatile
    private var sleepHoldUntilMs: Long = 0L

    private fun sleepHoldActive(): Boolean {
        if (!isSleepHoldArmed) return false
        if (System.currentTimeMillis() > sleepHoldUntilMs) {
            isSleepHoldArmed = false
            sleepHoldUntilMs = 0L
            return false
        }
        return true
    }

    private fun clearSleepHold() {
        isSleepHoldArmed = false
        sleepHoldUntilMs = 0L
    }

    // Explicit seek target: the UI persists it directly instead of
    // force-saving a not-yet-landed snapshot.
    @Volatile
    var onExplicitSeek: ((trackId: String, targetMs: Long) -> Unit)? = null

    // After an error the player sits IDLE; play() alone does nothing.
    private fun prepareIfIdle(player: ExoPlayer) {
        if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) player.prepare()
    }

    fun play() = withPlayer { player ->
        if (sleepHoldActive()) return@withPlayer
        prepareIfIdle(player)
        player.play()
    }

    fun playFromUser() {
        clearSleepHold()
        withPlayer { player ->
            prepareIfIdle(player)
            player.play()
        }
    }

    fun pause() = withPlayer { it.pause() }

    // Manual next/previous always step, even under repeat-one.
    fun next() = stepQueue(+1)
    fun previous() = stepQueue(-1)

    private fun stepQueue(delta: Int) = withPlayer { player ->
        clearSleepHold()
        if (isQueueCollapsed) {
            // Neighbour lives in the logical queue; never replay as "next".
            val queue = fullQueue
            if (queue.size <= 1) return@withPlayer
            val currentTrackId = player.currentMediaItem?.mediaId
            val currentIndex = queue.indexOfFirst { it.id == currentTrackId }
            if (currentIndex < 0) return@withPlayer
            val nextIndex = if (isShuffleEnabled && delta > 0) {
                // No Media3 shuffle order while collapsed: randomIndex another track.
                var randomIndex = currentIndex
                while (randomIndex == currentIndex) randomIndex = kotlin.random.Random.nextInt(queue.size)
                randomIndex
            } else {
                val rawIndex = currentIndex + delta
                when {
                    rawIndex in queue.indices -> rawIndex
                    repeatModePreference == "off" -> return@withPlayer
                    else -> Math.floorMod(rawIndex, queue.size)
                }
            }
            applyQueueInternal(player, queue, nextIndex, 0L, autoplay = true, preserve = false)
            return@withPlayer
        }
        val mediaItemCount = player.mediaItemCount
        if (mediaItemCount <= 0) return@withPlayer
        // Timeline math honours shuffle; repeat-off stops at the ends.
        val repeat = if (repeatModePreference == "off") Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ALL
        val nextIndex = if (delta > 0) {
            player.currentTimeline.getNextWindowIndex(player.currentMediaItemIndex, repeat, isShuffleEnabled)
        } else {
            player.currentTimeline.getPreviousWindowIndex(player.currentMediaItemIndex, repeat, isShuffleEnabled)
        }
        if (nextIndex == C.INDEX_UNSET || nextIndex !in 0 until mediaItemCount) return@withPlayer
        refreshItemIfStale(player, nextIndex)
        // Land at 0; the transition hook asks jump-or-restart if needed.
        player.seekTo(nextIndex, 0L)
        prepareIfIdle(player)
        player.playWhenReady = true
        player.play()
        enforceSpeedOn(player)
    }

    fun seekTo(positionMs: Long) {
        dismissPromptAsRestart()
        val currentSnapshot = snapshot()
        val targetPositionMs =
            PlaybackGuardLogic.clampedSeekTargetMs(positionMs, currentSnapshot.durationMs)
        if (currentSnapshot.currentId.isNotBlank()) {
            onExplicitSeek?.invoke(currentSnapshot.currentId, targetPositionMs)
        }
        withPlayer { it.seekTo(targetPositionMs) }
    }

    fun seekBy(deltaMs: Long) {
        // Seeking answers the prompt (restart) first, so the target is
        // computed from the chosen position, not the paused-at-zero landing.
        dismissPromptAsRestart()
        val currentSnapshot = snapshot()
        val targetPositionMs = PlaybackGuardLogic.clampedSeekTargetMs(
            currentSnapshot.positionMs + deltaMs,
            currentSnapshot.durationMs,
        )
        if (currentSnapshot.currentId.isNotBlank()) onExplicitSeek?.invoke(currentSnapshot.currentId, targetPositionMs)
        withPlayer { it.seekTo(targetPositionMs) }
    }

    fun setVolume(volume: Float) {
        onUserSetVolume(volume)
        withPlayer { it.volume = volume.coerceIn(0f, 1f) }
    }

    fun setSpeed(speed: Float) {
        desiredPlaybackSpeed = speed.coerceIn(MIN_PLAYBACK_SPEED, MAX_PLAYBACK_SPEED)
        withPlayer { enforceSpeedOn(it) }
    }

    fun enforceSpeed() {
        val currentPlayer = player ?: return
        val run = { if (player === currentPlayer) enforceSpeedOn(currentPlayer) }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else mainHandler.post(run)
    }

    // prepare() applies parameters after returning; re-check afterwards.
    fun enforceSpeedSoon() {
        mainHandler.postDelayed({ enforceSpeed() }, SPEED_RECHECK_DELAY_MS)
    }

    @Volatile
    private var isEnforcingSpeed = false

    private fun enforceSpeedOn(player: ExoPlayer) {
        if (isEnforcingSpeed) return
        val targetSpeed = desiredPlaybackSpeed
        if (kotlin.math.abs(player.playbackParameters.speed - targetSpeed) <= SPEED_TOLERANCE) return
        isEnforcingSpeed = true
        try {
            player.setPlaybackSpeed(targetSpeed)
        } finally {
            isEnforcingSpeed = false
        }
    }

    @Volatile
    var onSleepStateCleared: (() -> Unit)? = null

    fun stopPlayback() {
        clearPendingPrompt()
        setSleepTimer(0L, 0)
        isStopAtTrackEndEnabled = false
        clearSleepHold()
        pendingQueue = null
        fullQueue = emptyList()
        withPlayer { player ->
            player.stop()
            player.clearMediaItems()
        }
        isQueueCollapsed = false
        lastSuccessfulSnapshot = null
        onSleepStateCleared?.invoke()
    }

    // A rebuilt service resumes from persisted state, not a stale queue.
    fun onServiceDestroyed() {
        clearPendingPrompt()
        fullQueue = emptyList()
        pendingQueue = null
        isQueueCollapsed = false
        isStopAtTrackEndEnabled = false
        lastError = null
        lastSuccessfulSnapshot = null
        hasAppliedPersistedSettings = false
        cachedPersistedSettings = null
        onSleepStateCleared?.invoke()
    }

    @Volatile
    private var hasAppliedPersistedSettings: Boolean = false

    @Volatile
    private var cachedPersistedSettings: Settings? = null

    // Service-only starts (resumption/headset) must honour persisted
    // preferences. The service calls this before building the player
    // (seek increments) and again after; the library is parsed and the
    // preferences applied only once, the second call just pushes the
    // already-decided values into the new player. Live UI preferences
    // are never overwritten by the persisted copy.
    fun applyPersistedSettings(context: Context) {
        setAppContext(context)
        try {
            val settings = cachedPersistedSettings
                ?: LibraryRepository(context.filesDir).load().settings
                    .also { cachedPersistedSettings = it }
            if (!hasAppliedPersistedSettings) {
                hasAppliedPersistedSettings = true
                if (!hasLiveUiPreferences) {
                    positionModePreference = ResumeLogic.PositionMode.fromStored(
                        settings.playbackPositionMode, settings.resumePlaybackOnTrackTap,
                    )
                    repeatModePreference = settings.repeatMode
                    isShuffleEnabled = settings.shuffleEnabled
                    // Seed the resume cache for service-only starts.
                    try {
                        val positions = PositionStore.getInstance(context).getAll()
                        synchronized(savedPositionsLock) { savedPositions = positions }
                    } catch (t: Throwable) {
                        Log.e(TAG, "load saved positions failed", t)
                    }
                    updateSkipPreferences(
                        settings.skipForwardSeconds, settings.skipBackwardSeconds,
                    )
                    desiredPlaybackSpeed = settings.defaultPlaybackSpeed
                        .coerceIn(MIN_PLAYBACK_SPEED, MAX_PLAYBACK_SPEED)
                }
            }
            withPlayer { player ->
                if (!isStopAtTrackEndEnabled) player.repeatMode = repeatModeConstant()
                player.shuffleModeEnabled = isShuffleEnabled
                if (!hasLiveUiPreferences) {
                    player.volume = settings.defaultVolume.coerceIn(0f, 1f)
                }
                enforceSpeedOn(player)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "apply persisted settings failed", t)
        }
    }

    // Resumption hands Media3 a full queue; collapse is over.
    fun prepareForResumption() {
        suppressNextPrompt()
        isQueueCollapsed = false
        withPlayer { player ->
            if (!isStopAtTrackEndEnabled) player.repeatMode = repeatModeConstant()
            player.shuffleModeEnabled = isShuffleEnabled
        }
    }

    fun applyPendingQueue(player: ExoPlayer) {
        // From onCreate: never throw; a bad queue is dropped.
        val pendingSnapshot = pendingQueue ?: return
        pendingQueue = null
        if (pendingSnapshot.suppressPrompt) suppressNextPrompt()
        try {
            applyQueueInternal(
                player, pendingSnapshot.items, pendingSnapshot.startIndex,
                pendingSnapshot.startPositionMs, pendingSnapshot.autoplay, preserve = false,
            )
        } catch (t: Throwable) {
            Log.e(TAG, "applyPendingQueue failed, dropping restored queue", t)
            fullQueue = emptyList()
        }
    }

    private fun applyQueueInternal(
        player: ExoPlayer,
        items: List<QueueItemData>,
        startIndex: Int,
        startPositionMs: Long,
        autoplay: Boolean,
        preserve: Boolean,
    ) {
        val mediaItems = items.toMediaItems()
        Log.i(TAG, "applyQueue n=${mediaItems.size} idx=$startIndex autoplay=$autoplay preserve=$preserve firstId=${items.firstOrNull()?.id}")
        if (mediaItems.isEmpty()) {
            player.stop()
            player.clearMediaItems()
            isQueueCollapsed = false
            return
        }
        if (preserve) {
            if (isQueueCollapsed) return
            val currentTrackId = player.currentMediaItem?.mediaId
            val currentPositionMs = player.currentPosition
            val wasPlayWhenReady = player.playWhenReady
            val newIndex = if (currentTrackId != null) mediaItems.indexOfFirst { it.mediaId == currentTrackId } else -1
            player.setMediaItems(mediaItems)
            if (newIndex >= 0) {
                player.seekTo(newIndex, currentPositionMs)
                player.playWhenReady = wasPlayWhenReady
            }
            player.prepare()
        } else {
            val boundedStartIndex = startIndex.coerceIn(0, mediaItems.size - 1)
            player.setMediaItems(mediaItems, boundedStartIndex, startPositionMs)
            player.prepare()
            player.playWhenReady = autoplay
        }
        applyRepeatAndShuffle(player)
        enforceSpeedOn(player)
    }

    fun applyRepeatAndShuffle(player: ExoPlayer) {
        if (isStopAtTrackEndEnabled) {
            player.repeatMode = Player.REPEAT_MODE_OFF
            if (player.mediaItemCount > 1) {
                val currentItem = player.currentMediaItem ?: return
                val currentPositionMs = player.currentPosition
                val wasPlayWhenReady = player.playWhenReady
                player.setMediaItems(listOf(currentItem), 0, currentPositionMs)
                player.prepare()
                player.playWhenReady = wasPlayWhenReady
                isQueueCollapsed = true
            } else {
                // Nothing to collapse; a stale flag would make queue
                // sync and error advance treat this as a collapsed queue.
                isQueueCollapsed = false
            }
        } else {
            player.repeatMode = repeatModeConstant()
            isQueueCollapsed = false
        }
        player.shuffleModeEnabled = isShuffleEnabled
    }

    private fun repeatModeConstant(): Int = when (repeatModePreference) {
        "off" -> Player.REPEAT_MODE_OFF
        "one" -> Player.REPEAT_MODE_ONE
        else -> Player.REPEAT_MODE_ALL
    }

    fun updateRepeatModePreference(mode: String) {
        hasLiveUiPreferences = true
        repeatModePreference = mode
        withPlayer { player -> if (!isStopAtTrackEndEnabled) player.repeatMode = repeatModeConstant() }
    }

    fun updateShufflePreference(enabled: Boolean) {
        hasLiveUiPreferences = true
        isShuffleEnabled = enabled
        withPlayer { player -> player.shuffleModeEnabled = enabled }
    }

    // Notification seek increments, pushed from settings.
    @Volatile var skipForwardMs: Long = 30_000L
        private set
    @Volatile var skipBackwardMs: Long = 10_000L
        private set

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun updateSkipPreferences(forwardSeconds: Int, backwardSeconds: Int) {
        skipForwardMs = PlaybackGuardLogic.clampedSkipMs(forwardSeconds)
        skipBackwardMs = PlaybackGuardLogic.clampedSkipMs(backwardSeconds)
        // The system seek buttons read the player's increments, so a
        // settings change must reach the live player, not just ours.
        withPlayer { player ->
            player.setSeekForwardIncrementMs(skipForwardMs)
            player.setSeekBackIncrementMs(skipBackwardMs)
        }
    }

    val isCollapsedQueue: Boolean
        get() = isQueueCollapsed

    // Error advance while collapsed: the next track lives only in the
    // logical queue. False when there is nowhere to advance to.
    fun advanceToLogicalNextAfterError(): Boolean {
        if (!isQueueCollapsed) return false
        val currentPlayer = player ?: return false
        val queue = fullQueue
        val currentIndex = queue.indexOfFirst {
            it.id == currentPlayer.currentMediaItem?.mediaId
        }
        if (currentIndex < 0 || queue.size <= 1) return false
        val nextIndex = when {
            currentIndex + 1 in queue.indices -> currentIndex + 1
            repeatModePreference == "off" -> return false
            else -> 0
        }
        // Rebuilding from the logical queue also refreshes a renamed
        // next item, so no stale URI is handed to the player.
        val autoplay = currentPlayer.playWhenReady
        withPlayer { player ->
            applyQueueInternal(player, queue, nextIndex, 0L, autoplay, preserve = false)
        }
        return true
    }

    // Service-UI bridges; null without UI (disk fallbacks apply).
    @Volatile var onToggleFavoriteRequest: ((String) -> Unit)? = null
    @Volatile var favoriteStateProvider: ((String) -> Boolean)? = null

    // File gone (DECISIONS (bb)): UI removes the row and advances. Null
    // without UI — the service skips and the next rescan deletes the row.
    @Volatile var onTrackFileMissing: ((String) -> Unit)? = null

    // URI dead but file exists: UI clears the stored URI and rescans.
    @Volatile var onTrackUriDead: ((String) -> Unit)? = null

    // External seek: re-arm the resume guard to the new target.
    @Volatile var onExternalSeek: ((trackId: String, targetMs: Long) -> Unit)? = null

    // End-of-track sleep fired: clear the mode and restore the full
    // queue paused, instead of leaving a one-item queue behind.
    fun onStopAtTrackEndEnded() {
        if (!isStopAtTrackEndEnabled) return
        isStopAtTrackEndEnabled = false
        val wasQueueCollapsed = isQueueCollapsed
        isQueueCollapsed = false
        withPlayer { player ->
            player.repeatMode = repeatModeConstant()
            if (wasQueueCollapsed && fullQueue.isNotEmpty()) {
                applyQueueInternal(player, fullQueue, 0, 0L, autoplay = false, preserve = true)
            }
            player.playWhenReady = false
        }
        notifyChanged()
    }

    // Swap the dead URI for the file path, retry at the same position.
    // Both queues are searched by id: while collapsed the player index
    // is always 0 and says nothing about the logical position.
    fun repairCurrentUri(trackId: String, path: String): Boolean {
        fullQueue = fullQueue.map { if (it.id == trackId) it.copy(uri = path) else it }
        val item = fullQueue.firstOrNull { it.id == trackId } ?: return false
        val currentPlayer = player ?: return false
        val index = try {
            (0 until currentPlayer.mediaItemCount).firstOrNull {
                currentPlayer.getMediaItemAt(it).mediaId == trackId
            }
        } catch (t: Throwable) {
            Log.e(TAG, "repairCurrentUri lookup failed", t)
            null
        } ?: return false
        withPlayer { player ->
            val positionMs = player.currentPosition.coerceAtLeast(0L)
            val wasPlayWhenReady = player.playWhenReady
            player.replaceMediaItem(index, item.toMediaItem())
            player.seekTo(index, positionMs)
            player.prepare()
            player.playWhenReady = wasPlayWhenReady
            enforceSpeedOn(player)
        }
        notifyChanged()
        return true
    }

    fun playWhenReady(): Boolean = player?.playWhenReady == true

    @Volatile var onFavoriteStateChanged: (() -> Unit)? = null

    // Every switch/pause from any controller force-saves here (DECISIONS
    // (af)). Null after UI teardown: fallback writes to PositionStore.
    @Volatile var onPersistOutgoingPosition: ((trackId: String, positionMs: Long, durationMs: Long, hasEnded: Boolean) -> Unit)? = null

    private val positionThread = HandlerThread("pulse-position").apply { start() }
    private val positionHandler = Handler(positionThread.looper)

    // Never throttled; the fallback never runs on the caller's thread.
    fun persistOutgoingPosition(trackId: String, positionMs: Long, durationMs: Long, hasEnded: Boolean) {
        if (trackId.isBlank()) return
        if (!positionModePreference.recordsPositions) return
        val handler = onPersistOutgoingPosition
        if (handler != null) {
            try {
                handler(trackId, positionMs, durationMs, hasEnded)
            } catch (t: Throwable) {
                Log.e(TAG, "outgoing position save failed", t)
            }
            return
        }
        val context = appContext ?: return
        positionHandler.post {
            try {
                val store = PositionStore.getInstance(context)
                when (ResumeLogic.outgoingAction(positionMs, durationMs, hasEnded)) {
                    ResumeLogic.OutgoingAction.SAVE -> {
                        store.upsert(trackId, positionMs)
                        synchronized(savedPositionsLock) {
                            savedPositions = savedPositions + (trackId to positionMs)
                        }
                    }
                    ResumeLogic.OutgoingAction.CLEAR -> {
                        store.delete(trackId)
                        synchronized(savedPositionsLock) {
                            savedPositions = savedPositions - trackId
                        }
                    }
                    ResumeLogic.OutgoingAction.SKIP -> Unit
                }
                Log.i(TAG, "persistOutgoing id=$trackId pos=$positionMs ended=$hasEnded via=fallback")
            } catch (t: Throwable) {
                Log.e(TAG, "fallback outgoing position save failed", t)
            }
        }
    }

    private var periodicPersist: Runnable? = null

    // The UI loop dies with its process but background playback continues;
    // without this a long listen + process death resumes stale (DECISIONS (ba)).
    fun startPeriodicPositionPersist() {
        if (periodicPersist != null) return
        val runnable = object : Runnable {
            override fun run() {
                try {
                    val currentPlayer = player
                    val currentTrackId = currentPlayer?.currentMediaItem?.mediaId
                    if (currentPlayer != null && !currentTrackId.isNullOrBlank() && pendingPrompt == null &&
                        currentPlayer.playWhenReady && currentPlayer.playbackState != Player.STATE_ENDED &&
                        currentPlayer.playbackState != Player.STATE_IDLE
                    ) {
                        val durationMs = currentPlayer.duration
                        persistOutgoingPosition(
                            currentTrackId,
                            currentPlayer.currentPosition.coerceAtLeast(0L),
                            if (durationMs == C.TIME_UNSET) 0L else durationMs.coerceAtLeast(0L),
                            hasEnded = false,
                        )
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "periodic position persist failed", t)
                }
                mainHandler.postDelayed(this, PERIODIC_PERSIST_MS)
            }
        }
        periodicPersist = runnable
        mainHandler.postDelayed(runnable, PERIODIC_PERSIST_MS)
    }

    fun stopPeriodicPositionPersist() {
        periodicPersist?.let { mainHandler.removeCallbacks(it) }
        periodicPersist = null
    }

    // Force a notification repost after a mid-playback grant (DECISIONS (t)).
    @Volatile var onRefreshNotificationRequest: (() -> Unit)? = null

    fun requestNotificationRefresh() {
        try {
            onRefreshNotificationRequest?.invoke()
        } catch (t: Throwable) {
            Log.e(TAG, "notification refresh failed", t)
        }
    }

    // Disk fallback cache: avoid parsing the library per track change.
    // Reads on the caller (main) thread only consult the cache; a miss
    // warms it in the background and refreshes the buttons when ready.
    private val favoriteDiskLock = Any()
    @Volatile private var favoriteDiskCache: Set<String>? = null
    @Volatile private var favoriteDiskStamp: Pair<Long, Long>? = null
    @Volatile private var isFavoriteWarmInFlight = false

    private fun libraryFileStamp(context: Context): Pair<Long, Long> =
        File(context.filesDir, "library.json").let { it.lastModified() to it.length() }

    // Null on load failure: caching an empty set would report every
    // track as not favorite until the file stamp happened to change.
    private fun favoriteIdsFromDisk(context: Context): Set<String>? = synchronized(favoriteDiskLock) {
        val stamp = libraryFileStamp(context)
        val cached = favoriteDiskCache
        if (cached != null && stamp == favoriteDiskStamp) return cached
        val ids = try {
            LibraryRepository(context.filesDir).load()
                .tracks.filter { it.favorite }.map { it.id }.toSet()
        } catch (t: Throwable) {
            Log.e(TAG, "favorite disk load failed", t)
            return null
        }
        favoriteDiskCache = ids
        favoriteDiskStamp = stamp
        ids
    }

    private fun warmFavoriteCache(context: Context) {
        synchronized(favoriteDiskLock) {
            if (isFavoriteWarmInFlight) return
            isFavoriteWarmInFlight = true
        }
        positionHandler.post {
            try {
                if (favoriteIdsFromDisk(context) != null) {
                    mainHandler.post { onFavoriteStateChanged?.invoke() }
                }
            } finally {
                synchronized(favoriteDiskLock) { isFavoriteWarmInFlight = false }
            }
        }
    }

    fun requestToggleFavorite(trackId: String) {
        val handler = onToggleFavoriteRequest
        if (handler != null) {
            handler(trackId)
            return
        }
        // No UI: toggle in the persisted library, off the caller thread.
        val context = appContext ?: return
        positionHandler.post {
            // The UI may have appeared while this sat in the queue; its
            // in-memory library would overwrite a disk toggle on save.
            val liveHandler = onToggleFavoriteRequest
            if (liveHandler != null) {
                mainHandler.post { liveHandler(trackId) }
                return@post
            }
            try {
                synchronized(favoriteDiskLock) {
                    val repository = LibraryRepository(context.filesDir)
                    val libraryData = repository.load()
                    if (libraryData.tracks.none { it.id == trackId }) return@synchronized
                    val toggledTracks = Favorites.toggle(libraryData.tracks, trackId)
                    repository.save(libraryData.copy(tracks = toggledTracks))
                    favoriteDiskCache = toggledTracks.filter { it.favorite }.map { it.id }.toSet()
                    favoriteDiskStamp = libraryFileStamp(context)
                }
                mainHandler.post { onFavoriteStateChanged?.invoke() }
            } catch (t: Throwable) {
                Log.e(TAG, "notification favourite toggle failed", t)
            }
        }
    }

    fun isFavorite(trackId: String): Boolean {
        favoriteStateProvider?.let { return it(trackId) }
        val context = appContext ?: return false
        val cached = favoriteDiskCache
        if (cached != null && libraryFileStamp(context) == favoriteDiskStamp) {
            return trackId in cached
        }
        // Cache miss: never parse the library on the main thread for a
        // button icon; show not-favorite until the warm load refreshes.
        warmFavoriteCache(context)
        return false
    }

    fun setStopAtTrackEnd(isEnabled: Boolean) {
        isStopAtTrackEndEnabled = isEnabled
        withPlayer { player ->
            if (isEnabled) {
                applyRepeatAndShuffle(player)
            } else {
                val wasQueueCollapsed = isQueueCollapsed
                player.repeatMode = repeatModeConstant()
                isQueueCollapsed = false
                if (wasQueueCollapsed && fullQueue.isNotEmpty()) {
                    applyQueueInternal(player, fullQueue, 0, 0L, autoplay = false, preserve = true)
                }
            }
        }
    }

    // Last snapshot actually read from the player. A timed-out read
    // returns this instead of a fabricated empty state, which callers
    // would mistake for an empty queue or a stopped player.
    @Volatile
    private var lastSuccessfulSnapshot: PlaybackSnapshot? = null

    fun snapshot(): PlaybackSnapshot {
        // Still binding: report the intended item, not a blank snapshot.
        val currentPlayer = player ?: run {
            val pendingSnapshot = pendingQueue
            val item = pendingSnapshot?.items?.getOrNull(pendingSnapshot.startIndex)
            return if (item != null) {
                PlaybackSnapshot(
                    playWhenReady = pendingSnapshot.autoplay,
                    currentId = item.id,
                    positionMs = pendingSnapshot.startPositionMs.coerceAtLeast(0L),
                    durationMs = item.durationMs,
                    error = lastError,
                    isPlayerBound = false,
                )
            } else {
                PlaybackSnapshot(error = lastError, isPlayerBound = false)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return try {
                readSnapshot(currentPlayer)
            } catch (t: Throwable) {
                lastSuccessfulSnapshot
                    ?: PlaybackSnapshot(error = lastError, isPlayerBound = false)
            }
        }
        val snapshotLatch = CountDownLatch(1)
        var snapshotResult: PlaybackSnapshot? = null
        mainHandler.post {
            snapshotResult = try { readSnapshot(currentPlayer) } catch (t: Throwable) { null }
            snapshotLatch.countDown()
        }
        return try {
            snapshotLatch.await(SNAPSHOT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            snapshotResult ?: lastSuccessfulSnapshot
                ?: PlaybackSnapshot(error = lastError, isPlayerBound = false)
        } catch (t: Throwable) {
            lastSuccessfulSnapshot
                ?: PlaybackSnapshot(error = lastError, isPlayerBound = false)
        }
    }

    private fun readSnapshot(player: ExoPlayer): PlaybackSnapshot {
        val durationMs = player.duration
        val snapshot = PlaybackSnapshot(
            isPlayerBound = true,
            isPlaying = player.isPlaying,
            playWhenReady = player.playWhenReady,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = if (durationMs == C.TIME_UNSET) 0L else durationMs.coerceAtLeast(0L),
            currentId = player.currentMediaItem?.mediaId ?: "",
            hasEnded = player.playbackState == Player.STATE_ENDED,
            volume = player.volume,
            error = lastError,
        )
        lastSuccessfulSnapshot = snapshot
        return snapshot
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    // Dedicated thread: main-looper delays can freeze while audio plays.
    private val sleepThread = HandlerThread("pulse-sleep").apply { start() }
    private val sleepHandler = Handler(sleepThread.looper)

    // Runs on the main looper (ExoPlayer's thread); never throws.
    fun withPlayer(block: (ExoPlayer) -> Unit) {
        val currentPlayer = player ?: return
        val run: () -> Unit = {
            // A queued operation must not run against a player that a
            // rebuilt service has already replaced.
            if (player === currentPlayer) {
                try {
                    block(currentPlayer)
                } catch (t: Throwable) {
                    Log.e(TAG, "player op failed", t)
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else mainHandler.post(run)
    }

    // Timed sleep: persisted deadline + alarm; ticks re-check the wall clock.

    private const val SLEEP_PREFS_NAME = "pulse_playback"
    private const val KEY_SLEEP_DEADLINE = "sleep_deadline_ms"
    private const val KEY_SLEEP_FADE = "sleep_fade_seconds"

    const val SLEEP_TIMER_ACTION = "dev.pulse.kmp.SLEEP_TIMER_FIRE"
    private const val SLEEP_ALARM_REQUEST = 7331
    private const val SLEEP_HOLD_MS = 120_000L

    @Volatile
    private var appContext: Context? = null

    @Volatile
    var sleepDeadlineMs: Long = 0L
        private set

    @Volatile
    private var sleepFadeSeconds: Int = 0

    @Volatile
    private var sleepFadeBaseVolume: Float? = null

    @Volatile
    private var sleepFireRunnable: Runnable? = null

    @Volatile
    private var sleepFadeRunnable: Runnable? = null

    // The alarm and the tick thread can both reach fireSleepTimer;
    // only the first may act, or the sleep hold gets overwritten.
    private val sleepFireLock = Any()

    // Bumped whenever the timer is set, rescheduled or fired, so a
    // fade tick from a previous schedule can never write volume again
    // after the alarm path already restored it.
    @Volatile
    private var sleepGeneration = 0L

    fun setAppContext(context: Context) {
        appContext = context.applicationContext
    }

    private fun persistSleepTimer() {
        try {
            val context = appContext ?: return
            val editor = context.getSharedPreferences(SLEEP_PREFS_NAME, Context.MODE_PRIVATE).edit()
            if (sleepDeadlineMs > 0L) {
                editor.putLong(KEY_SLEEP_DEADLINE, sleepDeadlineMs)
                editor.putInt(KEY_SLEEP_FADE, sleepFadeSeconds)
            } else {
                editor.remove(KEY_SLEEP_DEADLINE)
                editor.remove(KEY_SLEEP_FADE)
            }
            // commit(), not apply(): the deadline must survive an immediate kill.
            editor.commit()
        } catch (t: Throwable) {
            Log.e(TAG, "persist sleep timer failed", t)
        }
    }

    fun setSleepTimer(deadlineMs: Long, fadeOutSeconds: Int) {
        sleepGeneration++
        synchronized(sleepFireLock) {
            sleepDeadlineMs = if (deadlineMs > 0L) deadlineMs else 0L
            sleepFadeSeconds = fadeOutSeconds.coerceAtLeast(0)
            persistSleepTimer()
        }
        mainHandler.post { scheduleSleepTimer() }
    }

    // Past deadlines are dropped, never fired.
    fun restoreSleepTimer(context: Context) {
        setAppContext(context)
        try {
            val preferences = context.getSharedPreferences(SLEEP_PREFS_NAME, Context.MODE_PRIVATE)
            val deadline = preferences.getLong(KEY_SLEEP_DEADLINE, 0L)
            if (deadline > System.currentTimeMillis()) {
                sleepDeadlineMs = deadline
                sleepFadeSeconds = preferences.getInt(KEY_SLEEP_FADE, 0)
                mainHandler.post { scheduleSleepTimer() }
            } else if (deadline > 0L) {
                sleepDeadlineMs = 0L
                persistSleepTimer()
                cancelSleepAlarm()
            }
        } catch (t: Throwable) {
            Log.e(TAG, "restore sleep timer failed", t)
        }
    }

    fun onUserSetVolume(volume: Float) {
        if (sleepFadeBaseVolume != null) sleepFadeBaseVolume = volume
    }

    private fun cancelSleepRunnables() {
        sleepFireRunnable?.let {
            mainHandler.removeCallbacks(it)
            sleepHandler.removeCallbacks(it)
        }
        sleepFadeRunnable?.let {
            mainHandler.removeCallbacks(it)
            sleepHandler.removeCallbacks(it)
        }
        sleepFireRunnable = null
        sleepFadeRunnable = null
    }

    private fun updateSleepAlarm() {
        try {
            val context = appContext ?: return
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val pendingIntent = sleepAlarmPendingIntent(context)
            val deadline = sleepDeadlineMs
            if (deadline <= 0L) {
                alarmManager.cancel(pendingIntent)
                return
            }
            // Backup only (DECISIONS (e)); setAlarmClock can throw, hence the fallback.
            val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            val showIntent = if (launchIntent != null) {
                PendingIntent.getActivity(
                    context,
                    SLEEP_ALARM_REQUEST + 1,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            } else {
                pendingIntent
            }
            try {
                alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(deadline, showIntent), pendingIntent)
            } catch (t: Throwable) {
                Log.e(TAG, "setAlarmClock failed, trying exact alarm", t)
                val canScheduleExactAlarm = Build.VERSION.SDK_INT < 31 || alarmManager.canScheduleExactAlarms()
                when {
                    canScheduleExactAlarm && Build.VERSION.SDK_INT >= 23 ->
                        alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, pendingIntent)
                    canScheduleExactAlarm ->
                        alarmManager.setExact(AlarmManager.RTC_WAKEUP, deadline, pendingIntent)
                    Build.VERSION.SDK_INT >= 23 ->
                        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, pendingIntent)
                    else ->
                        alarmManager.set(AlarmManager.RTC_WAKEUP, deadline, pendingIntent)
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "update sleep alarm failed", t)
        }
    }

    private fun sleepAlarmPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, SleepTimerAlarmReceiver::class.java)
            .setAction(SLEEP_TIMER_ACTION)
        return PendingIntent.getBroadcast(
            context, SLEEP_ALARM_REQUEST, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun cancelSleepAlarm() {
        try {
            val context = appContext ?: return
            val alarmManager =
                context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            alarmManager.cancel(sleepAlarmPendingIntent(context))
        } catch (error: Throwable) {
            Log.e(TAG, "cancel sleep alarm failed", error)
        }
    }

    fun onSleepAlarmFired(context: Context) {
        setAppContext(context)
        val run = check@{
            if (sleepDeadlineMs <= 0L) {
                try {
                    val preferences = context.getSharedPreferences(SLEEP_PREFS_NAME, Context.MODE_PRIVATE)
                    val persistedDeadlineMs = preferences.getLong(KEY_SLEEP_DEADLINE, 0L)
                    if (persistedDeadlineMs > 0L) {
                        sleepDeadlineMs = persistedDeadlineMs
                        sleepFadeSeconds = preferences.getInt(KEY_SLEEP_FADE, 0)
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "alarm fired: read persisted deadline failed", t)
                }
            }
            val deadline = sleepDeadlineMs
            if (deadline <= 0L) return@check
            if (System.currentTimeMillis() >= deadline - SLEEP_ALARM_TOLERANCE_MS) {
                fireSleepTimer()
            } else {
                scheduleSleepTimer()
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else mainHandler.post(run)
    }

    private fun scheduleSleepTimer() {
        val generation = ++sleepGeneration
        updateSleepAlarm()
        cancelSleepRunnables()
        sleepFadeBaseVolume?.let { baseVolume ->
            sleepFadeBaseVolume = null
            withPlayer { it.volume = baseVolume }
        }
        val deadline = sleepDeadlineMs
        if (deadline <= 0L) return
        val remaining = deadline - System.currentTimeMillis()
        if (remaining <= 0L) {
            fireSleepTimer()
            return
        }
        val fireRunnable = Runnable { onSleepFireTick() }
        sleepFireRunnable = fireRunnable
        // Short steps: Doze can drop one long callback.
        sleepHandler.postDelayed(fireRunnable, remaining.coerceAtMost(SLEEP_TICK_MS))
        val fadeMs = sleepFadeSeconds * 1000L
        if (fadeMs > 0L) {
            val fadeRunnable = Runnable { onSleepFadeTick(generation) }
            sleepFadeRunnable = fadeRunnable
            sleepHandler.postDelayed(fadeRunnable, (remaining - fadeMs).coerceAtLeast(0L))
        }
    }

    private fun onSleepFireTick() {
        val remaining = sleepDeadlineMs - System.currentTimeMillis()
        if (sleepDeadlineMs <= 0L) return
        if (remaining > 0L) {
            val fireRunnable = Runnable { onSleepFireTick() }
            sleepFireRunnable = fireRunnable
            sleepHandler.postDelayed(fireRunnable, remaining.coerceAtMost(SLEEP_TICK_MS))
            return
        }
        fireSleepTimer()
    }

    private fun onSleepFadeTick(generation: Long) {
        if (generation != sleepGeneration) return
        val deadline = sleepDeadlineMs
        if (deadline <= 0L) return
        val fadeMs = sleepFadeSeconds * 1000L
        val remaining = deadline - System.currentTimeMillis()
        if (remaining <= 0L || fadeMs <= 0L) return
        val fadeProgress = (1.0 - remaining.toDouble() / fadeMs.toDouble()).coerceIn(0.0, 1.0)
        withPlayer { player ->
            // Posted to main: the timer may have fired meanwhile and
            // restored the volume; a stale tick must not undo that.
            if (generation != sleepGeneration) return@withPlayer
            if (sleepFadeBaseVolume == null) sleepFadeBaseVolume = player.volume
            val baseVolume = sleepFadeBaseVolume ?: player.volume
            player.volume = (baseVolume * (1.0 - fadeProgress)).toFloat().coerceIn(0f, 1f)
        }
        if (generation != sleepGeneration) return
        val fadeRunnable = Runnable { onSleepFadeTick(generation) }
        sleepFadeRunnable = fadeRunnable
        sleepHandler.postDelayed(fadeRunnable, SLEEP_FADE_TICK_MS)
    }

    private fun fireSleepTimer() {
        sleepGeneration++
        synchronized(sleepFireLock) {
            // Already fired (alarm and tick raced): the first call
            // cleared the deadline and armed the hold; do not redo it.
            if (sleepDeadlineMs <= 0L) return
            // Hold only if the timer actually stopped playback; otherwise
            // it would swallow the user's next explicit play.
            val wasPlaying = snapshot().let { it.isPlaying || it.playWhenReady }
            isSleepHoldArmed = wasPlaying
            sleepHoldUntilMs =
                if (wasPlaying) System.currentTimeMillis() + SLEEP_HOLD_MS else 0L
            cancelSleepAlarm()
            cancelSleepRunnables()
            val baseVolume = sleepFadeBaseVolume
            sleepFadeBaseVolume = null
            sleepDeadlineMs = 0L
            persistSleepTimer()
            withPlayer { player ->
                player.pause()
                player.playWhenReady = false
                if (baseVolume != null) player.volume = baseVolume
            }
        }
        notifyChanged()
    }

    fun pauseIfSleepHeld() {
        if (!sleepHoldActive()) return
        withPlayer { player ->
            player.pause()
            player.playWhenReady = false
        }
    }
}
