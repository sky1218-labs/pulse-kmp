package dev.pulse.kmp.playback

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import dev.pulse.kmp.data.LibraryRepository
import dev.pulse.kmp.data.MediaPaths
import dev.pulse.kmp.data.PlaybackErrorLogic
import dev.pulse.kmp.data.PlaybackGuardLogic
import dev.pulse.kmp.data.PositionStore
import dev.pulse.kmp.data.ResumeLogic
import dev.pulse.kmp.data.Scanner

// ExoPlayer in a Media3 session service; prefs/sleep timer in PlaybackStore.
@OptIn(UnstableApi::class)
class PulsePlaybackService : MediaSessionService() {

    companion object {
        private const val TAG = "PulsePlaybackService"

        const val ACTION_TOGGLE_FAVORITE = "dev.pulse.kmp.TOGGLE_FAVORITE"
        const val ACTION_SEEK_BACK = "dev.pulse.kmp.SEEK_BACK"
        const val ACTION_SEEK_FORWARD = "dev.pulse.kmp.SEEK_FORWARD"

        // Cap on consecutive error skips (all-dead queue).
        const val MAX_ERROR_SKIPS = 10
    }

    private var exoPlayer: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private var artworkLoader: EmbeddedArtworkBitmapLoader? = null

    private val errorSkipBudget = PlaybackGuardLogic.ErrorSkipBudget(MAX_ERROR_SKIPS)

    // Refills the budget only after sustained real playback; reaching
    // READY proves nothing about the next track. One Handler instance:
    // removeCallbacks only matches messages posted through itself.
    private val mainHandler = Handler(Looper.getMainLooper())
    private var playingSinceMs: Long = 0L

    private val errorSkipResetRunnable = Runnable {
        val playedContinuouslyMs = System.currentTimeMillis() - playingSinceMs
        if (exoPlayer?.isPlaying == true &&
            PlaybackGuardLogic.shouldResetErrorSkips(playedContinuouslyMs)
        ) {
            errorSkipBudget.reset()
        }
    }

    private fun scheduleErrorSkipReset() {
        playingSinceMs = System.currentTimeMillis()
        mainHandler.removeCallbacks(errorSkipResetRunnable)
        mainHandler.postDelayed(
            errorSkipResetRunnable,
            PlaybackGuardLogic.SUSTAINED_PLAYBACK_RESET_MS,
        )
    }

    private fun cancelErrorSkipReset() {
        mainHandler.removeCallbacks(errorSkipResetRunnable)
    }

    // Play intent is re-read here, at act time: the user may have
    // paused or resumed while a missing file was being verified.
    private fun advanceToNextOrPause(player: ExoPlayer) {
        val playWhenReady = player.playWhenReady
        when {
            PlaybackStore.isCollapsedQueue -> {
                if (!PlaybackStore.advanceToLogicalNextAfterError()) {
                    player.pause()
                    player.playWhenReady = false
                }
            }
            player.hasNextMediaItem() -> {
                // A renamed next file must not be handed over with its
                // stale URI still in the player queue.
                PlaybackStore.refreshItemIfStale(player, player.nextMediaItemIndex)
                player.seekToNextMediaItem()
                player.prepare()
                player.playWhenReady = playWhenReady
            }
            else -> {
                player.pause()
                player.playWhenReady = false
            }
        }
        PlaybackStore.notifyChanged()
    }

    private fun stopAtErrorSkipLimit(player: ExoPlayer) {
        player.pause()
        player.playWhenReady = false
        PlaybackStore.notifyChanged()
    }

    // One budget unit per actual advance; at the limit playback stops
    // instead of wedging on the errored track.
    private fun skipAfterError(player: ExoPlayer) {
        if (!errorSkipBudget.tryConsume()) {
            stopAtErrorSkipLimit(player)
            return
        }
        advanceToNextOrPause(player)
    }

    private fun persistCurrentPosition(player: ExoPlayer) {
        val trackId = player.currentMediaItem?.mediaId
        if (trackId.isNullOrBlank()) return
        val durationMs = player.duration
        PlaybackStore.persistOutgoingPosition(
            trackId,
            player.currentPosition.coerceAtLeast(0L),
            if (durationMs == C.TIME_UNSET) 0L else durationMs.coerceAtLeast(0L),
            player.playbackState == Player.STATE_ENDED,
        )
    }

    // FILE_NOT_FOUND is not proof of deletion (dead URI / unmounted SD
    // look the same): verify off-thread before removing the row (bb).
    private fun verifyMissingThenAct(player: ExoPlayer, currentId: String) {
        if (currentId.isBlank()) {
            skipAfterError(player)
            return
        }
        Thread {
            val missingFileDecision = try {
                val track = LibraryRepository(filesDir).load()
                    .tracks.firstOrNull { it.id == currentId }
                if (track == null) {
                    PlaybackErrorLogic.MissingFileAction.SKIP to null
                } else {
                    val state = when (
                        Scanner.reachability(this, track)
                    ) {
                        Scanner.Reachability.REACHABLE ->
                            PlaybackErrorLogic.FileState.EXISTS
                        Scanner.Reachability.GONE ->
                            PlaybackErrorLogic.FileState.GONE
                        Scanner.Reachability.UNKNOWN ->
                            PlaybackErrorLogic.FileState.UNKNOWN
                    }
                    val mounted = Scanner.mountedRoots(this)
                        .any { MediaPaths.isUnder(track.path, it) }
                    PlaybackErrorLogic.missingFileAction(state, mounted) to track
                }
            } catch (error: Throwable) {
                Log.e(TAG, "missing-file verify failed", error)
                PlaybackErrorLogic.MissingFileAction.SKIP to null
            }
            Handler(Looper.getMainLooper()).post {
                val currentPlayer = exoPlayer ?: return@post
                // The queue may have moved on while verifying.
                if (currentPlayer.currentMediaItem?.mediaId != currentId) return@post
                val (action, track) = missingFileDecision
                when (action) {
                    PlaybackErrorLogic.MissingFileAction.REMOVE_AND_ADVANCE -> {
                        val missingFileHandler = PlaybackStore.onTrackFileMissing
                        when {
                            missingFileHandler == null -> skipAfterError(currentPlayer)
                            // The removal advances the queue, so it spends
                            // the same single budget unit as a skip.
                            !errorSkipBudget.tryConsume() ->
                                stopAtErrorSkipLimit(currentPlayer)
                            else -> missingFileHandler(currentId)
                        }
                    }
                    PlaybackErrorLogic.MissingFileAction.REPAIR_URI_AND_RETRY -> {
                        // A successful repair retries in place and spends
                        // no budget; only a failed one becomes a skip.
                        val repaired = track != null &&
                            PlaybackStore.repairCurrentUri(currentId, track.path)
                        if (repaired) {
                            PlaybackStore.onTrackUriDead?.invoke(currentId)
                        } else {
                            skipAfterError(currentPlayer)
                        }
                    }
                    // Keep the row and advance; play intent is re-read
                    // inside skipAfterError, not captured before verify.
                    PlaybackErrorLogic.MissingFileAction.SKIP ->
                        skipAfterError(currentPlayer)
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private val toggleFavoriteCommand = SessionCommand(ACTION_TOGGLE_FAVORITE, Bundle.EMPTY)
    private val seekBackCommand = SessionCommand(ACTION_SEEK_BACK, Bundle.EMPTY)
    private val seekForwardCommand = SessionCommand(ACTION_SEEK_FORWARD, Bundle.EMPTY)

    // Android 13+ shows at most five; customs go to overflow in order.
    private fun mediaButtonPreferences(): ImmutableList<CommandButton> {
        val currentId = PlaybackStore.snapshot().currentId
        val isFavorite = currentId.isNotEmpty() && PlaybackStore.isFavorite(currentId)
        return ImmutableList.of(
            CommandButton.Builder(
                if (isFavorite) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED,
            )
                .setDisplayName(if (isFavorite) "Remove from favorites" else "Add to favorites")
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
        } catch (error: Throwable) {
            Log.e(TAG, "refresh media buttons failed", error)
        }
    }

    private val playbackListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Landing with a saved position asks jump-or-restart (DECISIONS
            // (as)); repeat-one restarts without asking.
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

        // Every switch from any controller force-saves here (DECISIONS
        // (af)): external skips bypass the ViewModel, this sees them all.
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val hasEnded = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
            val hasSwitched = oldPosition.mediaItemIndex != newPosition.mediaItemIndex
            if (!hasSwitched && reason == Player.DISCONTINUITY_REASON_SEEK) {
                // External seek: re-arm the resume guard to the target.
                val seekId = newPosition.mediaItem?.mediaId
                if (!seekId.isNullOrBlank() && newPosition.positionMs > 0L) {
                    // Seeking the prompted track answers the prompt as
                    // restart; the timeout must not drag it back to 0.
                    if (PlaybackStore.pendingPrompt?.trackId == seekId) {
                        PlaybackStore.dismissPromptAsRestart()
                    }
                    PlaybackStore.onExternalSeek?.invoke(
                        seekId, newPosition.positionMs.coerceAtLeast(0L),
                    )
                }
                return
            }
            if (!hasSwitched && !hasEnded) return
            val outgoingTrackId = oldPosition.mediaItem?.mediaId ?: return
            // PositionInfo carries no duration; the queue knows it.
            val durationMs =
                PlaybackStore.fullQueue.firstOrNull { it.id == outgoingTrackId }?.durationMs ?: 0L
            PlaybackStore.persistOutgoingPosition(
                outgoingTrackId,
                oldPosition.positionMs.coerceAtLeast(0L),
                durationMs.coerceAtLeast(0L),
                hasEnded,
            )
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            PlaybackStore.enforceSpeed()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Play while the prompt is up = restart (already at 0).
            if (playWhenReady && PlaybackStore.pendingPrompt != null &&
                ResumeLogic.playDismissesPrompt(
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
                scheduleErrorSkipReset()
            } else {
                cancelErrorSkipReset()
                // Pause from any controller: force-save, not the next tick.
                exoPlayer?.let { persistCurrentPosition(it) }
            }
            PlaybackStore.notifyChanged()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            Log.i(TAG, "playbackState=$playbackState")
            if (playbackState == Player.STATE_ENDED) {
                PlaybackStore.onStopAtTrackEndEnded()
            }
            PlaybackStore.notifyChanged()
        }

        override fun onPlayerError(error: PlaybackException) {
            // Never fail silently (DECISIONS (i)); a deleted file must not
            // wedge the queue, bounded so an all-dead queue stops (bb).
            cancelErrorSkipReset()
            PlaybackStore.reportError(error)
            val currentPlayer = exoPlayer ?: return
            val currentId = currentPlayer.currentMediaItem?.mediaId.orEmpty()
            when (PlaybackErrorLogic.actionFor(error.errorCode)) {
                PlaybackErrorLogic.Action.STAY -> Unit
                PlaybackErrorLogic.Action.SKIP -> skipAfterError(currentPlayer)
                PlaybackErrorLogic.Action.REMOVE_AND_ADVANCE ->
                    verifyMissingThenAct(currentPlayer, currentId)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Explicit provider: the lazy default may never promote to foreground.
        try {
            setMediaNotificationProvider(
                DefaultMediaNotificationProvider.Builder(this).build(),
            )
        } catch (error: Throwable) {
            Log.e(TAG, "setMediaNotificationProvider failed", error)
        }
        try {
            createPlayerAndSession()
        } catch (error: Throwable) {
            Log.e(TAG, "service init failed, degrading", error)
        }
        // Mid-playback grant: nudge Media3 to post now (DECISIONS (t)).
        PlaybackStore.onRefreshNotificationRequest = {
            try {
                triggerNotificationUpdate()
            } catch (error: Throwable) {
                Log.e(TAG, "notification refresh failed", error)
            }
        }
    }

    private fun createPlayerAndSession() {
        // Settings first: resumption must honour prefs without the UI.
        PlaybackStore.applyPersistedSettings(this)
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true, // handleAudioFocus
            )
            .setHandleAudioBecomingNoisy(true)
            // Long local files must not stall when the screen sleeps.
            .setWakeMode(C.WAKE_MODE_LOCAL)
            // Exact seeks for precise resume in very long files (DECISIONS (l)).
            .setSeekParameters(SeekParameters.EXACT)
            .setSeekBackIncrementMs(
                PlaybackGuardLogic.clampedSkipMsFromMs(PlaybackStore.skipBackwardMs),
            )
            .setSeekForwardIncrementMs(
                PlaybackGuardLogic.clampedSkipMsFromMs(PlaybackStore.skipForwardMs),
            )
            // External previous always means the neighbouring item: Media3's
            // default restart past 3s would overwrite the saved position
            // after an auto-jump landing (DECISIONS (as)).
            .setMaxSeekToPreviousPositionMs(Long.MAX_VALUE)
            .build()
        player.addListener(playbackListener)
        exoPlayer = player
        PlaybackStore.player = player
        PlaybackStore.startPeriodicPositionPersist()
        PlaybackStore.applyPersistedSettings(this)
        PlaybackStore.enforceSpeed()
        PlaybackStore.setAppContext(this)

        val loader = EmbeddedArtworkBitmapLoader(this)
        artworkLoader = loader
        val session = MediaSession.Builder(this, player)
            .setBitmapLoader(loader)
            .setMediaButtonPreferences(mediaButtonPreferences())
            .setCallback(object : MediaSession.Callback {
                // onConnectAsync, NOT deprecated onConnect: empty commands
                // mean no notification controls (DECISIONS (s)).
                override fun onConnectAsync(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): ListenableFuture<MediaSession.ConnectionResult> {
                    // Controllers must not rewrite speed; authorize customs.
                    return Futures.transform(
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
                        MoreExecutors.directExecutor(),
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
                            val currentId = PlaybackStore.snapshot().currentId
                            if (currentId.isNotEmpty()) {
                                PlaybackStore.requestToggleFavorite(currentId)
                            }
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

                // Resumption (DECISIONS (a)): live queue or persisted rebuild.
                override fun onPlaybackResumption(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    isForPlayback: Boolean,
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    return try {
                        resumeFuture()
                    } catch (error: Throwable) {
                        Log.e(TAG, "playback resumption failed", error)
                        Futures.immediateFuture(
                            MediaSession.MediaItemsWithStartPosition(emptyList(), 0, 0L),
                        )
                    }
                }

                private fun resumeFuture(): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val items: List<QueueItemData>
                    val startIndex: Int
                    val startPositionMs: Long
                    val liveSnapshot = PlaybackStore.snapshot()
                    val liveIndex = PlaybackStore.fullQueue.indexOfFirst { it.id == liveSnapshot.currentId }
                    if (PlaybackStore.fullQueue.isNotEmpty() && liveIndex >= 0) {
                        items = PlaybackStore.fullQueue
                        startIndex = liveIndex
                        startPositionMs = liveSnapshot.positionMs
                    } else {
                        val repository = LibraryRepository(filesDir)
                        val libraryData = repository.load()
                        val playbackState = repository.loadPlaybackState()
                        val queueIds = playbackState?.lastQueueIds ?: libraryData.lastQueueIds
                        val tracksById = libraryData.tracks.associateBy { it.id }
                        items = queueIds.mapNotNull { tracksById[it] }.map { track ->
                            QueueItemData(
                                id = track.id,
                                uri = track.playableUri,
                                title = track.displayTitle,
                                artist = track.artist,
                                album = track.album,
                                durationMs = track.durationMs,
                            )
                        }
                        val currentId = playbackState?.lastCurrentId ?: libraryData.lastCurrentId
                        val foundIndex = items.indexOfFirst { it.id == currentId }
                        startIndex = foundIndex.coerceAtLeast(0)
                        // Never apply a gone track's position to track one.
                        // SQLite wins over the session file, which goes stale
                        // during a long background listen; near-end restarts.
                        startPositionMs = if (foundIndex >= 0) {
                            val savedPositionMs = try {
                                PositionStore.getInstance(this@PulsePlaybackService)
                                    .get(currentId)
                            } catch (ignored: Throwable) {
                                null
                            }
                            ResumeLogic.resumptionPositionMs(
                                savedPositionMs = savedPositionMs,
                                sessionPositionMs = playbackState?.lastPositionMs
                                    ?: libraryData.lastPositionMs,
                                durationMs = items[foundIndex].durationMs,
                                recordsPositions = ResumeLogic.PositionMode.fromStored(
                                    libraryData.settings.playbackPositionMode,
                                    libraryData.settings.resumePlaybackOnTrackTap,
                                ).recordsPositions,
                            )
                        } else {
                            0L
                        }
                        if (items.isNotEmpty()) {
                            PlaybackStore.restoreFullQueue(items)
                        }
                    }
                    PlaybackStore.prepareForResumption()
                    return Futures.immediateFuture(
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
        PlaybackStore.onFavoriteStateChanged = { refreshMediaButtons() }

        PlaybackStore.restoreSleepTimer(this)

        if (PlaybackStore.pendingQueue != null) {
            PlaybackStore.applyPendingQueue(player)
        }
        Log.i(TAG, "service created, session ready")
        PlaybackStore.notifyChanged()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        Log.i(
            "PulsePlaybackService",
            "onGetSession from ${controllerInfo.packageName}, session=${mediaSession != null}",
        )
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val currentPlayer = exoPlayer
        if (currentPlayer == null || !currentPlayer.playWhenReady ||
            currentPlayer.mediaItemCount == 0 ||
            currentPlayer.playbackState == Player.STATE_ENDED
        ) {
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        cancelErrorSkipReset()
        // The throttled UI tick may never run again.
        try {
            exoPlayer?.let { persistCurrentPosition(it) }
        } catch (error: Throwable) {
            Log.e(TAG, "outgoing save on destroy failed", error)
        }
        // Only the service that still owns the store player may clear
        // the shared callbacks and queue; a rebuilt service may already
        // have taken over while this instance was being destroyed.
        val ownsStorePlayer = exoPlayer != null && PlaybackStore.player === exoPlayer
        if (ownsStorePlayer) {
            PlaybackStore.stopPeriodicPositionPersist()
            PlaybackStore.onFavoriteStateChanged = null
            PlaybackStore.onRefreshNotificationRequest = null
            PlaybackStore.player = null
            PlaybackStore.onServiceDestroyed()
        }
        artworkLoader?.shutdown()
        artworkLoader = null
        mediaSession?.let { session ->
            session.player.release()
            session.release()
        }
        mediaSession = null
        exoPlayer = null
        super.onDestroy()
    }
}
