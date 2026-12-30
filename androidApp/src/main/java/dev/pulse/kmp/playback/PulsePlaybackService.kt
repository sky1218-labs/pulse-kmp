package dev.pulse.kmp.playback

import android.content.Intent
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** ExoPlayer in a Media3 [MediaSessionService]; prefs/sleep timer live in [PlaybackStore]. */
@OptIn(UnstableApi::class)
class PulsePlaybackService : MediaSessionService() {

    companion object {
        const val ACTION_TOGGLE_FAVORITE = "dev.pulse.kmp.TOGGLE_FAVORITE"
        const val ACTION_SEEK_BACK = "dev.pulse.kmp.SEEK_BACK"
        const val ACTION_SEEK_FORWARD = "dev.pulse.kmp.SEEK_FORWARD"

        /** Cap on consecutive error skips before stopping (all-dead queue). */
        const val MAX_ERROR_SKIPS = 10
    }

    private var exoPlayer: ExoPlayer? = null
    private var mediaSession: MediaSession? = null

    /** Error-driven skips since the player last reached STATE_READY. */
    private var consecutiveErrorSkips = 0

    /** Advance past an unplayable item, preserving play intent. */
    private fun skipAfterError(p: ExoPlayer) {
        if (consecutiveErrorSkips >= MAX_ERROR_SKIPS) return
        consecutiveErrorSkips++
        val playWhenReady = p.playWhenReady
        if (p.hasNextMediaItem()) {
            p.seekToNextMediaItem()
            p.prepare()
            p.playWhenReady = playWhenReady
        } else {
            p.pause()
        }
        PlaybackStore.notifyChanged()
    }

    /**
     * FILE_NOT_FOUND is not proof of deletion: a dead content URI or
     * an unmounted SD card produces the same error. Verify the file
     * (off the main thread) before removing its library row — the
     * same guard as rescan reconciliation (DECISIONS (bb)).
     */
    private fun verifyMissingThenAct(p: ExoPlayer, currentId: String) {
        if (currentId.isBlank() || consecutiveErrorSkips >= MAX_ERROR_SKIPS) {
            skipAfterError(p)
            return
        }
        consecutiveErrorSkips++
        val playWhenReady = p.playWhenReady
        Thread {
            val decision = try {
                val track = dev.pulse.kmp.data.LibraryRepository(filesDir).load()
                    .tracks.firstOrNull { it.id == currentId }
                if (track == null) {
                    // Row already gone from the library: just move on.
                    dev.pulse.kmp.data.PlaybackErrorLogic.MissingFileAction.SKIP to null
                } else {
                    val state = when (
                        dev.pulse.kmp.data.Scanner.reachability(this, track)
                    ) {
                        dev.pulse.kmp.data.Scanner.Reachability.REACHABLE ->
                            dev.pulse.kmp.data.PlaybackErrorLogic.FileState.EXISTS
                        dev.pulse.kmp.data.Scanner.Reachability.GONE ->
                            dev.pulse.kmp.data.PlaybackErrorLogic.FileState.GONE
                        dev.pulse.kmp.data.Scanner.Reachability.UNKNOWN ->
                            dev.pulse.kmp.data.PlaybackErrorLogic.FileState.UNKNOWN
                    }
                    val mounted = dev.pulse.kmp.data.Scanner.mountedRoots(this)
                        .any { dev.pulse.kmp.data.MediaPaths.isUnder(track.path, it) }
                    dev.pulse.kmp.data.PlaybackErrorLogic.missingFileAction(state, mounted) to track
                }
            } catch (t: Throwable) {
                android.util.Log.e("PulsePlaybackService", "missing-file verify failed", t)
                dev.pulse.kmp.data.PlaybackErrorLogic.MissingFileAction.SKIP to null
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                val player = exoPlayer ?: return@post
                // The queue may have moved on while verifying.
                if (player.currentMediaItem?.mediaId != currentId) return@post
                when (decision.first) {
                    dev.pulse.kmp.data.PlaybackErrorLogic.MissingFileAction.REMOVE_AND_ADVANCE -> {
                        val handler = PlaybackStore.onTrackFileMissing
                        if (handler != null) handler(currentId) else skipAfterError(player)
                    }
                    dev.pulse.kmp.data.PlaybackErrorLogic.MissingFileAction.REPAIR_URI_AND_RETRY -> {
                        val track = decision.second
                        if (track != null) {
                            PlaybackStore.repairCurrentUri(currentId, track.path)
                            PlaybackStore.onTrackUriDead?.invoke(currentId)
                        } else {
                            skipAfterError(player)
                        }
                    }
                    dev.pulse.kmp.data.PlaybackErrorLogic.MissingFileAction.SKIP -> {
                        // Keep the row; advance with the original intent.
                        if (player.hasNextMediaItem()) {
                            player.seekToNextMediaItem()
                            player.prepare()
                            player.playWhenReady = playWhenReady
                        } else {
                            player.pause()
                        }
                        PlaybackStore.notifyChanged()
                    }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    // Notification custom commands (MediaButtonPreferences + onConnectAsync + onCustomCommand).
    private val toggleFavoriteCommand = SessionCommand(ACTION_TOGGLE_FAVORITE, Bundle.EMPTY)
    private val seekBackCommand = SessionCommand(ACTION_SEEK_BACK, Bundle.EMPTY)
    private val seekForwardCommand = SessionCommand(ACTION_SEEK_FORWARD, Bundle.EMPTY)

    /** Notification buttons; Android 13+ shows at most five, overflow customs in order. */
    private fun mediaButtonPreferences(): ImmutableList<CommandButton> {
        val currentId = PlaybackStore.snapshot().currentId
        val fav = currentId.isNotEmpty() && PlaybackStore.isFavorite(currentId)
        return ImmutableList.of(
            CommandButton.Builder(
                if (fav) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED,
            )
                .setDisplayName(if (fav) "Remove from favorites" else "Add to favorites")
                .setSessionCommand(toggleFavoriteCommand)
                .setSlots(CommandButton.SLOT_OVERFLOW)
                .build(),
            CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_30)
                .setDisplayName("Seek forward")
                .setSessionCommand(seekForwardCommand)
                .setSlots(CommandButton.SLOT_OVERFLOW)
                .build(),
            CommandButton.Builder(CommandButton.ICON_SKIP_BACK_10)
                .setDisplayName("Seek back")
                .setSessionCommand(seekBackCommand)
                .setSlots(CommandButton.SLOT_OVERFLOW)
                .build(),
        )
    }

    private fun refreshMediaButtons() {
        try {
            mediaSession?.setMediaButtonPreferences(mediaButtonPreferences())
        } catch (t: Throwable) {
            android.util.Log.e("PulsePlaybackService", "refresh media buttons failed", t)
        }
    }

    private val playbackListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            // Landing on a track with a saved position (tap, next/
            // previous, auto-advance, notification/headset skip): pause
            // and ask jump-or-restart (DECISIONS (as)). Repeat-one
            // restarts the finished track without asking.
            val itemId = mediaItem?.mediaId
            if (!itemId.isNullOrBlank() &&
                reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            ) {
                PlaybackStore.onTrackLanded(itemId)
            }
            PlaybackStore.enforceSpeed()
            PlaybackStore.enforceSpeedSoon()
            PlaybackStore.notifyChanged()
            refreshMediaButtons()
        }

        /**
         * Every track switch from ANY controller (in-app, notification,
         * lock screen, headset, auto-advance) force-saves the outgoing
         * position here (DECISIONS (af)). External skips call the player
         * directly and never pass the ViewModel's pre-save, so this
         * listener is the only hook that sees them all.
         */
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val ended = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
            val switched = oldPosition.mediaItemIndex != newPosition.mediaItemIndex
            if (!switched && reason == Player.DISCONTINUITY_REASON_SEEK) {
                // External same-track seek: re-arm the UI resume guard
                // to the chosen target (our own seeks already did).
                val seekId = newPosition.mediaItem?.mediaId
                if (!seekId.isNullOrBlank() && newPosition.positionMs > 0L) {
                    PlaybackStore.onExternalSeek?.invoke(
                        seekId, newPosition.positionMs.coerceAtLeast(0L),
                    )
                }
                return
            }
            if (!switched && !ended) return
            val oldId = oldPosition.mediaItem?.mediaId ?: return
            // PositionInfo carries no duration; the queue knows it.
            val duration = PlaybackStore.fullQueue.firstOrNull { it.id == oldId }?.durationMs ?: 0L
            PlaybackStore.persistOutgoingPosition(
                oldId,
                oldPosition.positionMs.coerceAtLeast(0L),
                duration.coerceAtLeast(0L),
                ended,
            )
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            PlaybackStore.enforceSpeed()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Pressing play while the jump-or-restart prompt is up is the
            // default answer: restart from the beginning (already at 0).
            if (playWhenReady && PlaybackStore.pendingPrompt != null &&
                dev.pulse.kmp.data.ResumeLogic.playDismissesPrompt(
                    PlaybackStore.promptRaisedAtMs, System.currentTimeMillis(),
                )
            ) {
                PlaybackStore.dismissPromptAsRestart()
            }
            if (playWhenReady) PlaybackStore.pauseIfSleepHeld()
            PlaybackStore.notifyChanged()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                PlaybackStore.pauseIfSleepHeld()
                PlaybackStore.clearError()
            } else {
                // Pause from any controller: force-save now, not at the next throttled tick.
                val p = exoPlayer
                val id = p?.currentMediaItem?.mediaId
                if (p != null && !id.isNullOrBlank()) {
                    val duration = p.duration
                    PlaybackStore.persistOutgoingPosition(
                        id,
                        p.currentPosition.coerceAtLeast(0L),
                        if (duration == C.TIME_UNSET) 0L else duration.coerceAtLeast(0L),
                        p.playbackState == Player.STATE_ENDED,
                    )
                }
            }
            PlaybackStore.notifyChanged()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            android.util.Log.i("PulsePlaybackService", "playbackState=$playbackState")
            if (playbackState == Player.STATE_READY) consecutiveErrorSkips = 0
            if (playbackState == Player.STATE_ENDED) {
                // End-of-track sleep is spent once the track ends:
                // clear the flag and restore the full queue.
                PlaybackStore.onStopAtTrackEndEnded()
            }
            PlaybackStore.notifyChanged()
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            // Never fail silently: log + surface to the UI (DECISIONS (i)).
            PlaybackStore.reportError(error)
            // A deleted file must not wedge the queue (DECISIONS (bb)):
            // remove the dead row and advance, or skip source errors.
            // Bounded so an all-dead queue stops instead of looping.
            val p = exoPlayer ?: return
            val currentId = p.currentMediaItem?.mediaId.orEmpty()
            when (dev.pulse.kmp.data.PlaybackErrorLogic.actionFor(error.errorCode)) {
                dev.pulse.kmp.data.PlaybackErrorLogic.Action.STAY -> Unit
                dev.pulse.kmp.data.PlaybackErrorLogic.Action.SKIP ->
                    skipAfterError(p)
                dev.pulse.kmp.data.PlaybackErrorLogic.Action.REMOVE_AND_ADVANCE ->
                    verifyMissingThenAct(p, currentId)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Explicit provider: lazy default sometimes never promotes service to foreground.
        try {
            setMediaNotificationProvider(
                androidx.media3.session.DefaultMediaNotificationProvider.Builder(this).build(),
            )
        } catch (t: Throwable) {
            android.util.Log.e("PulsePlaybackService", "setMediaNotificationProvider failed", t)
        }
        // Service creation must degrade, never crash the process.
        try {
            createPlayerAndSession()
        } catch (t: Throwable) {
            android.util.Log.e("PulsePlaybackService", "service init failed, degrading", t)
        }
        // Mid-playback permission grant: nudge Media3 to post now (DECISIONS (t)).
        PlaybackStore.onRefreshNotificationRequest = {
            try {
                triggerNotificationUpdate()
            } catch (t: Throwable) {
                android.util.Log.e("PulsePlaybackService", "notification refresh failed", t)
            }
        }
    }

    private fun createPlayerAndSession() {
        // Settings first: seek increments below and repeat/shuffle/speed/volume
        // must honour persisted prefs even when the UI never ran (resumption).
        PlaybackStore.applyPersistedSettings(this)
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            // WAKE_MODE_LOCAL: long local files must not stall when screen sleeps.
            .setWakeMode(C.WAKE_MODE_LOCAL)
            // Exact seeks for precise resume in 40-50h files (DECISIONS (l)).
            .setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
            // Seek increments match in-app skip buttons.
            .setSeekBackIncrementMs(PlaybackStore.skipBackwardMs)
            .setSeekForwardIncrementMs(PlaybackStore.skipForwardMs)
            // External previous (notification/headset) always means the
            // neighbouring item, same as in-app previous: Media3's default
            // restarts the current track past 3s, which after an auto-jump
            // landing deep in a track would restart it and overwrite the
            // saved resume position instead of landing on the previous
            // track (DECISIONS (as)).
            .setMaxSeekToPreviousPositionMs(Long.MAX_VALUE)
            .build()
        player.addListener(playbackListener)
        exoPlayer = player
        PlaybackStore.player = player
        PlaybackStore.startPeriodicPositionPersist()
        PlaybackStore.applyPersistedSettings(this)
        PlaybackStore.enforceSpeed()
        PlaybackStore.setAppContext(this)

        val session = MediaSession.Builder(this, player)
            .setBitmapLoader(EmbeddedArtworkBitmapLoader(this))
            .setMediaButtonPreferences(mediaButtonPreferences())
            .setCallback(object : MediaSession.Callback {
                // IMPORTANT: override onConnectAsync, NOT deprecated onConnect (empty commands = no notification, DECISIONS (s)).
                override fun onConnectAsync(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): ListenableFuture<MediaSession.ConnectionResult> {
                    // Remove SET_SPEED_AND_PITCH (controllers must not rewrite speed); authorize custom commands.
                    return com.google.common.util.concurrent.Futures.transform(
                        super.onConnectAsync(session, controller),
                        { accepted ->
                            val playerCommands = accepted.availablePlayerCommands.buildUpon()
                                .remove(Player.COMMAND_SET_SPEED_AND_PITCH)
                                .build()
                            val sessionCommands = accepted.availableSessionCommands.buildUpon()
                                .add(toggleFavoriteCommand)
                                .add(seekBackCommand)
                                .add(seekForwardCommand)
                                .build()
                            MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                                .setAvailablePlayerCommands(playerCommands)
                                .setAvailableSessionCommands(sessionCommands)
                                .build()
                        },
                        com.google.common.util.concurrent.MoreExecutors.directExecutor(),
                    )
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle,
                ): ListenableFuture<SessionResult> {
                    when (customCommand.customAction) {
                        ACTION_TOGGLE_FAVORITE -> {
                            val id = PlaybackStore.snapshot().currentId
                            if (id.isNotEmpty()) PlaybackStore.requestToggleFavorite(id)
                            refreshMediaButtons()
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        ACTION_SEEK_BACK -> {
                            PlaybackStore.seekBy(-PlaybackStore.skipBackwardMs)
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        ACTION_SEEK_FORWARD -> {
                            PlaybackStore.seekBy(PlaybackStore.skipForwardMs)
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                    }
                    return super.onCustomCommand(session, controller, customCommand, args)
                }

                /** Playback resumption (DECISIONS (a)): serve live queue or rebuild from persisted state. */
                override fun onPlaybackResumption(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    isForPlayback: Boolean,
                ): com.google.common.util.concurrent.ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    // Corrupt queue degrades to nothing-to-resume, never crash.
                    return try {
                        resumeFuture()
                    } catch (t: Throwable) {
                        android.util.Log.e("PulsePlaybackService", "playback resumption failed", t)
                        com.google.common.util.concurrent.Futures.immediateFuture(
                            MediaSession.MediaItemsWithStartPosition(emptyList(), 0, 0L),
                        )
                    }
                }

                private fun resumeFuture(): com.google.common.util.concurrent.ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val items: List<QueueItemData>
                    val startIndex: Int
                    val startPositionMs: Long
                    val liveSnap = PlaybackStore.snapshot()
                    val liveIndex = PlaybackStore.fullQueue.indexOfFirst { it.id == liveSnap.currentId }
                    if (PlaybackStore.fullQueue.isNotEmpty() && liveIndex >= 0) {
                        items = PlaybackStore.fullQueue
                        startIndex = liveIndex
                        startPositionMs = liveSnap.positionMs
                    } else {
                        val repo = dev.pulse.kmp.data.LibraryRepository(filesDir)
                        val data = repo.load()
                        val state = repo.loadPlaybackState()
                        val queueIds = state?.lastQueueIds ?: data.lastQueueIds
                        val byId = data.tracks.associateBy { it.id }
                        items = queueIds.mapNotNull { byId[it] }.map { track ->
                            QueueItemData(
                                id = track.id,
                                uri = track.playableUri,
                                title = track.displayTitle,
                                artist = track.artist,
                                album = track.album,
                                durationMs = track.durationMs,
                            )
                        }
                        val currentId = state?.lastCurrentId ?: data.lastCurrentId
                        val foundIndex = items.indexOfFirst { it.id == currentId }
                        startIndex = foundIndex.coerceAtLeast(0)
                        // Current track gone from queue: never apply its position to track one.
                        // The per-track SQLite position (kept fresh by the
                        // service-side periodic save) wins over the session
                        // file's lastPositionMs, which goes stale during a
                        // long background listen; near-end restarts.
                        startPositionMs = if (foundIndex >= 0) {
                            val saved = try {
                                dev.pulse.kmp.data.PositionStore.getInstance(this@PulsePlaybackService)
                                    .get(currentId)
                            } catch (t: Throwable) {
                                null
                            }
                            dev.pulse.kmp.data.ResumeLogic.resumptionPositionMs(
                                savedPositionMs = saved,
                                sessionPositionMs = state?.lastPositionMs ?: data.lastPositionMs,
                                durationMs = items[foundIndex].durationMs,
                                records = dev.pulse.kmp.data.ResumeLogic.PositionMode.fromStored(
                                    data.settings.playbackPositionMode,
                                    data.settings.resumePlaybackOnTrackTap,
                                ).records,
                            )
                        } else {
                            0L
                        }
                        if (items.isNotEmpty()) {
                            PlaybackStore.restoreFullQueue(items)
                        }
                    }
                    PlaybackStore.prepareForResumption()
                    return com.google.common.util.concurrent.Futures.immediateFuture(
                        MediaSession.MediaItemsWithStartPosition(
                            items.toMediaItems(),
                            startIndex,
                            startPositionMs,
                        ),
                    )
                }
            })
            .build()
        mediaSession = session
        addSession(session)
        // In-app heart taps refresh notification icon.
        PlaybackStore.onFavoriteStateChanged = { refreshMediaButtons() }

        // Re-arm persisted sleep deadline.
        PlaybackStore.restoreSleepTimer(this)

        // Apply queue that arrived before service existed.
        if (PlaybackStore.pendingQueue != null) {
            PlaybackStore.applyPendingQueue(player)
        }
        android.util.Log.i("PulsePlaybackService", "service created, session ready")
        PlaybackStore.notifyChanged()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        android.util.Log.i(
            "PulsePlaybackService",
            "onGetSession from ${controllerInfo.packageName}, session=${mediaSession != null}",
        )
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = exoPlayer
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0 ||
            p.playbackState == Player.STATE_ENDED
        ) {
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        PlaybackStore.stopPeriodicPositionPersist()
        // Persist the outgoing position before the player goes away; the
        // throttled UI tick may never run again.
        try {
            val p = exoPlayer
            val id = p?.currentMediaItem?.mediaId
            if (p != null && !id.isNullOrBlank()) {
                val duration = p.duration
                PlaybackStore.persistOutgoingPosition(
                    id,
                    p.currentPosition.coerceAtLeast(0L),
                    if (duration == C.TIME_UNSET) 0L else duration.coerceAtLeast(0L),
                    p.playbackState == Player.STATE_ENDED,
                )
            }
        } catch (t: Throwable) {
            android.util.Log.e("PulsePlaybackService", "outgoing save on destroy failed", t)
        }
        PlaybackStore.onFavoriteStateChanged = null
        PlaybackStore.onRefreshNotificationRequest = null
        if (PlaybackStore.player === exoPlayer) {
            PlaybackStore.player = null
        }
        PlaybackStore.onServiceDestroyed()
        mediaSession?.let { session ->
            session.player.release()
            session.release()
        }
        mediaSession = null
        exoPlayer = null
        super.onDestroy()
    }
}
