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

/**
 * The real player, hosted the way production Android music apps do it:
 * an ExoPlayer inside a Media3 [MediaSessionService]. Media3 builds the
 * media notification from the player's state and delivers its buttons
 * (and lock-screen / Bluetooth commands) straight to the player.
 *
 * Repeat/shuffle preferences and the sleep timer live in
 * [PlaybackStore]; this service only owns the player instance.
 */
@OptIn(UnstableApi::class)
class PulsePlaybackService : MediaSessionService() {

    companion object {
        const val ACTION_TOGGLE_FAVORITE = "dev.pulse.kmp.TOGGLE_FAVORITE"
        const val ACTION_SEEK_BACK = "dev.pulse.kmp.SEEK_BACK"
        const val ACTION_SEEK_FORWARD = "dev.pulse.kmp.SEEK_FORWARD"
    }

    private var exoPlayer: ExoPlayer? = null
    private var mediaSession: MediaSession? = null

    // Notification custom commands (v1.0.5, official Media3 pattern:
    // MediaButtonPreferences + onConnect authorization + onCustomCommand).
    private val toggleFavoriteCommand = SessionCommand(ACTION_TOGGLE_FAVORITE, Bundle.EMPTY)
    private val seekBackCommand = SessionCommand(ACTION_SEEK_BACK, Bundle.EMPTY)
    private val seekForwardCommand = SessionCommand(ACTION_SEEK_FORWARD, Bundle.EMPTY)

    /**
     * Buttons for the media notification / system media controls.
     * Android 13+ SystemUI shows at most five: play/pause, previous,
     * next (derived from the Player), then overflow customs in order —
     * so the heart and seek-forward land in the visible slots and
     * seek-back follows for surfaces that show more.
     */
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
            PlaybackStore.enforceSpeed()
            PlaybackStore.enforceSpeedSoon()
            PlaybackStore.notifyChanged()
            refreshMediaButtons()
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            PlaybackStore.enforceSpeed()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) PlaybackStore.pauseIfSleepHeld()
            PlaybackStore.notifyChanged()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                PlaybackStore.pauseIfSleepHeld()
                PlaybackStore.clearError()
            }
            PlaybackStore.notifyChanged()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            android.util.Log.i("PulsePlaybackService", "playbackState=$playbackState")
            PlaybackStore.notifyChanged()
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            // Never fail silently: log + surface to the UI (DECISIONS (i)).
            PlaybackStore.reportError(error)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Explicit provider (official pattern): on some emulator/device
        // combos the lazily-created default provider never promotes
        // the service to foreground (startForegroundCount stays 0 and
        // no media notification is posted), so install it up front.
        try {
            setMediaNotificationProvider(
                androidx.media3.session.DefaultMediaNotificationProvider.Builder(this).build(),
            )
        } catch (t: Throwable) {
            android.util.Log.e("PulsePlaybackService", "setMediaNotificationProvider failed", t)
        }
        // Startup hardening (1.0.0): nothing in service creation may
        // crash the process. The Flutter original wrapped its audio
        // service init in try/catch with a fallback handler; the KMP
        // port originally let onCreate exceptions kill the app on
        // launch. Each stage below degrades instead of throwing.
        try {
            createPlayerAndSession()
        } catch (t: Throwable) {
            android.util.Log.e("PulsePlaybackService", "service init failed, degrading", t)
        }
        // POST_NOTIFICATIONS granted mid-playback: Media3 re-evaluates
        // the notification only on player events, so expose a nudge
        // the UI can call to post it immediately (DECISIONS (t)).
        // triggerNotificationUpdate() is Media3's official API for
        // exactly this ("an external event that can't be detected by
        // the session itself").
        PlaybackStore.onRefreshNotificationRequest = {
            try {
                triggerNotificationUpdate()
            } catch (t: Throwable) {
                android.util.Log.e("PulsePlaybackService", "notification refresh failed", t)
            }
        }
    }

    private fun createPlayerAndSession() {
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            // WAKE_MODE_LOCAL keeps the CPU awake for local-file playback
            // (long audiobooks must not stall when the screen sleeps).
            .setWakeMode(C.WAKE_MODE_LOCAL)
            // Exact seeks: precise-seek jumps and per-track resume land
            // on the requested millisecond even in 40-50h files
            // (docs/DECISIONS.md (l)). Buffering stays at Media3's
            // DefaultLoadControl, whose local-playback defaults
            // (1s min buffer, 50s max) suit on-device files.
            .setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
            // Seek increments match the in-app skip buttons (settings),
            // so COMMAND_SEEK_BACK/FORWARD from any controller agree.
            .setSeekBackIncrementMs(PlaybackStore.skipBackwardMs)
            .setSeekForwardIncrementMs(PlaybackStore.skipForwardMs)
            .build()
        player.repeatMode = Player.REPEAT_MODE_ALL
        player.addListener(playbackListener)
        exoPlayer = player
        PlaybackStore.player = player
        PlaybackStore.enforceSpeed()
        PlaybackStore.setAppContext(this)

        val session = MediaSession.Builder(this, player)
            .setBitmapLoader(EmbeddedArtworkBitmapLoader(this))
            .setMediaButtonPreferences(mediaButtonPreferences())
            .setCallback(object : MediaSession.Callback {
                // IMPORTANT: override onConnectAsync, NOT the deprecated
                // onConnect. The deprecated default returns EMPTY commands
                // with a NOT_IMPLEMENTED marker; deriving a result from it
                // (the previous implementation) silently gave every
                // controller — including Media3's internal notification
                // controller — no player commands at all, so its timeline
                // stayed masked-empty and MediaNotificationManager never
                // posted the media notification (docs/DECISIONS.md (s)).
                override fun onConnectAsync(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): ListenableFuture<MediaSession.ConnectionResult> {
                    // Start from the default accepted result (full command
                    // set for trusted controllers), then:
                    //  - remove COMMAND_SET_SPEED_AND_PITCH: the in-app UI
                    //    sets speed on the player directly; controllers
                    //    (system UI, Bluetooth) must not rewrite it.
                    //  - authorize the notification custom commands
                    //    (heart / seek back / seek forward).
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

                /**
                 * Playback resumption (docs/DECISIONS.md (a)): after the
                 * service was stopped or the device rebooted, system UI /
                 * Bluetooth can ask for the last session. Serve the live
                 * queue when we have one; otherwise rebuild it from the
                 * persisted library + playback-state files.
                 */
                override fun onPlaybackResumption(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    isForPlayback: Boolean,
                ): com.google.common.util.concurrent.ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    // Hardened (1.0.0): a corrupt persisted queue must
                    // degrade to "nothing to resume", never crash.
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
                    if (PlaybackStore.fullQueue.isNotEmpty()) {
                        items = PlaybackStore.fullQueue
                        val snap = PlaybackStore.snapshot()
                        startIndex = items.indexOfFirst { it.id == snap.currentId }.coerceAtLeast(0)
                        startPositionMs = snap.positionMs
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
                        startIndex = items.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
                        startPositionMs = state?.lastPositionMs ?: data.lastPositionMs
                        if (items.isNotEmpty()) {
                            PlaybackStore.restoreFullQueue(items)
                        }
                    }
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
        // In-app heart taps refresh the notification heart icon too.
        PlaybackStore.onFavoriteStateChanged = { refreshMediaButtons() }

        // Re-arm a persisted sleep-timer deadline (the process may have
        // been killed after the user armed it).
        PlaybackStore.restoreSleepTimer(this)

        // A setQueue that arrived before the service existed is applied now.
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
        PlaybackStore.onFavoriteStateChanged = null
        PlaybackStore.onRefreshNotificationRequest = null
        if (PlaybackStore.player === exoPlayer) {
            PlaybackStore.player = null
        }
        PlaybackStore.pendingQueue = null
        PlaybackStore.collapsed = false
        mediaSession?.let { session ->
            session.player.release()
            session.release()
        }
        mediaSession = null
        exoPlayer = null
        super.onDestroy()
    }
}
