package dev.pulse.kmp.playback

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One queue entry (uri is the raw file path / URL). */
data class QueueItemData(
    val id: String,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
)

fun QueueItemData.toMediaItem(): MediaItem {
    val uri = dev.pulse.kmp.data.MediaPaths.mediaUri(uri)
    return MediaItem.Builder()
        .setMediaId(id)
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                // Artwork URI = audio URI; BitmapLoader extracts embedded picture.
                .setArtworkUri(android.net.Uri.parse(uri))
                .build()
        )
        .build()
}

fun List<QueueItemData>.toMediaItems(): List<MediaItem> = map { it.toMediaItem() }

/** A point-in-time view of the player, read by the UI. */
data class PlaybackSnapshot(
    val playing: Boolean = false,
    /** Play intent: true while buffering / focus-ducked, where [playing] is false. Toggle and play/pause icons follow this; [playing] stays for animation. */
    val playWhenReady: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val currentId: String = "",
    val ended: Boolean = false,
    val volume: Float = 1f,
    /** Last player error (code name + message), null when healthy. */
    val error: String? = null,
    /** False = pending placeholder while binding; must NEVER be persisted (see ResumeLogic). */
    val playerBound: Boolean = false,
)

/**
 * Process-local playback state: queue, repeat/shuffle, sleep timer.
 * Sleep deadline enforced here (persisted + AlarmManager), never on a UI timer.
 */
object PlaybackStore {

    private const val TAG = "PulsePlaybackStore"

    /** Service-side position save cadence; worst-case loss on process death. */
    private const val PERIODIC_PERSIST_MS = 10_000L

    @Volatile
    var player: ExoPlayer? = null

    /** The full logical queue; the player's list may be a collapsed view of it. */
    @Volatile
    var fullQueue: List<QueueItemData> = emptyList()
        private set

    /** Adopt rebuilt queue as logical queue without touching the player. */
    fun restoreFullQueue(items: List<QueueItemData>) {
        fullQueue = items
    }

    /** A setQueue that arrived before the service existed; applied in onCreate. */
    @Volatile
    var pendingQueue: PendingQueue? = null

    data class PendingQueue(
        val items: List<QueueItemData>,
        val startIndex: Int,
        val startPositionMs: Long,
        val autoplay: Boolean,
    )

    @Volatile
    var stopAtTrackEnd: Boolean = false

    var repeatModePref: String = "all"
    var shufflePref: Boolean = false

    /** Playback-position mode: off / ask / auto (default) (DECISIONS (as)). */
    @Volatile
    var positionModePref: dev.pulse.kmp.data.ResumeLogic.PositionMode =
        dev.pulse.kmp.data.ResumeLogic.PositionMode.AUTO
        private set

    /** Saved positions mirror so skip/resume decisions need no disk read. */
    @Volatile
    private var savedPositions: Map<String, Long> = emptyMap()

    fun updatePositionModePref(mode: dev.pulse.kmp.data.ResumeLogic.PositionMode) {
        positionModePref = mode
    }

    fun updateSavedPositions(positions: Map<String, Long>) {
        savedPositions = positions
    }

    /**
     * Jump-or-restart prompt (DECISIONS (as)): landing on a track with a
     * saved position pauses and asks; default and 5s timeout restart
     * from the beginning, only an explicit choice jumps. Lives here,
     * not the UI, so auto-advance and external skips (notification /
     * headset, app in background) pause, ask and time out the same way
     * instead of playing on or getting stuck forever.
     */
    data class ResumePrompt(
        val trackId: String,
        val title: String,
        val savedMs: Long,
        val deadlineMs: Long,
    )

    @Volatile
    var pendingPrompt: ResumePrompt? = null
        private set

    /** UI mirror of [pendingPrompt]; null callback (background) still times out. */
    @Volatile
    var onPromptChanged: ((ResumePrompt?) -> Unit)? = null

    /** Restart chosen: the UI resume guard must let new progress overwrite. */
    @Volatile
    var onPromptRestart: ((String) -> Unit)? = null

    /** AUTO mode jumped: the UI resume guard must protect the target. */
    @Volatile
    var onAutoJump: ((String, Long) -> Unit)? = null

    @Volatile
    private var promptAutoplay: Boolean = false

    @Volatile
    var promptRaisedAtMs: Long = 0L
        private set

    private var promptTimeout: Runnable? = null

    /**
     * An in-app start was chosen without asking (session restore,
     * delete successor): the next landing must not prompt. Time-boxed
     * so a suppressed start that produces no transition cannot swallow
     * a later real prompt.
     */
    @Volatile
    private var suppressPromptUntilMs: Long = 0L

    fun suppressNextPrompt() {
        suppressPromptUntilMs = System.currentTimeMillis() + 3_000L
    }

    private fun consumeSuppressPrompt(): Boolean {
        val until = suppressPromptUntilMs
        suppressPromptUntilMs = 0L
        return System.currentTimeMillis() <= until
    }

    /**
     * A track just became current (tap, next/previous, auto-advance,
     * external skip). Returns true when a prompt was raised and
     * playback paused to wait for the answer.
     */
    fun onTrackLanded(itemId: String): Boolean {
        // A prompt for a track we have already left (external skip,
        // queue rebuild) must not linger over the new track or fire
        // its timeout seek against it.
        val stale = pendingPrompt
        if (stale != null && stale.trackId != itemId) clearPendingPrompt()
        if (consumeSuppressPrompt()) return false
        val item = fullQueue.firstOrNull { it.id == itemId } ?: return false
        val landing = dev.pulse.kmp.data.ResumeLogic.landing(
            savedPositions[itemId], item.durationMs, positionModePref,
        )
        if (landing.action == dev.pulse.kmp.data.ResumeLogic.LandingAction.RESTART) return false
        val target = landing.targetMs
        val p = player ?: return false
        // Long-file seek diagnosis: the extractor's own duration can
        // disagree with the scanned (MediaStore) duration when an MP3
        // has no Xing/VBRI seek header — Media3 then guesses from the
        // first frame's bitrate, so a VBR file's seek map (and total
        // time) can be far off even though the saved position, display
        // and seek target arithmetic are exact Long milliseconds.
        // Log both so a field report can tell which case it is.
        val playerDurationMs = if (p.duration == C.TIME_UNSET) 0L else p.duration
        if (playerDurationMs > 0L && item.durationMs > 0L) {
            val ratio = playerDurationMs.toDouble() / item.durationMs.toDouble()
            if (ratio < 0.98 || ratio > 1.02) {
                Log.w(
                    TAG,
                    "duration mismatch id=$itemId playerDur=$playerDurationMs " +
                        "knownDur=${item.durationMs} ratio=$ratio target=$target",
                )
            }
        }
        // Only a fresh landing near 0 asks/jumps; a metadata replace or
        // queue rebuild that keeps the current position must not interrupt.
        if (p.currentPosition > dev.pulse.kmp.data.ResumeLogic.NEAR_END_MS) return false
        if (landing.action == dev.pulse.kmp.data.ResumeLogic.LandingAction.JUMP) {
            // AUTO mode: no question, straight to the saved position.
            onAutoJump?.invoke(itemId, target)
            Log.i(TAG, "resume auto-jump id=$itemId saved=$target")
            withPlayer { it.seekTo(target) }
            notifyChanged()
            return false
        }
        promptAutoplay = p.playWhenReady
        val prompt = ResumePrompt(
            trackId = itemId,
            title = item.title,
            savedMs = target,
            deadlineMs = System.currentTimeMillis() +
                dev.pulse.kmp.data.ResumeLogic.PROMPT_TIMEOUT_MS,
        )
        pendingPrompt = prompt
        promptRaisedAtMs = System.currentTimeMillis()
        Log.i(TAG, "resume prompt id=$itemId saved=$target autoplay=$promptAutoplay")
        withPlayer { it.pause() }
        promptTimeout?.let { mainHandler.removeCallbacks(it) }
        val timeout = Runnable { answerPrompt(jump = false) }
        promptTimeout = timeout
        mainHandler.postDelayed(
            timeout, dev.pulse.kmp.data.ResumeLogic.PROMPT_TIMEOUT_MS,
        )
        onPromptChanged?.invoke(prompt)
        notifyChanged()
        return true
    }

    /** Answer (or dismiss/timeout = restart) the pending prompt. */
    fun answerPrompt(jump: Boolean) {
        val prompt = pendingPrompt ?: return
        pendingPrompt = null
        promptTimeout?.let { mainHandler.removeCallbacks(it) }
        promptTimeout = null
        onPromptChanged?.invoke(null)
        val autoplay = promptAutoplay
        if (!jump) onPromptRestart?.invoke(prompt.trackId)
        Log.i(TAG, "resume prompt answered jump=$jump id=${prompt.trackId}")
        withPlayer { p ->
            if (p.currentMediaItem?.mediaId == prompt.trackId) {
                p.seekTo(if (jump) prompt.savedMs else 0L)
                if (autoplay) p.play()
                enforceSpeedOn(p)
            }
        }
        notifyChanged()
    }

    /** User pressed play / seeked while a prompt was up: restart wins. */
    fun dismissPromptAsRestart() {
        val prompt = pendingPrompt ?: return
        onPromptRestart?.invoke(prompt.trackId)
        clearPendingPrompt()
    }

    /** Drop the prompt without answering it (stale track, teardown). */
    fun clearPendingPrompt() {
        if (pendingPrompt == null) return
        pendingPrompt = null
        promptTimeout?.let { mainHandler.removeCallbacks(it) }
        promptTimeout = null
        onPromptChanged?.invoke(null)
    }

    /** User-chosen speed; player/session rewrites get put back to this. */
    @Volatile
    var desiredSpeed: Float = 1f
        private set

    @Volatile
    var collapsed: Boolean = false

    /** Notified (on the main thread) whenever the player reports a change. */
    @Volatile
    var onStateChanged: (() -> Unit)? = null

    /** Surfaced via [PlaybackSnapshot.error]; failures must never be silent (DECISIONS (i)). */
    @Volatile
    var lastError: String? = null
        private set

    fun reportError(error: androidx.media3.common.PlaybackException) {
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
        val cb = onStateChanged ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) cb() else mainHandler.post(cb)
    }

    // transport

    fun setQueue(
        items: List<QueueItemData>,
        startIndex: Int,
        startPositionMs: Long,
        autoplay: Boolean,
        suppressPrompt: Boolean = false,
    ) {
        if (suppressPrompt) suppressNextPrompt()
        if (autoplay) clearSleepHold()
        fullQueue = items
        val p = player
        if (p == null) {
            pendingQueue = PendingQueue(items, startIndex, startPositionMs, autoplay)
            return
        }
        withPlayer { applyQueueInternal(it, items, startIndex, startPositionMs, autoplay, preserve = false) }
    }

    /**
     * Sync the queue without disturbing playback (docs/DECISIONS.md (ap)):
     * apply only the diff (remove/insert/move/replace single items), never
     * setMediaItems + seek + prepare. Deleting or renaming a track that is
     * not playing must not pause the current one or flash the UI. A
     * metadata-only replace of the current item (same URI, new title) is
     * seamless in Media3; a URI change on the current item is deferred
     * until that item is next seeked to, so a rename never interrupts it.
     */
    fun syncQueue(items: List<QueueItemData>) {
        val old = fullQueue
        fullQueue = items
        if (collapsed) return // the restore path re-applies the full queue
        if (old == items) return
        if (player == null) {
            // Service not bound yet: keep the pending queue in step so a
            // delete/rename before bind is not replayed from stale items.
            pendingQueue?.let { pending ->
                val startId = pending.items.getOrNull(pending.startIndex)?.id
                val newIndex = items.indexOfFirst { it.id == startId }
                pendingQueue = when {
                    items.isEmpty() -> null
                    newIndex >= 0 -> pending.copy(items = items, startIndex = newIndex)
                    else -> pending.copy(
                        items = items,
                        startIndex = pending.startIndex.coerceIn(0, items.size - 1),
                        startPositionMs = 0L,
                    )
                }
            }
            return
        }
        withPlayer { p ->
            val playerIds = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId }
            if (playerIds != old.map { it.id }) {
                // Player does not hold the queue we think it does (resumption,
                // pending queue): fall back to a preserving rebuild.
                applyQueueInternal(p, items, 0, 0L, autoplay = false, preserve = true)
                return@withPlayer
            }
            val currentIndex = p.currentMediaItemIndex
            val wasEmpty = p.mediaItemCount == 0
            val ops = dev.pulse.kmp.data.QueueDiff.diff(old, items) { it.id }
            for (op in ops) {
                when (op) {
                    is dev.pulse.kmp.data.QueueDiff.Op.Remove -> p.removeMediaItem(op.index)
                    is dev.pulse.kmp.data.QueueDiff.Op.Insert<*> ->
                        p.addMediaItem(op.index, (op.item as QueueItemData).toMediaItem())
                    is dev.pulse.kmp.data.QueueDiff.Op.Move -> p.moveMediaItem(op.fromIndex, op.toIndex)
                    is dev.pulse.kmp.data.QueueDiff.Op.Replace<*> -> {
                        val item = op.item as QueueItemData
                        val playingThis = op.index == p.currentMediaItemIndex &&
                            p.currentMediaItem?.mediaId == item.id
                        val sameUri = old.firstOrNull { it.id == item.id }?.uri == item.uri
                        if (!playingThis || sameUri) {
                            p.replaceMediaItem(op.index, item.toMediaItem())
                        }
                    }
                }
            }
            if (wasEmpty && items.isNotEmpty()) p.prepare()
            if (currentIndex != p.currentMediaItemIndex) {
                Log.i(TAG, "syncQueue ops=${ops.size} current $currentIndex->${p.currentMediaItemIndex}")
            }
        }
    }

    /** Refresh a stale player item (renamed file) before it becomes current. */
    private fun refreshItemIfStale(p: ExoPlayer, index: Int) {
        if (collapsed || index !in 0 until p.mediaItemCount) return
        val want = fullQueue.getOrNull(index) ?: return
        val have = p.getMediaItemAt(index)
        if (have.mediaId != want.id) return
        val wantUri = dev.pulse.kmp.data.MediaPaths.mediaUri(want.uri)
        if (have.localConfiguration?.uri?.toString() != wantUri) {
            p.replaceMediaItem(index, want.toMediaItem())
        }
    }

    /** True if player already has this playlist loaded (seek instead of rebuild). */
    fun queueReadyForSeek(ids: List<String>): Boolean {
        val p = player ?: return false
        if (collapsed || ids.isEmpty()) return false
        if (fullQueue.map { it.id } != ids) return false
        return try {
            p.mediaItemCount == ids.size
        } catch (t: Throwable) {
            false
        }
    }

    fun seekToIndex(index: Int, positionMs: Long, autoplay: Boolean) {
        if (autoplay) clearSleepHold()
        withPlayer { p ->
            if (index in 0 until p.mediaItemCount) {
                refreshItemIfStale(p, index)
                p.seekTo(index, positionMs)
                p.prepare()
                p.playWhenReady = autoplay
                if (autoplay) p.play()
                enforceSpeedOn(p)
            }
        }
    }

    /**
     * Sleep timer paused playback; external controllers must not restart it
     * right away (headset reconnects auto-play). The hold expires so an
     * explicit play later is never locked out forever.
     */
    @Volatile
    var sleepHold: Boolean = false
        private set

    @Volatile
    private var sleepHoldUntilMs: Long = 0L

    private fun sleepHoldActive(): Boolean {
        if (!sleepHold) return false
        if (System.currentTimeMillis() > sleepHoldUntilMs) {
            sleepHold = false
            sleepHoldUntilMs = 0L
            return false
        }
        return true
    }

    private fun clearSleepHold() {
        sleepHold = false
        sleepHoldUntilMs = 0L
    }

    /**
     * Explicit seek from any controller, with its target: the UI arms its
     * resume guard to the target and persists the target directly instead
     * of force-saving a not-yet-landed snapshot.
     */
    @Volatile
    var onExplicitSeek: ((trackId: String, targetMs: Long) -> Unit)? = null

    /** After a playback error the player sits IDLE and play() alone does nothing. */
    private fun prepareIfIdle(p: ExoPlayer) {
        if (p.playbackState == Player.STATE_IDLE && p.mediaItemCount > 0) p.prepare()
    }

    fun play() = withPlayer { p ->
        if (sleepHoldActive()) return@withPlayer
        prepareIfIdle(p)
        p.play()
    }

    fun playFromUser() {
        clearSleepHold()
        withPlayer { p ->
            prepareIfIdle(p)
            p.play()
        }
    }

    fun pause() = withPlayer { it.pause() }

    /** UI next/previous always mean neighbouring item, even under repeat-one. */
    fun next() = stepQueue(+1)
    fun previous() = stepQueue(-1)

    private fun stepQueue(delta: Int) = withPlayer { p ->
        clearSleepHold()
        if (collapsed) {
            // Player holds one item; neighbour lives in the logical queue.
            // Never wrap-replay the same track as "next".
            val queue = fullQueue
            if (queue.size <= 1) return@withPlayer
            val curId = p.currentMediaItem?.mediaId
            val curIdx = queue.indexOfFirst { it.id == curId }
            if (curIdx < 0) return@withPlayer
            val nextIdx = if (shufflePref && delta > 0) {
                // Collapsed player lost Media3's shuffle order; pick a random
                // other track instead of the linear neighbour.
                var pick = curIdx
                while (pick == curIdx) pick = kotlin.random.Random.nextInt(queue.size)
                pick
            } else {
                val raw = curIdx + delta
                when {
                    raw in queue.indices -> raw
                    repeatModePref == "off" -> return@withPlayer
                    else -> Math.floorMod(raw, queue.size)
                }
            }
            applyQueueInternal(p, queue, nextIdx, 0L, autoplay = true, preserve = false)
            return@withPlayer
        }
        val count = p.mediaItemCount
        if (count <= 0) return@withPlayer
        // Timeline window math honours shuffle order; repeat-one still steps
        // to a neighbour for manual next/previous, repeat-off stops at ends.
        val repeat = if (repeatModePref == "off") Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ALL
        val next = if (delta > 0) {
            p.currentTimeline.getNextWindowIndex(p.currentMediaItemIndex, repeat, shufflePref)
        } else {
            p.currentTimeline.getPreviousWindowIndex(p.currentMediaItemIndex, repeat, shufflePref)
        }
        if (next == C.INDEX_UNSET || next !in 0 until count) return@withPlayer
        refreshItemIfStale(p, next)
        // Land at 0; the transition hook pauses and asks jump-or-restart
        // when the landed track has a saved position.
        p.seekTo(next, 0L)
        prepareIfIdle(p)
        p.playWhenReady = true
        p.play()
        enforceSpeedOn(p)
    }

    fun seekTo(positionMs: Long) {
        dismissPromptAsRestart()
        val target = positionMs.coerceAtLeast(0L)
        val trackId = snapshot().currentId
        if (trackId.isNotBlank()) onExplicitSeek?.invoke(trackId, target)
        withPlayer { it.seekTo(target) }
    }

    fun seekBy(deltaMs: Long) {
        // Same rule as seekTo: seeking while the jump-or-restart
        // prompt is up answers it (restart), so the seek target is
        // the user's chosen position — without this, a notification
        // seek during the prompt persisted a target computed from
        // the paused-at-zero landing over the saved position while
        // the prompt timeout could still seek back to 0.
        dismissPromptAsRestart()
        val snap = snapshot()
        val target = (snap.positionMs + deltaMs).coerceAtLeast(0L)
        if (snap.currentId.isNotBlank()) onExplicitSeek?.invoke(snap.currentId, target)
        withPlayer { it.seekTo(target) }
    }

    fun setVolume(volume: Float) {
        onUserSetVolume(volume)
        withPlayer { it.volume = volume.coerceIn(0f, 1f) }
    }

    fun setSpeed(speed: Float) {
        desiredSpeed = speed.coerceIn(0.5f, 2f)
        withPlayer { enforceSpeedOn(it) }
    }

    /** Put the player back on [desiredSpeed] if something else moved it. */
    fun enforceSpeed() {
        val p = player ?: return
        val run = { enforceSpeedOn(p) }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else mainHandler.post(run)
    }

    /** prepare() applies playback parameters after it returns. Check again once it has. */
    fun enforceSpeedSoon() {
        mainHandler.postDelayed({ enforceSpeed() }, 400L)
    }

    private var enforcingSpeed = false

    private fun enforceSpeedOn(p: ExoPlayer) {
        if (enforcingSpeed) return
        val want = desiredSpeed
        if (kotlin.math.abs(p.playbackParameters.speed - want) <= 0.02f) return
        enforcingSpeed = true
        try {
            p.setPlaybackSpeed(want)
        } finally {
            enforcingSpeed = false
        }
    }

    /** Sleep mirrors in the UI must clear when playback is torn down here. */
    @Volatile
    var onSleepStateCleared: (() -> Unit)? = null

    fun stopPlayback() {
        clearPendingPrompt()
        setSleepTimer(0L, 0)
        stopAtTrackEnd = false
        clearSleepHold()
        pendingQueue = null
        fullQueue = emptyList()
        withPlayer { p ->
            p.stop()
            p.clearMediaItems()
        }
        collapsed = false
        onSleepStateCleared?.invoke()
    }

    /** Service destroyed: a rebuilt service must resume from persisted state, not a stale queue. */
    fun onServiceDestroyed() {
        clearPendingPrompt()
        fullQueue = emptyList()
        pendingQueue = null
        collapsed = false
        // End-of-track sleep must not leak into the next service/queue.
        stopAtTrackEnd = false
        onSleepStateCleared?.invoke()
    }

    /**
     * Load persisted settings into the store (service created without UI:
     * resumption/headset start must honour repeat/shuffle/skip/speed/volume).
     */
    fun applyPersistedSettings(context: Context) {
        setAppContext(context)
        try {
            val settings = dev.pulse.kmp.data.LibraryRepository(context.filesDir).load().settings
            // A bound player with items is live UI state: persisted defaults
            // must not overwrite its volume/speed/repeat/shuffle. Only the
            // seek increments (not user-visible live state) still update.
            positionModePref = dev.pulse.kmp.data.ResumeLogic.PositionMode.fromStored(
                settings.playbackPositionMode, settings.resumePlaybackOnTrackTap,
            )
            val live = player
            if (live != null && live.mediaItemCount > 0) {
                updateSkipPrefs(settings.skipForwardSeconds, settings.skipBackwardSeconds)
                return
            }
            repeatModePref = settings.repeatMode
            shufflePref = settings.shuffleEnabled
            // Seed the resume cache for service-only starts (headset /
            // resumption skips before the UI ever ran).
            try {
                savedPositions = dev.pulse.kmp.data.PositionStore.getInstance(context).getAll()
            } catch (t: Throwable) {
                Log.e(TAG, "load saved positions failed", t)
            }
            updateSkipPrefs(settings.skipForwardSeconds, settings.skipBackwardSeconds)
            desiredSpeed = settings.defaultPlaybackSpeed.coerceIn(0.5f, 2f)
            withPlayer { p ->
                if (!stopAtTrackEnd) p.repeatMode = repeatModeConstant()
                p.shuffleModeEnabled = shufflePref
                p.volume = settings.defaultVolume.coerceIn(0f, 1f)
                enforceSpeedOn(p)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "apply persisted settings failed", t)
        }
    }

    /**
     * Playback resumption hands Media3 a full queue: any single-item
     * collapse is over, and repeat/shuffle prefs reapply to the player.
     */
    fun prepareForResumption() {
        suppressNextPrompt()
        collapsed = false
        withPlayer { p ->
            if (!stopAtTrackEnd) p.repeatMode = repeatModeConstant()
            p.shuffleModeEnabled = shufflePref
        }
    }

    fun applyPendingQueue(p: ExoPlayer) {
        // Called from onCreate: must never throw; bad queue is dropped.
        val pending = pendingQueue ?: return
        pendingQueue = null
        try {
            applyQueueInternal(p, pending.items, pending.startIndex, pending.startPositionMs, pending.autoplay, preserve = false)
        } catch (t: Throwable) {
            Log.e(TAG, "applyPendingQueue failed, dropping restored queue", t)
            fullQueue = emptyList()
        }
    }

    private fun applyQueueInternal(
        p: ExoPlayer,
        items: List<QueueItemData>,
        startIndex: Int,
        startPositionMs: Long,
        autoplay: Boolean,
        preserve: Boolean,
    ) {
        val mediaItems = items.toMediaItems()
        Log.i(TAG, "applyQueue n=${mediaItems.size} idx=$startIndex autoplay=$autoplay preserve=$preserve firstId=${items.firstOrNull()?.id}")
        if (mediaItems.isEmpty()) {
            p.stop()
            p.clearMediaItems()
            collapsed = false
            return
        }
        if (preserve) {
            if (collapsed) return
            val curId = p.currentMediaItem?.mediaId
            val curPos = p.currentPosition
            val curPlayWhenReady = p.playWhenReady
            val newIndex = if (curId != null) mediaItems.indexOfFirst { it.mediaId == curId } else -1
            p.setMediaItems(mediaItems)
            if (newIndex >= 0) {
                p.seekTo(newIndex, curPos)
                p.playWhenReady = curPlayWhenReady
            }
            p.prepare()
        } else {
            val index = startIndex.coerceIn(0, mediaItems.size - 1)
            p.setMediaItems(mediaItems, index, startPositionMs)
            p.prepare()
            p.playWhenReady = autoplay
        }
        applyRepeatAndShuffle(p)
        enforceSpeedOn(p)
    }

    /** Enforce repeat mode + single-item collapse for the stopAtTrackEnd flag. */
    fun applyRepeatAndShuffle(p: ExoPlayer) {
        if (stopAtTrackEnd) {
            p.repeatMode = Player.REPEAT_MODE_OFF
            if (p.mediaItemCount > 1) {
                val item = p.currentMediaItem ?: return
                val pos = p.currentPosition
                val playWhenReady = p.playWhenReady
                p.setMediaItems(listOf(item), 0, pos)
                p.prepare()
                p.playWhenReady = playWhenReady
                collapsed = true
            }
        } else {
            p.repeatMode = repeatModeConstant()
            collapsed = false
        }
        p.shuffleModeEnabled = shufflePref
    }

    private fun repeatModeConstant(): Int = when (repeatModePref) {
        "off" -> Player.REPEAT_MODE_OFF
        "one" -> Player.REPEAT_MODE_ONE
        else -> Player.REPEAT_MODE_ALL
    }

    fun updateRepeatModePref(mode: String) {
        repeatModePref = mode
        withPlayer { p -> if (!stopAtTrackEnd) p.repeatMode = repeatModeConstant() }
    }

    fun updateShufflePref(enabled: Boolean) {
        shufflePref = enabled
        withPlayer { p -> p.shuffleModeEnabled = enabled }
    }

    // notification custom commands

    /** Skip increments for the notification seek buttons; pushed from settings. */
    @Volatile var skipForwardMs: Long = 30_000L
        private set
    @Volatile var skipBackwardMs: Long = 10_000L
        private set

    fun updateSkipPrefs(forwardSeconds: Int, backwardSeconds: Int) {
        skipForwardMs = forwardSeconds * 1000L
        skipBackwardMs = backwardSeconds * 1000L
    }

    /** Service↔UI bridges; null after system restart without UI (fallbacks use LibraryRepository). */
    @Volatile var onToggleFavoriteRequest: ((String) -> Unit)? = null
    @Volatile var favoriteStateProvider: ((String) -> Boolean)? = null

    /**
     * Current track's file is gone (DECISIONS (bb)): UI removes the dead
     * library row and advances the queue. Null without UI — the service
     * then skips by itself and the next rescan deletes the row.
     */
    @Volatile var onTrackFileMissing: ((String) -> Unit)? = null

    /**
     * Current track's content URI is dead but the file exists: the UI
     * clears the stored URI (path playback from now on) and rescans.
     * The player itself is repaired in [repairCurrentUri] either way.
     */
    @Volatile var onTrackUriDead: ((String) -> Unit)? = null

    /**
     * External same-track seek (notification/lock-screen scrub): the
     * UI re-arms its resume guard to the new target so progress
     * reports below the old guard cannot block saving the new place.
     */
    @Volatile var onExternalSeek: ((trackId: String, targetMs: Long) -> Unit)? = null

    /**
     * End-of-track sleep fired: the collapsed track ended, so the
     * mode is over. Clear the flag and restore the full queue paused
     * at the ended position instead of leaving a one-item queue and
     * a stale "stop at track end" mirror behind.
     */
    fun onStopAtTrackEndEnded() {
        if (!stopAtTrackEnd) return
        stopAtTrackEnd = false
        val wasCollapsed = collapsed
        collapsed = false
        withPlayer { p ->
            p.repeatMode = repeatModeConstant()
            if (wasCollapsed && fullQueue.isNotEmpty()) {
                applyQueueInternal(p, fullQueue, 0, 0L, autoplay = false, preserve = true)
            }
            p.playWhenReady = false
        }
        notifyChanged()
    }

    /**
     * Replace the current item's dead content URI with its file path
     * and retry at the same position, keeping play intent.
     */
    fun repairCurrentUri(trackId: String, path: String) {
        fullQueue = fullQueue.map { if (it.id == trackId) it.copy(uri = path) else it }
        withPlayer { p ->
            val index = p.currentMediaItemIndex
            val item = fullQueue.getOrNull(index) ?: return@withPlayer
            if (item.id != trackId || index !in 0 until p.mediaItemCount) return@withPlayer
            val position = p.currentPosition.coerceAtLeast(0L)
            val playWhenReady = p.playWhenReady
            p.replaceMediaItem(index, item.toMediaItem())
            p.seekTo(index, position)
            p.prepare()
            p.playWhenReady = playWhenReady
            enforceSpeedOn(p)
        }
        notifyChanged()
    }

    /** Play intent, including buffering/error states where isPlaying is false. */
    fun playWhenReady(): Boolean = player?.playWhenReady == true

    /** Invoked after any favourite change so the service can refresh the heart icon. */
    @Volatile var onFavoriteStateChanged: (() -> Unit)? = null

    /**
     * Outgoing-position save bridge (DECISIONS (af)): the service reports
     * every track switch / pause from ANY controller here so the position
     * is force-saved before it is lost. Null after UI teardown — the
     * fallback below writes straight to PositionStore.
     */
    @Volatile var onPersistOutgoingPosition: ((trackId: String, positionMs: Long, durationMs: Long, ended: Boolean) -> Unit)? = null

    private val positionThread = HandlerThread("pulse-position").apply { start() }
    private val positionHandler = Handler(positionThread.looper)

    /** Force-save an outgoing track's position; never throttled, never on the caller's thread for the fallback. */
    fun persistOutgoingPosition(trackId: String, positionMs: Long, durationMs: Long, ended: Boolean) {
        if (trackId.isBlank()) return
        // OFF mode: neither write nor clear saved positions.
        if (!positionModePref.records) return
        val handler = onPersistOutgoingPosition
        if (handler != null) {
            try {
                handler(trackId, positionMs, durationMs, ended)
            } catch (t: Throwable) {
                Log.e(TAG, "outgoing position save failed", t)
            }
            return
        }
        // UI not alive: write straight to the position store (same rules).
        val ctx = appContext ?: return
        positionHandler.post {
            try {
                val store = dev.pulse.kmp.data.PositionStore.getInstance(ctx)
                when (dev.pulse.kmp.data.ResumeLogic.outgoingAction(positionMs, durationMs, ended)) {
                    dev.pulse.kmp.data.ResumeLogic.OutgoingAction.SAVE -> {
                        store.upsert(trackId, positionMs)
                        savedPositions = savedPositions + (trackId to positionMs)
                    }
                    dev.pulse.kmp.data.ResumeLogic.OutgoingAction.CLEAR -> {
                        store.delete(trackId)
                        savedPositions = savedPositions - trackId
                    }
                    dev.pulse.kmp.data.ResumeLogic.OutgoingAction.SKIP -> Unit
                }
                Log.i(TAG, "persistOutgoing id=$trackId pos=$positionMs ended=$ended via=fallback")
            } catch (t: Throwable) {
                Log.e(TAG, "fallback outgoing position save failed", t)
            }
        }
    }

    private var periodicPersist: Runnable? = null

    /**
     * Service-side periodic position save (DECISIONS (ba)). The UI
     * snapshot loop dies with the UI process, but background playback
     * continues in the service; without this, a long background listen
     * followed by process death left the saved position wherever the
     * UI last saw it, and the next jump landed at that stale place.
     * Runs while the service lives; writes go through the same
     * outgoing-save rules (mode, near-end clear, zero never overwrites).
     */
    fun startPeriodicPositionPersist() {
        if (periodicPersist != null) return
        val runnable = object : Runnable {
            override fun run() {
                try {
                    val p = player
                    val id = p?.currentMediaItem?.mediaId
                    if (p != null && !id.isNullOrBlank() && pendingPrompt == null &&
                        p.playWhenReady && p.playbackState != Player.STATE_ENDED &&
                        p.playbackState != Player.STATE_IDLE
                    ) {
                        val duration = p.duration
                        persistOutgoingPosition(
                            id,
                            p.currentPosition.coerceAtLeast(0L),
                            if (duration == C.TIME_UNSET) 0L else duration.coerceAtLeast(0L),
                            ended = false,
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

    /** Force Media3 to repost notification (DECISIONS (t)); needed after mid-playback permission grant. */
    @Volatile var onRefreshNotificationRequest: (() -> Unit)? = null

    fun requestNotificationRefresh() {
        try {
            onRefreshNotificationRequest?.invoke()
        } catch (t: Throwable) {
            android.util.Log.e(TAG, "notification refresh failed", t)
        }
    }

    // Disk fallback cache: parsing the whole library per track change is wasteful.
    private val favoriteDiskLock = Any()
    @Volatile private var favoriteDiskCache: Set<String>? = null
    @Volatile private var favoriteDiskStamp: Pair<Long, Long>? = null

    private fun favoriteIdsFromDisk(ctx: Context): Set<String> = synchronized(favoriteDiskLock) {
        val file = java.io.File(ctx.filesDir, "library.json")
        val stamp = file.lastModified() to file.length()
        val cached = favoriteDiskCache
        if (cached != null && stamp == favoriteDiskStamp) return cached
        val ids = try {
            dev.pulse.kmp.data.LibraryRepository(ctx.filesDir).load()
                .tracks.filter { it.favorite }.map { it.id }.toSet()
        } catch (t: Throwable) {
            emptySet()
        }
        favoriteDiskCache = ids
        favoriteDiskStamp = stamp
        ids
    }

    fun requestToggleFavorite(trackId: String) {
        val handler = onToggleFavoriteRequest
        if (handler != null) {
            handler(trackId)
            return
        }
        // UI not alive: toggle straight in the persisted library, off the caller thread.
        val ctx = appContext ?: return
        positionHandler.post {
            try {
                synchronized(favoriteDiskLock) {
                    val repo = dev.pulse.kmp.data.LibraryRepository(ctx.filesDir)
                    val data = repo.load()
                    val toggled = dev.pulse.kmp.data.Favorites.toggle(data.tracks, trackId)
                    repo.save(data.copy(tracks = toggled))
                    favoriteDiskCache = toggled.filter { it.favorite }.map { it.id }.toSet()
                    val file = java.io.File(ctx.filesDir, "library.json")
                    favoriteDiskStamp = file.lastModified() to file.length()
                }
                mainHandler.post { onFavoriteStateChanged?.invoke() }
            } catch (t: Throwable) {
                android.util.Log.e(TAG, "notification favourite toggle failed", t)
            }
        }
    }

    fun isFavorite(trackId: String): Boolean {
        favoriteStateProvider?.let { return it(trackId) }
        val ctx = appContext ?: return false
        return try {
            trackId in favoriteIdsFromDisk(ctx)
        } catch (t: Throwable) {
            false
        }
    }

    /** End-of-track mode: enable collapses queue to current item; disable restores full queue. */
    fun setStopAtTrackEndEnabled(enabled: Boolean) {
        stopAtTrackEnd = enabled
        withPlayer { p ->
            if (enabled) {
                applyRepeatAndShuffle(p)
            } else {
                val wasCollapsed = collapsed
                p.repeatMode = repeatModeConstant()
                collapsed = false
                if (wasCollapsed && fullQueue.isNotEmpty()) {
                    applyQueueInternal(p, fullQueue, 0, 0L, autoplay = false, preserve = true)
                }
            }
        }
    }

    // snapshots

    fun snapshot(): PlaybackSnapshot {
        // Service still binding: report intended item, not a blank snapshot.
        val p = player ?: run {
            val pending = pendingQueue
            val item = pending?.items?.getOrNull(pending.startIndex)
            return if (item != null) {
                PlaybackSnapshot(
                    playWhenReady = pending.autoplay,
                    currentId = item.id,
                    positionMs = pending.startPositionMs.coerceAtLeast(0L),
                    durationMs = item.durationMs,
                    error = lastError,
                    playerBound = false,
                )
            } else {
                PlaybackSnapshot(error = lastError, playerBound = false)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) return readSnapshot(p)
        val latch = CountDownLatch(1)
        var result: PlaybackSnapshot? = null
        mainHandler.post {
            result = try { readSnapshot(p) } catch (t: Throwable) { null }
            latch.countDown()
        }
        return try {
            latch.await(2, TimeUnit.SECONDS)
            result ?: PlaybackSnapshot()
        } catch (t: Throwable) {
            PlaybackSnapshot()
        }
    }

    private fun readSnapshot(p: ExoPlayer): PlaybackSnapshot {
        val duration = p.duration
        return PlaybackSnapshot(
            playerBound = true,
            playing = p.isPlaying,
            playWhenReady = p.playWhenReady,
            positionMs = p.currentPosition.coerceAtLeast(0L),
            durationMs = if (duration == C.TIME_UNSET) 0L else duration.coerceAtLeast(0L),
            currentId = p.currentMediaItem?.mediaId ?: "",
            ended = p.playbackState == Player.STATE_ENDED,
            volume = p.volume,
            error = lastError,
        )
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    /** Dedicated thread: main-looper delays can be frozen while audio keeps playing. */
    private val sleepThread = HandlerThread("pulse-sleep").apply { start() }
    private val sleepHandler = Handler(sleepThread.looper)

    /** Run [block] with the player on the main looper (ExoPlayer's thread). Never throws. */
    fun withPlayer(block: (ExoPlayer) -> Unit) {
        val p = player ?: return
        val run: () -> Unit = {
            try {
                block(p)
            } catch (t: Throwable) {
                Log.e(TAG, "player op failed", t)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else mainHandler.post(run)
    }

    // sleep timer (timed): persisted deadline + alarm; runnables re-check wall clock.

    private const val PREFS_NAME = "pulse_playback"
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

    private var sleepFadeBaseVolume: Float? = null
    private var sleepFireRunnable: Runnable? = null
    private var sleepFadeRunnable: Runnable? = null

    fun setAppContext(context: Context) {
        appContext = context.applicationContext
    }

    private fun persistSleepTimer() {
        try {
            val ctx = appContext ?: return
            val edit = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            if (sleepDeadlineMs > 0L) {
                edit.putLong(KEY_SLEEP_DEADLINE, sleepDeadlineMs)
                edit.putInt(KEY_SLEEP_FADE, sleepFadeSeconds)
            } else {
                edit.remove(KEY_SLEEP_DEADLINE)
                edit.remove(KEY_SLEEP_FADE)
            }
            // Deadline must survive an immediate kill; apply() can lose it.
            edit.commit()
        } catch (t: Throwable) {
            Log.e(TAG, "persist sleep timer failed", t)
        }
    }

    /** Arm (deadlineMs > 0) or cancel (deadlineMs <= 0) the timed sleep timer. */
    fun setSleepTimer(deadlineMs: Long, fadeOutSeconds: Int) {
        sleepDeadlineMs = if (deadlineMs > 0L) deadlineMs else 0L
        sleepFadeSeconds = fadeOutSeconds.coerceAtLeast(0)
        persistSleepTimer()
        mainHandler.post { scheduleSleepTimer() }
    }

    /** Re-arm persisted deadline; past deadlines are dropped, never fired. */
    fun restoreSleepTimer(context: Context) {
        setAppContext(context)
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val deadline = prefs.getLong(KEY_SLEEP_DEADLINE, 0L)
            if (deadline > System.currentTimeMillis()) {
                sleepDeadlineMs = deadline
                sleepFadeSeconds = prefs.getInt(KEY_SLEEP_FADE, 0)
                mainHandler.post { scheduleSleepTimer() }
            } else if (deadline > 0L) {
                sleepDeadlineMs = 0L
                persistSleepTimer()
                updateSleepAlarmAfterClear()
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
            val ctx = appContext ?: return
            val alarm = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(ctx, SleepTimerAlarmReceiver::class.java).setAction(SLEEP_TIMER_ACTION)
            val pending = PendingIntent.getBroadcast(
                ctx, SLEEP_ALARM_REQUEST, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val deadline = sleepDeadlineMs
            if (deadline <= 0L) {
                alarm.cancel(pending)
                return
            }
            // Backup only (DECISIONS (e)). setAlarmClock throws without SCHEDULE_EXACT_ALARM; fallback below.
            val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
            val show = if (launch != null) {
                PendingIntent.getActivity(
                    ctx,
                    SLEEP_ALARM_REQUEST + 1,
                    launch,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            } else {
                pending
            }
            try {
                alarm.setAlarmClock(AlarmManager.AlarmClockInfo(deadline, show), pending)
            } catch (t: Throwable) {
                Log.e(TAG, "setAlarmClock failed, trying exact alarm", t)
                // Degrade to inexact alarm instead of throwing.
                val canExact = Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()
                when {
                    canExact && Build.VERSION.SDK_INT >= 23 ->
                        alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, pending)
                    canExact ->
                        alarm.setExact(AlarmManager.RTC_WAKEUP, deadline, pending)
                    Build.VERSION.SDK_INT >= 23 ->
                        alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, pending)
                    else ->
                        alarm.set(AlarmManager.RTC_WAKEUP, deadline, pending)
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "update sleep alarm failed", t)
        }
    }

    private fun updateSleepAlarmAfterClear() {
        try {
            val ctx = appContext ?: return
            val alarm = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(ctx, SleepTimerAlarmReceiver::class.java).setAction(SLEEP_TIMER_ACTION)
            val pending = PendingIntent.getBroadcast(
                ctx, SLEEP_ALARM_REQUEST, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarm.cancel(pending)
        } catch (t: Throwable) {
            Log.e(TAG, "cancel sleep alarm failed", t)
        }
    }

    /** Alarm fired: pause if the deadline has (really) been reached. */
    fun onSleepAlarmFired(context: Context) {
        setAppContext(context)
        val run = check@{
            if (sleepDeadlineMs <= 0L) {
                try {
                    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    val persisted = prefs.getLong(KEY_SLEEP_DEADLINE, 0L)
                    if (persisted > 0L) {
                        sleepDeadlineMs = persisted
                        sleepFadeSeconds = prefs.getInt(KEY_SLEEP_FADE, 0)
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "alarm fired: read persisted deadline failed", t)
                }
            }
            val deadline = sleepDeadlineMs
            if (deadline <= 0L) return@check
            if (System.currentTimeMillis() >= deadline - 500L) {
                fireSleepTimer()
            } else {
                scheduleSleepTimer()
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else mainHandler.post(run)
    }

    private fun scheduleSleepTimer() {
        updateSleepAlarm()
        cancelSleepRunnables()
        sleepFadeBaseVolume?.let { base ->
            sleepFadeBaseVolume = null
            withPlayer { it.volume = base }
        }
        val deadline = sleepDeadlineMs
        if (deadline <= 0L) return
        val remaining = deadline - System.currentTimeMillis()
        if (remaining <= 0L) {
            fireSleepTimer()
            return
        }
        val fire = Runnable { onSleepFireTick() }
        sleepFireRunnable = fire
        // Short steps: one long callback can be dropped by Doze.
        sleepHandler.postDelayed(fire, remaining.coerceAtMost(5_000L))
        val fadeMs = sleepFadeSeconds * 1000L
        if (fadeMs > 0L) {
            val fade = Runnable { onSleepFadeTick() }
            sleepFadeRunnable = fade
            sleepHandler.postDelayed(fade, (remaining - fadeMs).coerceAtLeast(0L))
        }
    }

    private fun onSleepFireTick() {
        val remaining = sleepDeadlineMs - System.currentTimeMillis()
        if (sleepDeadlineMs <= 0L) return
        if (remaining > 0L) {
            val fire = Runnable { onSleepFireTick() }
            sleepFireRunnable = fire
            sleepHandler.postDelayed(fire, remaining.coerceAtMost(5_000L))
            return
        }
        fireSleepTimer()
    }

    private fun onSleepFadeTick() {
        val deadline = sleepDeadlineMs
        if (deadline <= 0L) return
        val fadeMs = sleepFadeSeconds * 1000L
        val remaining = deadline - System.currentTimeMillis()
        if (remaining <= 0L || fadeMs <= 0L) return
        val progress = (1.0 - remaining.toDouble() / fadeMs.toDouble()).coerceIn(0.0, 1.0)
        withPlayer { p ->
            if (sleepFadeBaseVolume == null) sleepFadeBaseVolume = p.volume
            val base = sleepFadeBaseVolume ?: p.volume
            p.volume = (base * (1.0 - progress)).toFloat().coerceIn(0f, 1f)
        }
        val fade = Runnable { onSleepFadeTick() }
        sleepFadeRunnable = fade
        sleepHandler.postDelayed(fade, 250L)
    }

    private fun fireSleepTimer() {
        // Hold only guards against an immediate auto-restart of
        // playback the timer actually stopped. If nothing was playing
        // (paused, buffering intent off), setting the hold would
        // swallow the user's next explicit play for no reason.
        val wasPlaying = snapshot().let { it.playing || it.playWhenReady }
        sleepHold = wasPlaying
        sleepHoldUntilMs = if (wasPlaying) System.currentTimeMillis() + SLEEP_HOLD_MS else 0L
        updateSleepAlarmAfterClear()
        cancelSleepRunnables()
        val base = sleepFadeBaseVolume
        sleepFadeBaseVolume = null
        sleepDeadlineMs = 0L
        persistSleepTimer()
        withPlayer { p ->
            p.pause()
            p.playWhenReady = false
            if (base != null) p.volume = base
        }
        notifyChanged()
    }

    /** A controller started playback after the sleep timer had already stopped it. */
    fun pauseIfSleepHeld() {
        if (!sleepHoldActive()) return
        withPlayer { p ->
            p.pause()
            p.playWhenReady = false
        }
    }
}
