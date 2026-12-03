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

fun List<QueueItemData>.toMediaItems(): List<MediaItem> = map { item ->
    val uri = dev.pulse.kmp.data.MediaPaths.mediaUri(item.uri)
    MediaItem.Builder()
        .setMediaId(item.id)
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(item.title)
                .setArtist(item.artist)
                .setAlbumTitle(item.album)
                // Artwork for the media notification / lock screen: the
                // audio URI itself; the session's BitmapLoader extracts
                // the embedded picture from it (v1.0.5).
                .setArtworkUri(android.net.Uri.parse(uri))
                .build()
        )
        .build()
}

/** A point-in-time view of the player, read by the UI. */
data class PlaybackSnapshot(
    val playing: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val currentId: String = "",
    val ended: Boolean = false,
    val volume: Float = 1f,
    /** Last player error (code name + message), null when healthy. */
    val error: String? = null,
    /**
     * True only when the values came from the real ExoPlayer. False
     * for the pending-queue placeholder reported while the service
     * is still binding — such a snapshot must NEVER be persisted
     * (1.0.1 wiped saved resume positions this way; see ResumeLogic).
     */
    val playerBound: Boolean = false,
)

/**
 * Process-local owner of playback state: the queue, the repeat/shuffle
 * preferences, and the sleep timer. [PulsePlaybackService] owns the real
 * ExoPlayer and registers it here; the UI (same process) calls this
 * object directly — in the native app there is no bridge to cross.
 *
 * The timed sleep deadline is enforced HERE, never on a UI timer:
 * Android can freeze or kill the UI while this service keeps playing.
 * The deadline is persisted (SharedPreferences) and backed by an
 * AlarmManager alarm, so a process restart re-arms it.
 */
object PlaybackStore {

    private const val TAG = "PulsePlaybackStore"

    @Volatile
    var player: ExoPlayer? = null

    /** The full logical queue; the player's list may be a collapsed view of it. */
    @Volatile
    var fullQueue: List<QueueItemData> = emptyList()
        private set

    /**
     * Adopt a queue rebuilt from persisted state (playback resumption
     * after process death) as the logical queue, without touching the
     * player — the session framework applies the returned media items.
     */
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

    /**
     * The speed the user actually chose. ExoPlayer and the media session
     * both rewrite [ExoPlayer.playbackParameters] on their own (a track
     * change, a Bluetooth/system speed command). Anything that is not
     * this value gets put back.
     */
    @Volatile
    var desiredSpeed: Float = 1f
        private set

    @Volatile
    var collapsed: Boolean = false

    /** Notified (on the main thread) whenever the player reports a change. */
    @Volatile
    var onStateChanged: (() -> Unit)? = null

    /**
     * Last playback error, surfaced to the UI via [PlaybackSnapshot.error].
     * Playback failures must never be silent: the player page shows this
     * instead of sitting blank (docs/DECISIONS.md (i)).
     */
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

    /* ------------------------------ transport ------------------------------ */

    fun setQueue(items: List<QueueItemData>, startIndex: Int, startPositionMs: Long, autoplay: Boolean) {
        if (autoplay) sleepHold = false
        fullQueue = items
        val p = player
        if (p == null) {
            pendingQueue = PendingQueue(items, startIndex, startPositionMs, autoplay)
            return
        }
        withPlayer { applyQueueInternal(it, items, startIndex, startPositionMs, autoplay, preserve = false) }
    }

    /** Replace the queue but keep the current item, position and play state. */
    fun syncQueue(items: List<QueueItemData>) {
        fullQueue = items
        if (collapsed) return // the restore path re-applies the full queue
        withPlayer { p ->
            val curId = p.currentMediaItem?.mediaId
            val curPos = p.currentPosition
            val curPlayWhenReady = p.playWhenReady
            val mediaItems = items.toMediaItems()
            p.setMediaItems(mediaItems)
            val newIndex = if (curId != null) mediaItems.indexOfFirst { it.mediaId == curId } else -1
            if (newIndex >= 0) {
                p.seekTo(newIndex, curPos)
                p.playWhenReady = curPlayWhenReady
            }
            p.prepare()
            applyRepeatAndShuffle(p)
        }
    }

    /**
     * Same playlist the player already has loaded, so a tap can seek
     * instead of rebuilding. A collapsed sleep-timer queue does not qualify:
     * its single item does not line up with the logical queue.
     */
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
        if (autoplay) sleepHold = false
        withPlayer { p ->
            if (index in 0 until p.mediaItemCount) {
                p.seekTo(index, positionMs)
                p.prepare()
                p.playWhenReady = autoplay
                if (autoplay) p.play()
                enforceSpeedOn(p)
            }
        }
    }

    /**
     * Set when the sleep timer has paused playback. External controllers
     * (notification, Bluetooth) must not start the song again; an in-app
     * play clears it.
     */
    @Volatile
    var sleepHold: Boolean = false
        private set

    fun play() = withPlayer { p ->
        if (sleepHold) return@withPlayer
        p.play()
    }

    fun playFromUser() {
        sleepHold = false
        withPlayer { it.play() }
    }

    fun pause() = withPlayer { it.pause() }

    /**
     * Repeat-one makes [Player.seekToNext] restart the current item.
     * Next/previous from the UI always mean the neighbouring queue item.
     */
    fun next() = stepQueue(+1)
    fun previous() = stepQueue(-1)

    private fun stepQueue(delta: Int) = withPlayer { p ->
        sleepHold = false
        val count = p.mediaItemCount
        if (count <= 0) return@withPlayer
        val next = when (repeatModePref) {
            "off" -> {
                val raw = p.currentMediaItemIndex + delta
                if (raw !in 0 until count) return@withPlayer
                raw
            }
            else -> Math.floorMod(p.currentMediaItemIndex + delta, count)
        }
        p.seekTo(next, 0L)
        p.playWhenReady = true
        p.play()
        enforceSpeedOn(p)
    }
    fun seekTo(positionMs: Long) = withPlayer { it.seekTo(positionMs.coerceAtLeast(0L)) }
    fun seekBy(deltaMs: Long) = withPlayer { it.seekTo((it.currentPosition + deltaMs).coerceAtLeast(0L)) }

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

    fun stopPlayback() {
        setSleepTimer(0L, 0)
        fullQueue = emptyList()
        withPlayer { p ->
            p.stop()
            p.clearMediaItems()
        }
        collapsed = false
    }

    fun applyPendingQueue(p: ExoPlayer) {
        // Hardened (1.0.0): called directly from service onCreate, so
        // it must never throw into service creation. A bad restored
        // queue is dropped, not fatal.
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
        Log.i(TAG, "applyQueue n=${mediaItems.size} idx=$startIndex autoplay=$autoplay preserve=$preserve first=${items.firstOrNull()?.uri}")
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

    /* ---------------- notification custom commands (v1.0.5) ---------------- */

    /** Skip increments for the notification seek buttons; pushed from settings. */
    @Volatile var skipForwardMs: Long = 30_000L
        private set
    @Volatile var skipBackwardMs: Long = 10_000L
        private set

    fun updateSkipPrefs(forwardSeconds: Int, backwardSeconds: Int) {
        skipForwardMs = forwardSeconds * 1000L
        skipBackwardMs = backwardSeconds * 1000L
    }

    /**
     * Bridges between the playback service (notification buttons) and
     * the UI layer, which owns library state. Set by AppViewModel;
     * null when the process was restarted by the system for playback
     * resumption without the UI — the fallbacks below then go through
     * [dev.pulse.kmp.data.LibraryRepository] directly.
     */
    @Volatile var onToggleFavoriteRequest: ((String) -> Unit)? = null
    @Volatile var favoriteStateProvider: ((String) -> Boolean)? = null

    /** Invoked after any favourite change so the service can refresh the heart icon. */
    @Volatile var onFavoriteStateChanged: (() -> Unit)? = null

    /**
     * Set by the playback service: force Media3 to (re)post the media
     * notification now. Used when POST_NOTIFICATIONS is granted while
     * playback is already running — Media3 only re-evaluates the
     * notification on player events, so without this nudge the shade
     * controls would stay missing until the next pause/track change
     * (docs/DECISIONS.md (t)).
     */
    @Volatile var onRefreshNotificationRequest: (() -> Unit)? = null

    fun requestNotificationRefresh() {
        try {
            onRefreshNotificationRequest?.invoke()
        } catch (t: Throwable) {
            android.util.Log.e(TAG, "notification refresh failed", t)
        }
    }

    fun requestToggleFavorite(trackId: String) {
        val handler = onToggleFavoriteRequest
        if (handler != null) {
            handler(trackId)
            return
        }
        // UI not alive: toggle straight in the persisted library.
        val ctx = appContext ?: return
        try {
            val repo = dev.pulse.kmp.data.LibraryRepository(ctx.filesDir)
            val data = repo.load()
            repo.save(data.copy(tracks = dev.pulse.kmp.data.Favorites.toggle(data.tracks, trackId)))
            onFavoriteStateChanged?.invoke()
        } catch (t: Throwable) {
            android.util.Log.e(TAG, "notification favourite toggle failed", t)
        }
    }

    fun isFavorite(trackId: String): Boolean {
        favoriteStateProvider?.let { return it(trackId) }
        val ctx = appContext ?: return false
        return try {
            dev.pulse.kmp.data.LibraryRepository(ctx.filesDir).load()
                .tracks.find { it.id == trackId }?.favorite == true
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * Sleep timer's end-of-track mode. Enabling collapses the queue around
     * the current item (repeat off). Disabling restores the repeat
     * preference and re-applies the full queue, preserving playback.
     */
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

    /* ------------------------------ snapshots ------------------------------ */

    fun snapshot(): PlaybackSnapshot {
        // Player not created yet (service still binding): report the
        // intended queue item instead of a blank snapshot, so the UI
        // never renders an empty Now Playing for a tapped track.
        val p = player ?: run {
            val pending = pendingQueue
            val item = pending?.items?.getOrNull(pending.startIndex)
            return if (item != null) {
                PlaybackSnapshot(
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
            positionMs = p.currentPosition.coerceAtLeast(0L),
            durationMs = if (duration == C.TIME_UNSET) 0L else duration.coerceAtLeast(0L),
            currentId = p.currentMediaItem?.mediaId ?: "",
            ended = p.playbackState == Player.STATE_ENDED,
            volume = p.volume,
            error = lastError,
        )
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Sleep-deadline checks run here, not on the main looper. Some phones
     * freeze the main thread's delayed messages while ExoPlayer's audio
     * thread keeps going, so a 45-minute callback was delivered hours late.
     */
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

    /* ------------------------- sleep timer (timed) -------------------------
     * Enforced here, in the playback process: the deadline is persisted
     * (SharedPreferences) and backed by an AlarmManager alarm, so it
     * fires even if the UI process is frozen or killed. Wall-clock
     * deadline, monotonic scheduling: the Handler runs on uptime, so
     * each runnable re-checks the wall clock and re-schedules if it
     * moved. */

    private const val PREFS_NAME = "pulse_playback"
    private const val KEY_SLEEP_DEADLINE = "sleep_deadline_ms"
    private const val KEY_SLEEP_FADE = "sleep_fade_seconds"

    const val SLEEP_TIMER_ACTION = "dev.pulse.kmp.SLEEP_TIMER_FIRE"
    private const val SLEEP_ALARM_REQUEST = 7331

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
            edit.apply()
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

    /**
     * Called by the service onCreate: re-arm a persisted deadline after a
     * process restart. A deadline already in the past is dropped, never
     * fired — playback from before the restart is gone, and pausing a
     * future session would be a bug.
     */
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
            // Backup only: the primary mechanism is the in-service
            // HandlerThread countdown (scheduleSleepTimer), which runs
            // as long as playback does (docs/DECISIONS.md (e)). This
            // alarm re-arms the deadline if the process was killed.
            // setAlarmClock is exact during Doze but, per the Android 14
            // exact-alarm change, still requires SCHEDULE_EXACT_ALARM
            // (or an exemption) and throws SecurityException without
            // it — hence the try/catch fallback chain below.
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
                // Exact alarms need SCHEDULE_EXACT_ALARM on API 31+ when the
                // user has not granted it; check first and degrade to an
                // inexact while-idle alarm instead of throwing.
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
        // Short steps so a deferred message still notices a deadline that
        // has already passed, instead of one 45-minute callback that Doze drops.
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
        sleepHold = true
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
        if (!sleepHold) return
        withPlayer { p ->
            p.pause()
            p.playWhenReady = false
        }
    }
}
