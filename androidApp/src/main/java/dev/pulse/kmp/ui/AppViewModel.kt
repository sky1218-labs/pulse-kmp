package dev.pulse.kmp.ui

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import dev.pulse.kmp.data.LibraryData
import dev.pulse.kmp.data.LibraryRepository
import dev.pulse.kmp.data.PositionStore
import dev.pulse.kmp.data.PlaybackStateData
import dev.pulse.kmp.data.Playlist
import dev.pulse.kmp.data.ResumeLogic
import dev.pulse.kmp.data.ScanMerge
import dev.pulse.kmp.data.Scanner
import dev.pulse.kmp.data.Settings
import dev.pulse.kmp.data.Track
import dev.pulse.kmp.playback.PlaybackSnapshot
import dev.pulse.kmp.playback.PlaybackStore
import dev.pulse.kmp.playback.PulsePlaybackService
import dev.pulse.kmp.playback.QueueItemData
import java.io.File
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ScanState {
    data object Idle : ScanState
    data class Scanning(val found: Int) : ScanState
    data class Done(val total: Int) : ScanState
    data class Failed(val message: String) : ScanState
}

/** Single state holder: library data, playback mirror, and all user actions. */
class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = LibraryRepository(app.filesDir)

    // SQLite is the position authority (docs/DECISIONS.md (m)); JSON keeps session state only.
    private val positionStore = PositionStore(app)

    private val _data = MutableStateFlow(
        repo.load().let { loaded ->
            val state = repo.loadPlaybackState()
            val withSession = if (state == null) {
                loaded
            } else {
                loaded.copy(
                    lastQueueIds = state.lastQueueIds,
                    lastCurrentId = state.lastCurrentId,
                    lastPositionMs = state.lastPositionMs,
                )
            }
            val dbPositions = try {
                val imported = positionStore.migrateIfEmpty(
                    ResumeLogic.mergePositions(state?.positions ?: emptyMap(), loaded.positions),
                )
                if (imported > 0) {
                    android.util.Log.i("PulseAppViewModel", "migrated $imported positions JSON->SQLite")
                }
                positionStore.getAll()
            } catch (t: Throwable) {
                android.util.Log.e("PulseAppViewModel", "position store init failed, using JSON copy", t)
                ResumeLogic.mergePositions(state?.positions ?: emptyMap(), loaded.positions)
            }
            withSession.copy(positions = dbPositions)
        },
    )
    val data: StateFlow<LibraryData> = _data.asStateFlow()

    private val _snapshot = MutableStateFlow(PlaybackSnapshot())
    val snapshot: StateFlow<PlaybackSnapshot> = _snapshot.asStateFlow()

    private val _queue = MutableStateFlow<List<Track>>(emptyList())
    val queue: StateFlow<List<Track>> = _queue.asStateFlow()

    /** Set synchronously on tap so Now Playing renders before the service binds. */
    private val _selectedTrack = MutableStateFlow<Track?>(null)
    val selectedTrack: StateFlow<Track?> = _selectedTrack.asStateFlow()

    private val _volume = MutableStateFlow(_data.value.settings.defaultVolume)
    val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _speed = MutableStateFlow(_data.value.settings.defaultPlaybackSpeed)
    val speed: StateFlow<Float> = _speed.asStateFlow()

    private val _sleepDeadline = MutableStateFlow(PlaybackStore.sleepDeadlineMs)
    val sleepDeadline: StateFlow<Long> = _sleepDeadline.asStateFlow()

    private val _sleepEndOfTrack = MutableStateFlow(false)
    val sleepEndOfTrack: StateFlow<Boolean> = _sleepEndOfTrack.asStateFlow()

    private val _scanState = MutableStateFlow<ScanState>(ScanState.Idle)
    val scanState: StateFlow<ScanState> = _scanState.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    private val _updateHint = MutableStateFlow<String?>(null)
    val updateHint: StateFlow<String?> = _updateHint.asStateFlow()

    private val _updateState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val updateState: StateFlow<UpdateState> = _updateState.asStateFlow()

    /** A MediaStore delete consent waiting for the user (system dialog). */
    private val _deleteConsent = MutableStateFlow<Pair<PendingIntent, Track>?>(null)
    val deleteConsent: StateFlow<Pair<PendingIntent, Track>?> = _deleteConsent.asStateFlow()

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var saveJob: Job? = null
    private var updateJob: Job? = null
    private var lastPositionSaveAt = 0L
    private var lastAutoScanAt = 0L

    /** Drives snapshot cadence: fast ticks only in foreground (DECISIONS (u)). */
    @Volatile private var uiForeground = true

    fun setUiForeground(foreground: Boolean) {
        uiForeground = foreground
    }

    // Resume guard: post-seek reports below target must not overwrite the saved position.
    @Volatile private var guardTrackId: String? = null
    @Volatile private var guardPositionMs: Long = 0L

    /** Last track seen in a snapshot; a change means a switch happened (possibly external). */
    @Volatile private var lastSnapshotTrackId: String = ""

    private fun armResumeGuard(trackId: String, positionMs: Long) {
        if (positionMs > 0L) {
            guardTrackId = trackId
            guardPositionMs = positionMs
        }
    }

    /** MediaStore change → debounced auto-scan; bypasses resume throttle on purpose. */
    private val observerHandler = Handler(Looper.getMainLooper())
    private val observerScan = Runnable { autoScan(force = true) }
    private val mediaObserver = object : ContentObserver(observerHandler) {
        override fun onChange(selfChange: Boolean) {
            observerHandler.removeCallbacks(observerScan)
            observerHandler.postDelayed(observerScan, OBSERVER_DEBOUNCE_MS)
        }
    }

    /** (Re)connect MediaController; retried on play so a failed bind never dead-ends taps. */
    private fun ensureController() {
        if (PlaybackStore.player != null || controllerFuture != null) return
        try {
            val app = getApplication<Application>()
            // Also start the service so MediaNotificationManager can promote it to foreground.
            try {
                app.startService(android.content.Intent(app, PulsePlaybackService::class.java))
            } catch (t: Throwable) {
                android.util.Log.e("PulseAppViewModel", "startService playback failed", t)
            }
            val token = SessionToken(app, ComponentName(app, PulsePlaybackService::class.java))
            controllerFuture = MediaController.Builder(app, token).buildAsync()
            controllerFuture?.addListener(
                {
                    try {
                        controllerFuture?.get()
                        android.util.Log.i("PulseAppViewModel", "MediaController connected")
                    } catch (e: ExecutionException) {
                        android.util.Log.e("PulseAppViewModel", "MediaController connect failed (execution)", e)
                        controllerFuture = null /* retry on next play */
                    } catch (t: Throwable) {
                        android.util.Log.e("PulseAppViewModel", "MediaController connect failed", t)
                        controllerFuture = null
                    }
                },
                { it.run() },
            )
        } catch (t: Throwable) {
            android.util.Log.e("PulseAppViewModel", "MediaController connect failed", t)
            controllerFuture = null
        }
    }

    fun t(key: String, vararg args: Any): String = Strings.t(_data.value.settings.locale, key, *args)

    val currentTrack: Track?
        get() {
            val id = _snapshot.value.currentId
            if (id.isNotBlank()) {
                _queue.value.find { it.id == id }?.let { return it }
                _data.value.tracks.find { it.id == id }?.let { return it }
            }
            return _selectedTrack.value
        }

    /** READ_MEDIA_AUDIO (API 33+) or READ_EXTERNAL_STORAGE (older). */
    fun hasAudioPermission(): Boolean {
        val app = getApplication<Application>()
        val permission = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED
    }

    // Background init work must degrade, never crash launch.
    private val startupExceptionHandler = CoroutineExceptionHandler { _, t ->
        android.util.Log.e("PulseAppViewModel", "background startup work failed", t)
    }

    init {
        try {
            PlaybackStore.setAppContext(app)
            PlaybackStore.updateRepeatModePref(_data.value.settings.repeatMode)
            PlaybackStore.updateShufflePref(_data.value.settings.shuffleEnabled)
            PlaybackStore.updateSkipPrefs(
                _data.value.settings.skipForwardSeconds,
                _data.value.settings.skipBackwardSeconds,
            )
            // Notification heart routes through the same toggle as the UI.
            PlaybackStore.onToggleFavoriteRequest = { id -> toggleFavorite(id) }
            PlaybackStore.favoriteStateProvider = { id ->
                _data.value.tracks.find { it.id == id }?.favorite == true
            }
            if (PlaybackStore.sleepDeadlineMs > 0L) {
                _sleepDeadline.value = PlaybackStore.sleepDeadlineMs
            }
        } catch (t: Throwable) {
            android.util.Log.e("PulseAppViewModel", "playback prefs init failed", t)
        }

        // Transport goes through PlaybackStore directly (same process).
        ensureController()

        // Auto-scan: docs/DECISIONS.md (g).
        try {
            app.contentResolver.registerContentObserver(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                true,
                mediaObserver,
            )
        } catch (t: Throwable) {
            android.util.Log.e("PulseAppViewModel", "MediaStore observer registration failed", t)
        }

        // Event-driven save: docs/DECISIONS.md (f).
        PlaybackStore.onStateChanged = {
            refreshSnapshot()
            persistPlaybackProgress()
        }

        // Outgoing-position saves from the service (any controller's
        // switch/pause): docs/DECISIONS.md (af).
        PlaybackStore.onPersistOutgoingPosition = { trackId, positionMs, durationMs, ended ->
            persistOutgoingFromService(trackId, positionMs, durationMs, ended)
        }

        // Bad persisted queue degrades to empty, never a crash.
        try {
            val d = _data.value
            if (d.lastQueueIds.isNotEmpty()) {
                val byId = d.tracks.associateBy { it.id }
                val restored = d.lastQueueIds.mapNotNull { byId[it] }
                val startIdx = restored.indexOfFirst { it.id == d.lastCurrentId }.coerceAtLeast(0)
                if (restored.isNotEmpty()) {
                    _queue.value = restored
                    _selectedTrack.value = restored.getOrNull(startIdx)
                    armResumeGuard(d.lastCurrentId, d.lastPositionMs)
                    PlaybackStore.setQueue(
                        restored.map { it.toQueueItem() },
                        startIdx,
                        d.lastPositionMs,
                        autoplay = d.settings.autoResume,
                    )
                    PlaybackStore.setVolume(_volume.value)
                    PlaybackStore.setSpeed(_speed.value)
                }
            }
        } catch (t: Throwable) {
            android.util.Log.e("PulseAppViewModel", "session restore failed, starting empty", t)
            _queue.value = emptyList()
        }

        viewModelScope.launch(startupExceptionHandler) {
            while (true) {
                try {
                    refreshSnapshot()
                    persistPlaybackProgress()
                } catch (t: Throwable) {
                    android.util.Log.e("PulseAppViewModel", "snapshot loop tick failed", t)
                }
                // Background: slow tick only (DECISIONS (u)).
                delay(
                    when {
                        !uiForeground -> BACKGROUND_TICK_MS
                        _snapshot.value.playing -> 500L
                        else -> 2000L
                    },
                )
            }
        }

        // Drop stale update APKs.
        viewModelScope.launch(Dispatchers.IO) {
            Updater.cleanupOldUpdates(getApplication(), keepVersion = null)
        }
        if (_data.value.settings.autoUpdateEnabled) {
            beginUpdate(interactive = false)
        }
    }

    override fun onCleared() {
        // Final progress flush.
        try { persistPlaybackProgress(force = true, sync = true) } catch (t: Throwable) {
            android.util.Log.e("PulseAppViewModel", "final progress flush failed", t)
        }
        try {
            controllerFuture?.let { MediaController.releaseFuture(it) }
        } catch (t: Throwable) {
            // Releasing a dead controller must not crash teardown.
        }
        PlaybackStore.onStateChanged = null
        PlaybackStore.onPersistOutgoingPosition = null
        PlaybackStore.onToggleFavoriteRequest = null
        PlaybackStore.favoriteStateProvider = null
        observerHandler.removeCallbacks(observerScan)
        try {
            getApplication<Application>().contentResolver.unregisterContentObserver(mediaObserver)
        } catch (t: Throwable) {
            // Teardown must not crash.
        }
        super.onCleared()
    }

    private fun refreshSnapshot() {
        val snap = PlaybackStore.snapshot()
        _snapshot.value = snap
        // Track changed (possibly via notification/headset): protect the
        // new track's saved position from near-zero reports until playback
        // passes it — a skip-back restart at 0 must not erase the resume
        // point (DECISIONS (af)).
        if (snap.playerBound && snap.currentId.isNotBlank() && snap.currentId != lastSnapshotTrackId) {
            lastSnapshotTrackId = snap.currentId
            _data.value.positions[snap.currentId]?.let { saved ->
                if (snap.positionMs < saved) armResumeGuard(snap.currentId, saved)
            }
        }
        // Sleep timer fired natively: clear local mirror.
        if (_sleepDeadline.value > 0L && PlaybackStore.sleepDeadlineMs <= 0L &&
            System.currentTimeMillis() >= _sleepDeadline.value - 500L
        ) {
            _sleepDeadline.value = 0L
        }
    }

    /**
     * Persist progress (docs/DECISIONS.md (f)). [force] bypasses the 5s throttle;
     * [sync] writes on the caller thread for teardown. Unbound snapshots and
     * guard-blocked reports must never overwrite a saved position.
     */
    private fun persistPlaybackProgress(force: Boolean = false, sync: Boolean = false) {
        val snap = _snapshot.value
        if (!ResumeLogic.mayPersist(snap.playerBound, snap.currentId)) return
        if (ResumeLogic.guardBlocksSave(guardTrackId, guardPositionMs, snap.currentId, snap.positionMs, snap.ended)) return
        if (ResumeLogic.guardSatisfied(guardPositionMs, snap.positionMs) && guardTrackId == snap.currentId) {
            guardTrackId = null
            guardPositionMs = 0L
        }
        val now = System.currentTimeMillis()
        if (!force && now - lastPositionSaveAt < 5000L) return
        lastPositionSaveAt = now
        val queueIds = _queue.value.map { it.id }
        val clear = ResumeLogic.shouldClearOnSave(snap.positionMs, snap.durationMs, snap.ended)
        // A zero report (track just restarted at 0) must never overwrite a
        // saved resume point; PositionStore.upsert already ignores <= 0.
        val newPositions = when {
            clear -> _data.value.positions - snap.currentId
            snap.positionMs > 0L -> _data.value.positions + (snap.currentId to snap.positionMs)
            else -> _data.value.positions
        }
        val savedPosition = if (clear) 0L else snap.positionMs
        // Sync in-memory copy without scheduling a full library.json write.
        _data.value = _data.value.copy(
            positions = newPositions,
            lastQueueIds = queueIds,
            lastCurrentId = snap.currentId,
            lastPositionMs = savedPosition,
        )
        // JSON positions written empty so JSON/SQLite can never disagree.
        val state = PlaybackStateData(
            positions = emptyMap(),
            lastQueueIds = queueIds,
            lastCurrentId = snap.currentId,
            lastPositionMs = savedPosition,
        )
        val writeAll = {
            try {
                if (clear) positionStore.delete(snap.currentId)
                else positionStore.upsert(snap.currentId, snap.positionMs)
            } catch (t: Throwable) {
                android.util.Log.e("PulseAppViewModel", "position upsert failed", t)
            }
            repo.savePlaybackState(state)
        }
        if (sync) {
            writeAll()
        } else {
            viewModelScope.launch(Dispatchers.IO) { writeAll() }
        }
        android.util.Log.i(
            "PulseAppViewModel",
            "persistProgress id=" + snap.currentId + " pos=" + snap.positionMs +
                " dur=" + snap.durationMs + " force=" + force + " clear=" + clear,
        )
    }

    /** Force-save progress now (pause / background / lifecycle stops). */
    fun flushPlaybackProgress() {
        refreshSnapshot()
        persistPlaybackProgress(force = true)
    }

    /** Persist the outgoing track's final position before a switch. */
    private fun persistOutgoingPosition() {
        val snap = _snapshot.value
        if (!ResumeLogic.mayPersist(snap.playerBound, snap.currentId)) return
        persistPlaybackProgress(force = true)
    }

    /**
     * Service-reported outgoing save (switch/pause from any controller,
     * DECISIONS (af)). Writes only the per-track position — session state
     * (lastCurrentId etc.) stays owned by [persistPlaybackProgress], which
     * already points at the incoming track. Guard rules apply unchanged.
     */
    private fun persistOutgoingFromService(trackId: String, positionMs: Long, durationMs: Long, ended: Boolean) {
        if (ResumeLogic.guardBlocksSave(guardTrackId, guardPositionMs, trackId, positionMs, ended)) return
        val action = ResumeLogic.outgoingAction(positionMs, durationMs, ended)
        if (action == ResumeLogic.OutgoingAction.SKIP) return
        val clear = action == ResumeLogic.OutgoingAction.CLEAR
        _data.value = _data.value.copy(
            positions = if (clear) _data.value.positions - trackId
            else _data.value.positions + (trackId to positionMs),
        )
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (clear) positionStore.delete(trackId) else positionStore.upsert(trackId, positionMs)
            } catch (t: Throwable) {
                android.util.Log.e("PulseAppViewModel", "outgoing position save failed", t)
            }
        }
        android.util.Log.i(
            "PulseAppViewModel",
            "persistOutgoing id=" + trackId + " pos=" + positionMs + " clear=" + clear + " via=service",
        )
    }

    private fun updateData(transform: (LibraryData) -> LibraryData) {
        _data.value = transform(_data.value)
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(800L)
            val snapshotData = _data.value
            withContext(Dispatchers.IO) { repo.save(snapshotData) }
        }
    }

    fun showToast(message: String) {
        _toast.value = message
        viewModelScope.launch {
            delay(2200L)
            if (_toast.value == message) _toast.value = null
        }
    }

    // playback

    private fun Track.toQueueItem() = QueueItemData(
        id = id, uri = playableUri, title = displayTitle, artist = artist, album = album, durationMs = durationMs,
    )

    fun playTrack(track: Track, queueTracks: List<Track>) {
        // Snapshot still points at outgoing track; save it before switching.
        if (_snapshot.value.currentId.isNotBlank() && _snapshot.value.currentId != track.id) {
            persistOutgoingPosition()
        }
        val list = if (queueTracks.any { it.id == track.id }) queueTracks else listOf(track) + queueTracks
        val idx = list.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        _queue.value = list
        _selectedTrack.value = track
        ensureController()
        val ids = list.map { it.id }
        // Already-loaded track: keep playing; never seek to 0 on tap.
        if (track.id == _snapshot.value.currentId && PlaybackStore.queueReadyForSeek(ids)) {
            if (!_snapshot.value.playing) {
                _snapshot.value = _snapshot.value.copy(playing = true)
                PlaybackStore.play()
            }
            return
        }
        val start = if (track.id == _snapshot.value.currentId) {
            _snapshot.value.positionMs
        } else {
            resumePositionMs(track)
        }
        armResumeGuard(track.id, start)
        android.util.Log.i("PulseAppViewModel", "playTrack id=" + track.id + " resumeStart=" + start)
        // Rebuilding same playlist keeps current item; seek instead, rebuild only if list changed.
        if (PlaybackStore.queueReadyForSeek(ids)) {
            PlaybackStore.seekToIndex(idx, start, autoplay = true)
        } else {
            PlaybackStore.setQueue(list.map { it.toQueueItem() }, idx, start, autoplay = true)
        }
        PlaybackStore.setVolume(_volume.value)
        PlaybackStore.setSpeed(_speed.value)
    }

    /** Saved position used as-is; only near-end restarts. */
    private fun resumePositionMs(track: Track): Long = ResumeLogic.resolveResume(
        savedMs = _data.value.positions[track.id],
        durationMs = track.durationMs,
        resumeEnabled = _data.value.settings.resumePlaybackOnTrackTap,
    )

    fun jumpToQueueTrack(track: Track) {
        val q = _queue.value
        if (q.any { it.id == track.id }) playTrack(track, q)
        else playTrack(track, q + track)
    }

    fun togglePlay() {
        val playing = _snapshot.value.playing
        _snapshot.value = _snapshot.value.copy(playing = !playing)
        if (playing) {
            PlaybackStore.pause()
            // Pause must survive process kill: save now.
            refreshSnapshot()
            persistPlaybackProgress(force = true)
        } else {
            PlaybackStore.playFromUser()
        }
    }

    fun next() {
        persistOutgoingPosition()
        PlaybackStore.next()
    }
    fun previous() {
        persistOutgoingPosition()
        PlaybackStore.previous()
    }
    fun seekTo(ms: Long) {
        val id = _snapshot.value.currentId
        if (id.isNotBlank()) armResumeGuard(id, ms)
        PlaybackStore.seekTo(ms)
        // Seek target must be remembered even if process dies before next save.
        viewModelScope.launch {
            delay(350L)
            refreshSnapshot()
            persistPlaybackProgress(force = true)
        }
    }
    fun seekBy(deltaMs: Long) = PlaybackStore.seekBy(deltaMs)

    fun setVolume(v: Float) {
        _volume.value = v.coerceIn(0f, 1f)
        PlaybackStore.setVolume(_volume.value)
    }

    fun setSpeed(s: Float) {
        _speed.value = s.coerceIn(0.5f, 2.0f)
        PlaybackStore.setSpeed(_speed.value)
    }

    fun cycleRepeat() {
        val next = when (_data.value.settings.repeatMode) {
            "all" -> "one"
            "one" -> "off"
            else -> "all"
        }
        updateSettings { it.copy(repeatMode = next) }
        PlaybackStore.updateRepeatModePref(next)
    }

    fun toggleShuffle() {
        val next = !_data.value.settings.shuffleEnabled
        updateSettings { it.copy(shuffleEnabled = next) }
        PlaybackStore.updateShufflePref(next)
    }

    fun playNext(track: Track) {
        val current = currentTrack
        if (current == null || _queue.value.isEmpty()) {
            playTrack(track, listOf(track))
            return
        }
        val without = _queue.value.filter { it.id != track.id }
        val curIdx = without.indexOfFirst { it.id == current.id }
        val next = without.toMutableList().apply { add(curIdx + 1, track) }
        _queue.value = next
        PlaybackStore.syncQueue(next.map { it.toQueueItem() })
    }

    fun addToQueue(track: Track) {
        if (_queue.value.isEmpty()) {
            playTrack(track, listOf(track))
            return
        }
        if (_queue.value.any { it.id == track.id }) return
        val next = _queue.value + track
        _queue.value = next
        PlaybackStore.syncQueue(next.map { it.toQueueItem() })
    }

    // sleep timer

    fun startSleepTimed(ms: Long) {
        val s = _data.value.settings
        val deadline = System.currentTimeMillis() + ms
        PlaybackStore.setStopAtTrackEndEnabled(false)
        _sleepEndOfTrack.value = false
        PlaybackStore.setSleepTimer(deadline, if (s.sleepTimerFadeOutEnabled) s.sleepTimerFadeOutSeconds else 0)
        _sleepDeadline.value = deadline
    }

    fun startSleepEndOfTrack() {
        PlaybackStore.setSleepTimer(0L, 0)
        _sleepDeadline.value = 0L
        PlaybackStore.setStopAtTrackEndEnabled(true)
        _sleepEndOfTrack.value = true
    }

    fun stopSleep() {
        PlaybackStore.setSleepTimer(0L, 0)
        _sleepDeadline.value = 0L
        if (_sleepEndOfTrack.value) {
            PlaybackStore.setStopAtTrackEndEnabled(false)
            _sleepEndOfTrack.value = false
        }
        PlaybackStore.setVolume(_volume.value)
    }

    // library

    fun updateSettings(transform: (Settings) -> Settings) {
        updateData { d -> d.copy(settings = transform(d.settings)) }
        val s = _data.value.settings
        PlaybackStore.updateSkipPrefs(s.skipForwardSeconds, s.skipBackwardSeconds)
    }

    fun toggleFavorite(trackId: String) {
        updateData { d ->
            d.copy(tracks = dev.pulse.kmp.data.Favorites.toggle(d.tracks, trackId))
        }
        PlaybackStore.onFavoriteStateChanged?.invoke()
        _queue.value = _queue.value.map { tr ->
            _data.value.tracks.find { it.id == tr.id } ?: tr
        }
    }

    fun createPlaylist(name: String) {
        val now = System.currentTimeMillis()
        val playlist = Playlist(
            id = "p_$now",
            name = name.ifBlank { "Playlist" },
            createdAt = now,
            updatedAt = now,
        )
        updateData { d -> d.copy(playlists = d.playlists + playlist) }
    }

    fun renamePlaylist(id: String, name: String) {
        updateData { d ->
            d.copy(playlists = d.playlists.map {
                if (it.id == id) it.copy(name = name, updatedAt = System.currentTimeMillis()) else it
            })
        }
    }

    fun deletePlaylist(id: String) {
        updateData { d -> d.copy(playlists = d.playlists.filter { it.id != id }) }
    }

    fun addToPlaylist(playlistId: String, track: Track) {
        updateData { d ->
            d.copy(playlists = d.playlists.map { p ->
                if (p.id == playlistId && track.id !in p.trackIds) {
                    p.copy(trackIds = p.trackIds + track.id, updatedAt = System.currentTimeMillis())
                } else p
            })
        }
    }

    fun setPlaylistTrackIds(playlistId: String, ids: List<String>) {
        updateData { d ->
            d.copy(playlists = d.playlists.map {
                if (it.id == playlistId) it.copy(trackIds = ids, updatedAt = System.currentTimeMillis()) else it
            })
        }
    }

    /** Remove one track from one playlist only (file + library stay). */
    fun removeFromPlaylist(playlistId: String, trackId: String) {
        updateData { d -> ResumeLogic.removeFromPlaylist(d, playlistId, trackId) }
    }

    fun removeTrackFromLibrary(trackId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try { positionStore.delete(trackId) } catch (t: Throwable) { /* best effort */ }
        }
        updateData { d -> ResumeLogic.removeFromLibrary(d, trackId) }
        if (_queue.value.any { it.id == trackId }) {
            val next = _queue.value.filter { it.id != trackId }
            _queue.value = next
            if (currentTrack?.id == trackId) PlaybackStore.stopPlayback()
            else PlaybackStore.syncQueue(next.map { it.toQueueItem() })
        }
    }

    fun clearLibrary() {
        PlaybackStore.stopPlayback()
        _queue.value = emptyList()
        _selectedTrack.value = null
        updateData { d -> d.copy(tracks = emptyList(), playlists = emptyList(), positions = emptyMap()) }
    }

    fun clearAllData() {
        PlaybackStore.stopPlayback()
        _queue.value = emptyList()
        _selectedTrack.value = null
        _data.value = LibraryData()
        viewModelScope.launch(Dispatchers.IO) { repo.save(LibraryData()) }
    }

    fun resetSettings() {
        updateData { d -> d.copy(settings = Settings(locale = d.settings.locale)) }
    }

    // scanning

    /** Auto-scan (docs/DECISIONS.md (g)): single MediaStore query, throttled; [force] bypasses. */
    fun autoScan(force: Boolean = false) {
        if (_scanState.value is ScanState.Scanning) return
        if (!hasAudioPermission()) return
        val nowMs = System.currentTimeMillis()
        if (!force && nowMs - lastAutoScanAt < AUTO_SCAN_THROTTLE_MS) return
        lastAutoScanAt = nowMs
        _scanState.value = ScanState.Scanning(0)
        viewModelScope.launch {
            try {
                val ctx = getApplication<Application>()
                val merged = withContext(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    // Hint indexer so fresh files appear sooner.
                    Scanner.kickMediaScan(
                        ctx,
                        listOf("/storage/emulated/0/Music", "/storage/emulated/0/Download"),
                    )
                    val found = Scanner.queryAllMediaStore(ctx, now)
                    // Empty result + non-empty library = failed query; never wipe library.
                    if (found.isEmpty() && _data.value.tracks.isNotEmpty()) return@withContext null
                    ScanMerge.merge(
                        existingTracks = _data.value.tracks,
                        existingPlaylists = _data.value.playlists,
                        found = found,
                        // Full-device scan: prune files MediaStore no longer reports.
                        successfulFolders = listOf("/"),
                        now = now,
                    )
                }
                if (merged == null) {
                    _scanState.value = ScanState.Done(_data.value.tracks.size)
                    return@launch
                }
                val live = merged.tracks.map { it.id }.toSet()
                updateData { d ->
                    d.copy(
                        tracks = merged.tracks,
                        playlists = merged.playlists,
                        positions = d.positions.filterKeys { it in live },
                    )
                }
                val nextQueue = _queue.value.mapNotNull { queued -> merged.tracks.find { it.id == queued.id } }
                val queueChanged = nextQueue.map { it.id to it.path } != _queue.value.map { it.id to it.path }
                val currentId = _snapshot.value.currentId
                _queue.value = nextQueue
                if (_selectedTrack.value != null && merged.tracks.none { it.id == _selectedTrack.value?.id }) {
                    _selectedTrack.value = null
                }
                if (currentId.isNotBlank() && nextQueue.none { it.id == currentId }) {
                    PlaybackStore.stopPlayback()
                } else if (queueChanged && nextQueue.isNotEmpty()) {
                    PlaybackStore.syncQueue(nextQueue.map { it.toQueueItem() })
                }
                _scanState.value = ScanState.Done(merged.tracks.size)
            } catch (t: Throwable) {
                _scanState.value = ScanState.Failed(t.message ?: "scan failed")
            }
        }
    }

    /** Manual rescan (Library status screen). Bypasses the throttle. */
    fun rescanLibrary() = autoScan(force = true)

    fun cleanupMissing(): Int {
        val missing = _data.value.tracks.filter { !File(it.path).exists() }
        for (tr in missing) removeTrackFromLibrary(tr.id)
        return missing.size
    }

    // file deletion

    /** Android 11+ needs MediaStore consent via [deleteConsent]; older/app-owned delete directly. */
    fun requestDeleteFile(track: Track) {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            var launched = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val uri = withContext(Dispatchers.IO) { findMediaStoreUri(ctx, track.path) }
                if (uri != null) {
                    val request = MediaStore.createDeleteRequest(ctx.contentResolver, listOf(uri))
                    _deleteConsent.value = request to track
                    launched = true
                }
            }
            if (!launched) {
                val ok = withContext(Dispatchers.IO) {
                    try { File(track.path).delete() } catch (t: Throwable) { false }
                }
                if (ok) {
                    removeTrackFromLibrary(track.id)
                    showToast(t("fileDeleted"))
                } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                    showToast(t("fileDeleteFailed"))
                } else {
                    // No MediaStore row and direct delete failed.
                    showToast(t("fileDeleteFailed"))
                }
            }
        }
    }

    fun onDeleteConsentResult(granted: Boolean) {
        val pending = _deleteConsent.value ?: return
        _deleteConsent.value = null
        if (granted) {
            removeTrackFromLibrary(pending.second.id)
            showToast(t("fileDeleted"))
        } else {
            showToast(t("fileDeleteFailed"))
        }
    }

    private fun findMediaStoreUri(ctx: Application, path: String): Uri? {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        return try {
            ctx.contentResolver.query(
                collection,
                arrayOf(MediaStore.Audio.Media._ID),
                "${MediaStore.Audio.Media.DATA} = ?",
                arrayOf(path),
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(0)
                    Uri.withAppendedPath(collection, id.toString())
                } else null
            }
        } catch (t: Throwable) {
            null
        }
    }

    // in-app update

    /** Check now and, when a newer APK exists, download it inside the app. */
    fun checkForUpdateNow() = beginUpdate(interactive = true)

    /** Startup checks throttled 24h; prompts before downloading, never silent/browser. */
    private fun beginUpdate(interactive: Boolean) {
        if (_updateState.value is UpdateState.Downloading) return
        if (!interactive) {
            val prefs = getApplication<Application>()
                .getSharedPreferences("pulse_update_check", android.content.Context.MODE_PRIVATE)
            val lastAt = prefs.getLong("fullCheckedAt", 0L)
            if (lastAt > 0L && System.currentTimeMillis() - lastAt < 24 * 60 * 60 * 1000L) return
            prefs.edit().putLong("fullCheckedAt", System.currentTimeMillis()).apply()
        }
        updateJob?.cancel()
        updateJob = viewModelScope.launch(startupExceptionHandler) {
            if (interactive) _updateState.value = UpdateState.Checking
            val abis = Build.SUPPORTED_ABIS?.toList().orEmpty()
                .ifEmpty { listOf("arm64-v8a", "armeabi-v7a") }
            when (val lookup = Updater.lookup(abis)) {
                is UpdateLookup.Update -> {
                    // Ignored versions stay silent on automatic checks (DECISIONS (aj));
                    // a manual check always shows the result.
                    val prompt = dev.pulse.kmp.data.UpdatePromptPolicy.shouldPrompt(
                        latest = lookup.info.version,
                        current = Updater.CURRENT_VERSION,
                        ignoredVersion = UpdateChecker.ignoredVersion(getApplication()),
                        interactive = interactive,
                    )
                    if (prompt) {
                        _updateHint.value = lookup.info.version
                        _updateState.value = UpdateState.Available(lookup.info)
                    }
                }
                UpdateLookup.UpToDate -> {
                    _updateHint.value = null
                    if (interactive) _updateState.value = UpdateState.UpToDate
                }
                UpdateLookup.Failed -> {
                    if (interactive) {
                        _updateState.value = UpdateState.Failed(null, t("updateCheckFailed"))
                    }
                }
            }
        }
    }

    /** Download the available update inside the app (with progress). */
    fun startUpdateDownload() {
        val state = _updateState.value
        val info = when (state) {
            is UpdateState.Available -> state.info
            is UpdateState.Failed -> state.info
            else -> null
        }
        if (info == null) {
            checkForUpdateNow()
            return
        }
        updateJob?.cancel()
        updateJob = viewModelScope.launch(startupExceptionHandler) { downloadUpdate(info) }
    }

    private suspend fun downloadUpdate(info: ReleaseInfo) {
        _updateState.value = UpdateState.Downloading(info, 0)
        val file = Updater.download(getApplication(), info) { pct ->
            _updateState.value = UpdateState.Downloading(info, pct)
        }
        _updateState.value = if (file != null) {
            UpdateState.Downloaded(info, file)
        } else {
            UpdateState.Failed(info, t("updateDownloadFailed"))
        }
    }

    /** The system installer intent for a downloaded update, or null. */
    fun updateInstallIntent(): Intent? {
        val state = _updateState.value as? UpdateState.Downloaded ?: return null
        val ctx = getApplication<Application>()
        return if (Updater.canInstall(ctx)) {
            Updater.installIntent(ctx, state.file)
        } else {
            null
        }
    }

    fun unknownSourcesIntent(): Intent =
        Updater.unknownSourcesSettingsIntent(getApplication())

    fun canInstallUpdates(): Boolean = Updater.canInstall(getApplication())

    fun resetUpdateState() {
        updateJob?.cancel()
        _updateState.value = UpdateState.Idle
    }

    // update hint

    /** Ignore this version: no automatic prompt for it again; the next version prompts. */
    fun ignoreUpdateVersion(version: String) {
        UpdateChecker.dismiss(getApplication(), version)
        if (_updateHint.value == version) _updateHint.value = null
        resetUpdateState()
    }

    fun dismissUpdateHint() {
        val v = _updateHint.value ?: return
        UpdateChecker.dismiss(getApplication(), v)
        _updateHint.value = null
    }

    private companion object {
        /** Auto-scan throttle: resume bursts rescan at most this often. */
        const val AUTO_SCAN_THROTTLE_MS = 20_000L

        // Background cadence (DECISIONS (u)).
        const val BACKGROUND_TICK_MS = 10_000L

        /** MediaStore observer debounce before the forced rescan. */
        const val OBSERVER_DEBOUNCE_MS = 3_000L
    }

}

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val info: ReleaseInfo) : UpdateState
    data class Downloading(val info: ReleaseInfo, val percent: Int) : UpdateState
    data class Downloaded(val info: ReleaseInfo, val file: java.io.File) : UpdateState
    data class Failed(val info: ReleaseInfo?, val message: String) : UpdateState
}
