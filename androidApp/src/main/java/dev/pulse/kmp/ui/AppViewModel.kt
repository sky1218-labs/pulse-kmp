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

/**
 * The single state holder: library data (persisted JSON), the playback
 * mirror (polled from PlaybackStore at the same cadence the design spec
 * used — 500 ms playing / 2 s paused), and all user actions. The UI is
 * a pure function of these flows.
 */
class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = LibraryRepository(app.filesDir)

    // Resume positions: SQLite is the authority (PositionStore,
    // docs/DECISIONS.md (m)). playback-state.json keeps only session
    // state; its legacy positions (and library.json's copy) are
    // migrated into SQLite on first run, max-merged, JSON untouched.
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

    /**
     * The track the user most recently chose to play (or the restored
     * last-session track), set synchronously on tap — before the player
     * confirms. Now Playing renders this while the service is still
     * binding, instead of a blank screen (device report 2026-12-02).
     */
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

    /**
     * Whether the UI is in the foreground (MainActivity onStart /
     * onStop). Drives the snapshot loop cadence: fast ticks only
     * while someone is looking at the screen (DECISIONS (u)).
     */
    @Volatile private var uiForeground = true

    fun setUiForeground(foreground: Boolean) {
        uiForeground = foreground
    }

    // Resume guard (Flutter _resumePositionGuard, v1.0.2): after a
    // seek/restore the player briefly reports positions below the
    // target; those reports must not overwrite the saved position.
    @Volatile private var guardTrackId: String? = null
    @Volatile private var guardPositionMs: Long = 0L

    private fun armResumeGuard(trackId: String, positionMs: Long) {
        if (positionMs > 0L) {
            guardTrackId = trackId
            guardPositionMs = positionMs
        }
    }

    /**
     * MediaStore change → auto-scan after a short debounce. This path
     * bypasses the resume throttle on purpose: a file copied in just
     * before launch is indexed seconds later, and a throttled skip
     * would leave it invisible until the next resume.
     */
    private val observerHandler = Handler(Looper.getMainLooper())
    private val observerScan = Runnable { autoScan(force = true) }
    private val mediaObserver = object : ContentObserver(observerHandler) {
        override fun onChange(selfChange: Boolean) {
            observerHandler.removeCallbacks(observerScan)
            observerHandler.postDelayed(observerScan, OBSERVER_DEBOUNCE_MS)
        }
    }

    /**
     * (Re)connect the MediaController that brings the playback service
     * up. Called at init and again on play when the player is missing,
     * so a failed first bind never leaves taps doing nothing.
     */
    private fun ensureController() {
        if (PlaybackStore.player != null || controllerFuture != null) return
        try {
            val app = getApplication<Application>()
            // Canonical Media3 pattern: also *start* the service (not
            // just bind via the controller) so it lives in the started
            // state and MediaNotificationManager can promote it to
            // foreground with the media notification.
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

    // Startup hardening (1.0.0): background work in init must degrade,
    // never crash the process on launch (a pre-release device launch crash).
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
            // Notification heart button routes through the same toggle
            // as the UI so state, persistence and icons stay in sync.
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

        // Connect a MediaController: the canonical way to bring the
        // MediaSessionService up. Transport itself goes through
        // PlaybackStore directly (same process).
        ensureController()

        // Auto-scan (docs/DECISIONS.md (g)): watch MediaStore so files
        // added while the app is alive appear without any user action.
        try {
            app.contentResolver.registerContentObserver(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                true,
                mediaObserver,
            )
        } catch (t: Throwable) {
            android.util.Log.e("PulseAppViewModel", "MediaStore observer registration failed", t)
        }

        // Player events (play/pause, track change, seek) also persist
        // the session immediately (event-driven save, docs/DECISIONS.md
        // (f)); the 5s throttle in persistPlaybackProgress still caps
        // the write rate.
        PlaybackStore.onStateChanged = {
            refreshSnapshot()
            persistPlaybackProgress()
        }

        // Restore the last session as a paused queue. Hardened: a bad
        // persisted queue degrades to an empty queue, never a crash.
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
                // Background (screen off, audiobook playing): nobody
                // sees the UI, so don't wake the CPU twice a second
                // for it (DECISIONS (u)). Position saving continues
                // on this slow tick plus the event-driven force saves
                // (pause / seek / track change / onStop flush).
                delay(
                    when {
                        !uiForeground -> BACKGROUND_TICK_MS
                        _snapshot.value.playing -> 500L
                        else -> 2000L
                    },
                )
            }
        }

        // Drop update APKs from older versions (installed or abandoned).
        viewModelScope.launch(Dispatchers.IO) {
            Updater.cleanupOldUpdates(getApplication(), keepVersion = null)
        }
        if (_data.value.settings.autoUpdateEnabled) {
            beginUpdate(interactive = false)
        }
    }

    override fun onCleared() {
        // Last chance to persist progress before the process goes away.
        try { persistPlaybackProgress(force = true, sync = true) } catch (t: Throwable) {
            android.util.Log.e("PulseAppViewModel", "final progress flush failed", t)
        }
        try {
            controllerFuture?.let { MediaController.releaseFuture(it) }
        } catch (t: Throwable) {
            // Releasing a dead controller must not crash teardown.
        }
        PlaybackStore.onStateChanged = null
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
        // The timed sleep timer fired natively: clear the local mirror.
        if (_sleepDeadline.value > 0L && PlaybackStore.sleepDeadlineMs <= 0L &&
            System.currentTimeMillis() >= _sleepDeadline.value - 500L
        ) {
            _sleepDeadline.value = 0L
        }
    }

    /**
     * Persist the playback session to the small playback-state file
     * (never the whole library document). Called from the 500ms
     * snapshot loop and from player events; throttled to one write
     * per 5s, so the worst-case loss window after a process kill is
     * ~5s of progress (docs/DECISIONS.md (f)).
     */
    /**
     * Persist progress. [force] bypasses the 5s throttle (pause, track
     * change, seek, background, teardown); [sync] writes on the caller
     * thread so teardown cannot lose the write. Unbound (pending)
     * snapshots and guard-blocked reports never overwrite a saved
     * position — that was the 1.0.1 resume-wipe bug.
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
        val newPositions = if (clear) {
            _data.value.positions - snap.currentId
        } else {
            _data.value.positions + (snap.currentId to snap.positionMs)
        }
        val savedPosition = if (clear) 0L else snap.positionMs
        // Keep the in-memory library copy in sync (session restore and
        // the next library save read from it) without scheduling a
        // full library.json write.
        _data.value = _data.value.copy(
            positions = newPositions,
            lastQueueIds = queueIds,
            lastCurrentId = snap.currentId,
            lastPositionMs = savedPosition,
        )
        // Session only in JSON; positions go to SQLite (single-row
        // upsert, or DELETE when near-end). The JSON positions field
        // is written empty so the two stores can never disagree.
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

    /* ------------------------------ playback ------------------------------ */

    private fun Track.toQueueItem() = QueueItemData(
        id = id, uri = playableUri, title = displayTitle, artist = artist, album = album, durationMs = durationMs,
    )

    fun playTrack(track: Track, queueTracks: List<Track>) {
        // The snapshot still points at the outgoing track here; save
        // its final position before the queue switches (v1.0.2).
        if (_snapshot.value.currentId.isNotBlank() && _snapshot.value.currentId != track.id) {
            persistOutgoingPosition()
        }
        val list = if (queueTracks.any { it.id == track.id }) queueTracks else listOf(track) + queueTracks
        val idx = list.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        _queue.value = list
        _selectedTrack.value = track
        ensureController()
        val ids = list.map { it.id }
        // Tapping the song that is already loaded just keeps playing.
        // Seeking it back to 0 was restarting the track on every tap.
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
        // Rebuilding the same playlist makes ExoPlayer keep the current item,
        // so a tap on another row never switches. Seek when the queue is
        // already loaded; rebuild only when the list itself changed.
        if (PlaybackStore.queueReadyForSeek(ids)) {
            PlaybackStore.seekToIndex(idx, start, autoplay = true)
        } else {
            PlaybackStore.setQueue(list.map { it.toQueueItem() }, idx, start, autoplay = true)
        }
        PlaybackStore.setVolume(_volume.value)
        PlaybackStore.setSpeed(_speed.value)
    }

    /** Flutter rule: a saved position is used as-is; only near-end restarts. */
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
            // Pause must survive a process kill: save now, unthrottled.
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
        // The seek target is the position to remember even if the
        // process dies before the next throttled save.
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

    /* ------------------------------ sleep timer ------------------------------ */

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

    /* ------------------------------ library ------------------------------ */

    fun updateSettings(transform: (Settings) -> Settings) {
        updateData { d -> d.copy(settings = transform(d.settings)) }
        val s = _data.value.settings
        PlaybackStore.updateSkipPrefs(s.skipForwardSeconds, s.skipBackwardSeconds)
    }

    fun toggleFavorite(trackId: String) {
        updateData { d ->
            d.copy(tracks = dev.pulse.kmp.data.Favorites.toggle(d.tracks, trackId))
        }
        // Keep the notification heart icon in step.
        PlaybackStore.onFavoriteStateChanged?.invoke()
        // Keep the queued copy's flag in step for the player's heart.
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

    /* ------------------------------ scanning ------------------------------ */

    /**
     * Auto-scan (docs/DECISIONS.md (g)): one indexed MediaStore query
     * for every music file on the device — no folder picking, no
     * all-files access. Triggered on launch/resume (MainActivity),
     * right after the permission grant, and by the MediaStore
     * ContentObserver. Throttled so observer bursts don't rescan in a
     * loop; [force] is the manual Rescan button.
     */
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
                    // Hint the system indexer about the usual music
                    // locations so freshly copied files show up sooner.
                    Scanner.kickMediaScan(
                        ctx,
                        listOf("/storage/emulated/0/Music", "/storage/emulated/0/Download"),
                    )
                    val found = Scanner.queryAllMediaStore(ctx, now)
                    // An empty result with a non-empty library means the
                    // query failed (permission revoked mid-flight, provider
                    // hiccup) — never wipe the library on a failed scan.
                    if (found.isEmpty() && _data.value.tracks.isNotEmpty()) return@withContext null
                    ScanMerge.merge(
                        existingTracks = _data.value.tracks,
                        existingPlaylists = _data.value.playlists,
                        found = found,
                        // Full-device scan: every absolute path is "under"
                        // the root, so files MediaStore no longer reports
                        // are pruned from the library.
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

    /* ------------------------------ file deletion ------------------------------ */

    /**
     * Delete the actual audio file. On Android 11+ most files need the
     * system's consent dialog (MediaStore delete request); the UI
     * launches [deleteConsent] and reports back via
     * [onDeleteConsentResult]. Older systems / app-owned files delete
     * directly.
     */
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

    /* ------------------------------ in-app update ------------------------------ */

    /** Check now and, when a newer APK exists, download it inside the app. */
    fun checkForUpdateNow() = beginUpdate(interactive = true)

    /**
     * In-app update check. Startup checks are throttled to once per
     * 24h; a manual check always runs. When a newer release exists
     * the app PROMPTS first (version + notes) and only downloads
     * after the user taps update — nothing downloads silently, and
     * nothing ever opens a browser. The final install confirmation
     * is Android's own system dialog (sideloading cannot be silent).
     */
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
                    _updateHint.value = lookup.info.version
                    _updateState.value = UpdateState.Available(lookup.info)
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

    /* ------------------------------ update hint ------------------------------ */

    fun dismissUpdateHint() {
        val v = _updateHint.value ?: return
        UpdateChecker.dismiss(getApplication(), v)
        _updateHint.value = null
    }

    private companion object {
        /** Auto-scan throttle: resume bursts rescan at most this often. */
        const val AUTO_SCAN_THROTTLE_MS = 20_000L

        // Background snapshot-loop cadence (DECISIONS (u)): slow
        // enough to stop wasting wakeups on an unseen UI, fast
        // enough that a hard process kill loses at most ~10s of
        // progress (event-driven force saves cover the rest).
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
