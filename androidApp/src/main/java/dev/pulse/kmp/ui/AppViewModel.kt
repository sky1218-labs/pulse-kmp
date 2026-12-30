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
import dev.pulse.kmp.data.MediaPaths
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
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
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
    private val positionStore = PositionStore.getInstance(app)

    /** Legacy JSON positions were migrated; JSON copies still need clearing once. */
    private var legacyJsonPositionsPresent = false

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
                val imported = positionStore.migratePositions(
                    ResumeLogic.mergePositions(state?.positions ?: emptyMap(), loaded.positions),
                )
                if (imported > 0) {
                    android.util.Log.i("PulseAppViewModel", "migrated $imported positions JSON->SQLite")
                }
                legacyJsonPositionsPresent =
                    loaded.positions.isNotEmpty() || (state?.positions?.isNotEmpty() == true)
                positionStore.getAll()
            } catch (t: Throwable) {
                android.util.Log.e("PulseAppViewModel", "position store init failed, using JSON copy", t)
                ResumeLogic.mergePositions(state?.positions ?: emptyMap(), loaded.positions)
            }
            withSession.copy(positions = dbPositions)
        },
    )
    val data: StateFlow<LibraryData> = _data.asStateFlow()

    /** Settings only: position/library writes must not recompose settings UI. */
    val settings: StateFlow<Settings> = _data
        .map { it.settings }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, _data.value.settings)

    /** Tracks only: position/session writes must not recompose lists. */
    val tracks: StateFlow<List<Track>> = _data
        .map { it.tracks }
        .distinctUntilChanged { a, b -> a === b }
        .stateIn(viewModelScope, SharingStarted.Eagerly, _data.value.tracks)

    /** Playlists only, same isolation as [tracks]. */
    val playlists: StateFlow<List<Playlist>> = _data
        .map { it.playlists }
        .distinctUntilChanged { a, b -> a === b }
        .stateIn(viewModelScope, SharingStarted.Eagerly, _data.value.playlists)

    private val _snapshot = MutableStateFlow(PlaybackSnapshot())
    val snapshot: StateFlow<PlaybackSnapshot> = _snapshot.asStateFlow()

    /** Current track + play intent, seeded so lists highlight on frame one
     *  without reading StateFlow.value inside composition. Intent
     *  (playWhenReady), not isPlaying: buffering/focus-ducked playback
     *  must still show the pause icon. */
    val currentPlaying: StateFlow<Pair<String, Boolean>> = _snapshot
        .map { it.currentId to it.playWhenReady }
        .distinctUntilChanged()
        .stateIn(
            viewModelScope, SharingStarted.Eagerly,
            _snapshot.value.let { it.currentId to it.playWhenReady },
        )

    /** Actually audible right now; drives equalizer/artwork animation only. */
    val isPlayingNow: StateFlow<Boolean> = _snapshot
        .map { it.playing }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, _snapshot.value.playing)

    /** MiniPlayer progress fraction only, so position ticks recompose
     *  the progress bar leaf instead of the whole pill (with blur). */
    val progressFraction: StateFlow<Float> = _snapshot
        .map {
            if (it.durationMs > 0L) {
                (it.positionMs.toFloat() / it.durationMs.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0f)

    /** Jump-or-restart prompt raised by PlaybackStore (any landing path). */
    private val _resumePrompt =
        MutableStateFlow<dev.pulse.kmp.playback.PlaybackStore.ResumePrompt?>(null)
    val resumePrompt: StateFlow<dev.pulse.kmp.playback.PlaybackStore.ResumePrompt?> =
        _resumePrompt.asStateFlow()

    fun answerResumePrompt(jump: Boolean) = PlaybackStore.answerPrompt(jump)

    private fun positionMode(): ResumeLogic.PositionMode =
        ResumeLogic.PositionMode.fromStored(
            _data.value.settings.playbackPositionMode,
            _data.value.settings.resumePlaybackOnTrackTap,
        )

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
    private var saveGeneration = 0
    private var updateJob: Job? = null
    private var updateGeneration = 0
    private var toastGeneration = 0

    /** All position/session/library writes serialize here so old writes cannot land after new ones. */
    private val writeDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pulse-writes").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    /** Bumped by explicit clears so already-queued writes cannot resurrect cleared data. */
    @Volatile private var writeGeneration = 0

    private fun launchWrite(block: () -> Unit) {
        val generation = writeGeneration
        viewModelScope.launch(writeDispatcher) {
            if (generation != writeGeneration) return@launch
            try {
                block()
            } catch (t: Throwable) {
                android.util.Log.e("PulseAppViewModel", "serialized write failed", t)
            }
        }
    }

    /** Pending explicit clear, completed synchronously in onCleared if needed. */
    private var pendingClearData: LibraryData? = null
    private var lastPositionSaveAt = 0L

    // Last progress actually written, so unchanged periodic saves
    // (paused/background) skip the file write, the SQLite upsert and
    // the _data copy entirely instead of rewriting every tick.
    private var lastPersistedSession: PlaybackStateData? = null
    private var lastPersistedTrackId: String = ""
    private var lastPersistedPositionMs: Long = -1L
    private var cachedQueueRef: List<Track>? = null
    private var cachedQueueIds: List<String> = emptyList()

    /** Queue ids recomputed only when the queue list itself changes. */
    private fun currentQueueIds(): List<String> {
        val queue = _queue.value
        if (queue !== cachedQueueRef) {
            cachedQueueRef = queue
            cachedQueueIds = queue.map { it.id }
        }
        return cachedQueueIds
    }
    private var lastAutoScanAt = 0L

    /** A forced scan requested while one was running; honoured once it ends. */
    private var pendingRescan = false
    private var pendingRescanChain = 0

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

    private fun clearResumeGuard() {
        guardTrackId = null
        guardPositionMs = 0L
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
            PlaybackStore.updatePositionModePref(positionMode())
            PlaybackStore.updateSavedPositions(_data.value.positions)
            // Notification heart routes through the same toggle as the UI.
            PlaybackStore.onToggleFavoriteRequest = { id -> toggleFavorite(id) }
            // File deleted under the player: drop the dead row, advance queue.
            PlaybackStore.onTrackFileMissing = { id -> removeTrackFromLibrary(id) }
            // File exists but its MediaStore URI died: keep the row,
            // clear the URI so playback uses the path, and rescan so
            // a fresh row (if the indexer recreates one) is adopted.
            PlaybackStore.onTrackUriDead = { id ->
                updateData { d ->
                    d.copy(tracks = d.tracks.map {
                        if (it.id == id) it.copy(contentUri = "") else it
                    })
                }
                _queue.value = _queue.value.map {
                    if (it.id == id) it.copy(contentUri = "") else it
                }
                autoScan(force = true)
            }
            // External same-track seek: move the resume guard to the
            // chosen target, even backwards, so saves are not blocked
            // by a guard armed for the pre-seek position.
            PlaybackStore.onExternalSeek = { trackId, targetMs ->
                if (targetMs > 0L) {
                    guardTrackId = trackId
                    guardPositionMs = targetMs
                }
            }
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
        PlaybackStore.onPromptChanged = { prompt -> _resumePrompt.value = prompt }
        PlaybackStore.onPromptRestart = { trackId ->
            if (guardTrackId == trackId) clearResumeGuard()
        }
        PlaybackStore.onAutoJump = { trackId, targetMs -> armResumeGuard(trackId, targetMs) }
        _resumePrompt.value = PlaybackStore.pendingPrompt
        PlaybackStore.onSleepStateCleared = {
            _sleepDeadline.value = 0L
            _sleepEndOfTrack.value = false
        }
        // Explicit seek (any controller): arm the guard to the chosen target
        // and persist the target directly — a snapshot taken before the seek
        // lands must never be force-saved over it.
        PlaybackStore.onExplicitSeek = { trackId, targetMs ->
            persistSeekTarget(trackId, targetMs)
        }

        if (legacyJsonPositionsPresent) {
            // Migration done: erase JSON position copies so they can never
            // resurrect a deleted/rewound SQLite position on a later launch.
            legacyJsonPositionsPresent = false
            launchWrite {
                repo.save(_data.value)
                val d = _data.value
                repo.savePlaybackState(
                    PlaybackStateData(
                        lastQueueIds = d.lastQueueIds,
                        lastCurrentId = d.lastCurrentId,
                        lastPositionMs = d.lastPositionMs,
                    ),
                )
            }
        }

        // Bad persisted queue degrades to empty, never a crash.
        try {
            val d = _data.value
            if (d.lastQueueIds.isNotEmpty()) {
                val byId = d.tracks.associateBy { it.id }
                val restored = d.lastQueueIds.mapNotNull { byId[it] }
                val foundIdx = restored.indexOfFirst { it.id == d.lastCurrentId }
                val startIdx = foundIdx.coerceAtLeast(0)
                // Current track gone: never apply its position to the first track.
                val startPositionMs = if (foundIdx >= 0) {
                    dev.pulse.kmp.data.ResumeLogic.restorePositionMs(
                        savedPositionMs = d.positions[d.lastCurrentId],
                        sessionPositionMs = d.lastPositionMs,
                        records = dev.pulse.kmp.data.ResumeLogic.PositionMode.fromStored(
                            d.settings.playbackPositionMode, d.settings.resumePlaybackOnTrackTap,
                        ).records,
                    )
                } else {
                    0L
                }
                if (restored.isNotEmpty()) {
                    val snap = PlaybackStore.snapshot()
                    if (!ResumeLogic.sessionRestoreNeedsQueue(
                            snap.playerBound, snap.currentId, restored.map { it.id },
                        )
                    ) {
                        // UI recreated while playback continued: sync state
                        // only, never rebuild the live queue.
                        _queue.value = restored
                        _selectedTrack.value =
                            restored.firstOrNull { it.id == snap.currentId }
                                ?: restored.getOrNull(startIdx)
                        _snapshot.value = snap
                    } else {
                        _queue.value = restored
                        _selectedTrack.value = restored.getOrNull(startIdx)
                        if (foundIdx >= 0) armResumeGuard(d.lastCurrentId, startPositionMs)
                        PlaybackStore.setQueue(
                            restored.map { it.toQueueItem() },
                            startIdx,
                            startPositionMs,
                            autoplay = d.settings.autoResume,
                            suppressPrompt = true,
                        )
                        PlaybackStore.setVolume(_volume.value)
                        PlaybackStore.setSpeed(_speed.value)
                    }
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
        // A pending explicit clear finishes first, synchronously.
        pendingClearData?.let { cleared ->
            pendingClearData = null
            try {
                positionStore.clearAll()
                repo.clearPlaybackState()
                repo.save(cleared)
            } catch (t: Throwable) {
                android.util.Log.e("PulseAppViewModel", "pending clear flush failed", t)
            }
        }
        // Final progress + pending debounced library save, synchronously.
        saveJob?.cancel()
        saveGeneration++
        try { persistPlaybackProgress(force = true, sync = true) } catch (t: Throwable) {
            android.util.Log.e("PulseAppViewModel", "final progress flush failed", t)
        }
        try { repo.save(_data.value) } catch (t: Throwable) {
            android.util.Log.e("PulseAppViewModel", "final library flush failed", t)
        }
        writeDispatcher.close()
        try {
            controllerFuture?.let { MediaController.releaseFuture(it) }
        } catch (t: Throwable) {
            // Releasing a dead controller must not crash teardown.
        }
        PlaybackStore.onStateChanged = null
        PlaybackStore.onPersistOutgoingPosition = null
        PlaybackStore.onSleepStateCleared = null
        PlaybackStore.onPromptChanged = null
        PlaybackStore.onPromptRestart = null
        PlaybackStore.onAutoJump = null
        PlaybackStore.onExplicitSeek = null
        PlaybackStore.onToggleFavoriteRequest = null
        PlaybackStore.onTrackFileMissing = null
        PlaybackStore.onTrackUriDead = null
        PlaybackStore.onExternalSeek = null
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
        // Sleep state lives in PlaybackStore; mirrors follow it (fired/cancelled/stopped).
        if (_sleepDeadline.value != PlaybackStore.sleepDeadlineMs) {
            _sleepDeadline.value = PlaybackStore.sleepDeadlineMs
        }
        if (_sleepEndOfTrack.value != PlaybackStore.stopAtTrackEnd) {
            _sleepEndOfTrack.value = PlaybackStore.stopAtTrackEnd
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
        if (!positionMode().records) {
            // Recording off: keep the session queue/current fresh but
            // store no position (saved positions stay untouched), so a
            // relaunch starts the track from the beginning.
            val nowOff = System.currentTimeMillis()
            if (!force && nowOff - lastPositionSaveAt < 5000L) return
            lastPositionSaveAt = nowOff
            val stateOff = PlaybackStateData(
                positions = emptyMap(),
                lastQueueIds = currentQueueIds(),
                lastCurrentId = snap.currentId,
                lastPositionMs = 0L,
            )
            // Unchanged session (paused/background tick): nothing to write.
            if (!sync && stateOff == lastPersistedSession) return
            lastPersistedSession = stateOff
            val currentOff = _data.value
            if (currentOff.lastQueueIds != stateOff.lastQueueIds ||
                currentOff.lastCurrentId != stateOff.lastCurrentId ||
                currentOff.lastPositionMs != 0L
            ) {
                _data.value = currentOff.copy(
                    lastQueueIds = stateOff.lastQueueIds,
                    lastCurrentId = stateOff.lastCurrentId,
                    lastPositionMs = 0L,
                )
            }
            if (sync) {
                repo.savePlaybackState(stateOff)
            } else {
                launchWrite { repo.savePlaybackState(stateOff, fsync = force) }
            }
            return
        }
        if (ResumeLogic.guardBlocksSave(guardTrackId, guardPositionMs, snap.currentId, snap.positionMs, snap.ended)) return
        if (ResumeLogic.guardSatisfied(guardPositionMs, snap.positionMs) && guardTrackId == snap.currentId) {
            guardTrackId = null
            guardPositionMs = 0L
        }
        val now = System.currentTimeMillis()
        if (!force && now - lastPositionSaveAt < 5000L) return
        lastPositionSaveAt = now
        val queueIds = currentQueueIds()
        val clear = ResumeLogic.shouldClearOnSave(snap.positionMs, snap.durationMs, snap.ended)
        // A zero report (track just restarted at 0) must never overwrite a
        // saved resume point; PositionStore.upsert already ignores <= 0.
        val newPositions = when {
            clear -> _data.value.positions - snap.currentId
            snap.positionMs > 0L -> _data.value.positions + (snap.currentId to snap.positionMs)
            else -> _data.value.positions
        }
        val savedPosition = if (clear) 0L else snap.positionMs
        // JSON positions written empty so JSON/SQLite can never disagree.
        val state = PlaybackStateData(
            positions = emptyMap(),
            lastQueueIds = queueIds,
            lastCurrentId = snap.currentId,
            lastPositionMs = savedPosition,
        )
        val sessionChanged = state != lastPersistedSession
        val positionChanged = snap.currentId != lastPersistedTrackId ||
            savedPosition != lastPersistedPositionMs
        // Unchanged (paused/background tick): the persisted copy is
        // already correct, so skip the write, the upsert and the
        // _data copy. Forced saves still write when anything changed
        // (DECISIONS (af)); teardown sync always writes.
        if (!sync && !sessionChanged && !positionChanged) return
        lastPersistedSession = state
        lastPersistedTrackId = snap.currentId
        lastPersistedPositionMs = savedPosition
        // Sync in-memory copy without scheduling a full library.json write,
        // and only when a field actually changed (no whole-app recompose).
        val current = _data.value
        if (current.positions != newPositions ||
            current.lastQueueIds != queueIds ||
            current.lastCurrentId != snap.currentId ||
            current.lastPositionMs != savedPosition
        ) {
            _data.value = current.copy(
                positions = newPositions,
                lastQueueIds = queueIds,
                lastCurrentId = snap.currentId,
                lastPositionMs = savedPosition,
            )
            PlaybackStore.updateSavedPositions(newPositions)
        }
        val writeAll = {
            if (positionChanged || sync) {
                try {
                    if (clear) positionStore.delete(snap.currentId)
                    else positionStore.upsert(snap.currentId, snap.positionMs)
                } catch (t: Throwable) {
                    android.util.Log.e("PulseAppViewModel", "position upsert failed", t)
                }
            }
            // Periodic writes skip fsync; forced/teardown writes keep it.
            repo.savePlaybackState(state, fsync = force || sync)
        }
        if (sync) {
            writeAll()
        } else {
            launchWrite { writeAll() }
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
        if (!positionMode().records) return
        if (ResumeLogic.guardBlocksSave(guardTrackId, guardPositionMs, trackId, positionMs, ended)) return
        val action = ResumeLogic.outgoingAction(positionMs, durationMs, ended)
        if (action == ResumeLogic.OutgoingAction.SKIP) return
        val clear = action == ResumeLogic.OutgoingAction.CLEAR
        // Already persisted at this exact position: skip the write
        // and the _data copy (the log line below stays as evidence).
        val alreadySaved = if (clear) {
            trackId !in _data.value.positions
        } else {
            _data.value.positions[trackId] == positionMs
        }
        if (!alreadySaved) {
            _data.value = _data.value.copy(
                positions = if (clear) _data.value.positions - trackId
                else _data.value.positions + (trackId to positionMs),
            )
            PlaybackStore.updateSavedPositions(_data.value.positions)
        }
        if (alreadySaved) {
            android.util.Log.i(
                "PulseAppViewModel",
                "persistOutgoing id=" + trackId + " pos=" + positionMs + " clear=" + clear + " via=service",
            )
            return
        }
        launchWrite {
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
        val generation = ++saveGeneration
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(800L)
            val snapshotData = _data.value
            withContext(writeDispatcher) {
                // A newer update (or teardown flush) supersedes this snapshot.
                if (generation == saveGeneration) repo.save(snapshotData)
            }
        }
    }

    fun showToast(message: String) {
        val generation = ++toastGeneration
        _toast.value = message
        viewModelScope.launch {
            delay(2200L)
            if (generation == toastGeneration) _toast.value = null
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
            if (!_snapshot.value.playWhenReady) {
                _snapshot.value = _snapshot.value.copy(playing = true, playWhenReady = true)
                PlaybackStore.playFromUser()
            }
            return
        }
        // Land at 0; if the track has a saved position the transition
        // hook pauses and asks jump-or-restart (default restart).
        val start = if (track.id == _snapshot.value.currentId) {
            _snapshot.value.positionMs
        } else {
            0L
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
    private fun resumePositionMs(track: Track): Long =
        ResumeLogic.resolveResume(
            savedMs = _data.value.positions[track.id],
            durationMs = track.durationMs,
            resumeEnabled = positionMode().records,
        )

    fun jumpToQueueTrack(track: Track) {
        val q = _queue.value
        if (q.any { it.id == track.id }) playTrack(track, q)
        else playTrack(track, q + track)
    }

    fun togglePlay() {
        // Play intent, not isPlaying: while buffering or focus-ducked
        // isPlaying is false but the user means pause.
        val playing = _snapshot.value.playWhenReady
        _snapshot.value = _snapshot.value.copy(playing = !playing, playWhenReady = !playing)
        if (playing) {
            PlaybackStore.pause()
            // Pause must survive process kill: save now. A real position
            // means the stale resume guard must not block this save.
            refreshSnapshot()
            // Only a position past the guard target proves the guard stale;
            // below target the saved resume point must survive the pause.
            if (guardTrackId == _snapshot.value.currentId &&
                ResumeLogic.guardSatisfied(guardPositionMs, _snapshot.value.positionMs)
            ) {
                clearResumeGuard()
            }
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
        // onExplicitSeek arms the guard + persists the target.
        PlaybackStore.seekTo(ms)
    }

    fun seekBy(deltaMs: Long) {
        PlaybackStore.seekBy(deltaMs)
    }

    /** Persist an explicit seek target now; guard armed to it until playback passes it. */
    private fun persistSeekTarget(trackId: String, targetMs: Long) {
        if (!positionMode().records) return
        val duration = _data.value.tracks.firstOrNull { it.id == trackId }?.durationMs ?: 0L
        val clear = targetMs <= 0L ||
            ResumeLogic.shouldClearOnSave(targetMs, duration, ended = false)
        if (clear) clearResumeGuard() else armResumeGuard(trackId, targetMs)
        val saved = if (clear) 0L else targetMs
        _data.value = _data.value.copy(
            positions = if (clear) _data.value.positions - trackId
            else _data.value.positions + (trackId to targetMs),
            lastCurrentId = trackId,
            lastPositionMs = saved,
        )
        PlaybackStore.updateSavedPositions(_data.value.positions)
        val queueIds = _queue.value.map { it.id }
        launchWrite {
            try {
                if (clear) positionStore.delete(trackId) else positionStore.upsert(trackId, targetMs)
            } catch (t: Throwable) {
                android.util.Log.e("PulseAppViewModel", "seek target save failed", t)
            }
            repo.savePlaybackState(
                PlaybackStateData(
                    lastQueueIds = queueIds,
                    lastCurrentId = trackId,
                    lastPositionMs = saved,
                ),
            )
        }
    }

    /** Live volume only; [commitVolume] persists on slider release. */
    fun setVolume(v: Float) {
        _volume.value = v.coerceIn(0f, 1f)
        PlaybackStore.setVolume(_volume.value)
    }

    fun commitVolume() {
        val v = _volume.value
        if (v == _data.value.settings.defaultVolume) return
        _data.value = _data.value.copy(settings = _data.value.settings.copy(defaultVolume = v))
        flushLibrarySaveNow()
    }

    /** Live speed only; [commitSpeed] persists on slider release / chip tap. */
    fun setSpeed(s: Float) {
        _speed.value = s.coerceIn(0.5f, 2.0f)
        PlaybackStore.setSpeed(_speed.value)
    }

    fun commitSpeed() {
        val s = _speed.value
        if (s == _data.value.settings.defaultPlaybackSpeed) return
        _data.value = _data.value.copy(
            settings = _data.value.settings.copy(defaultPlaybackSpeed = s),
        )
        flushLibrarySaveNow()
    }

    /** Write library.json now (serialized), skipping the 800ms debounce loss window. */
    private fun flushLibrarySaveNow() {
        saveJob?.cancel()
        saveGeneration++
        val snapshotData = _data.value
        launchWrite { repo.save(snapshotData) }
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

    /** Any saved resume positions exist (drives the OFF-mode confirm). */
    fun hasSavedPositions(): Boolean = _data.value.positions.isNotEmpty()

    /** Delete every saved resume position (OFF-mode confirm: yes). */
    fun clearSavedPositions() {
        _data.value = _data.value.copy(positions = emptyMap(), lastPositionMs = 0L)
        PlaybackStore.updateSavedPositions(emptyMap())
        launchWrite {
            try {
                positionStore.clearAll()
            } catch (t: Throwable) {
                android.util.Log.e("PulseAppViewModel", "clear positions failed", t)
            }
        }
    }

    fun updateSettings(transform: (Settings) -> Settings) {
        updateData { d -> d.copy(settings = transform(d.settings)) }
        val s = _data.value.settings
        PlaybackStore.updateSkipPrefs(s.skipForwardSeconds, s.skipBackwardSeconds)
        PlaybackStore.updatePositionModePref(dev.pulse.kmp.data.ResumeLogic.PositionMode.fromStored(s.playbackPositionMode, s.resumePlaybackOnTrackTap))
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
            id = "p_${now}_" + java.util.UUID.randomUUID().toString().take(8),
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
        updateData { d ->
            val deleted = d.playlists.firstOrNull { it.id == id }
            d.copy(
                playlists = d.playlists.filter { it.id != id },
                // Auto folder playlists stay deleted across rescans.
                deletedFolderPaths = if (deleted != null && deleted.folderPath.isNotBlank() &&
                    deleted.folderPath !in d.deletedFolderPaths
                ) {
                    d.deletedFolderPaths + deleted.folderPath
                } else {
                    d.deletedFolderPaths
                },
            )
        }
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
        updateData { d -> ResumeLogic.removeFromPlaylist(d, playlistId, trackId, System.currentTimeMillis()) }
    }

    fun removeTrackFromLibrary(trackId: String) {
        launchWrite {
            try { positionStore.delete(trackId) } catch (t: Throwable) { /* best effort */ }
        }
        updateData { d -> ResumeLogic.removeFromLibrary(d, trackId, System.currentTimeMillis()) }
        val oldQueue = _queue.value
        if (oldQueue.any { it.id == trackId }) {
            handleQueueAfterRemoval(oldQueue, oldQueue.filter { it.id != trackId })
        } else if (_selectedTrack.value?.id == trackId) {
            _selectedTrack.value = null
        }
    }

    /**
     * Queue after tracks left it (delete / cleanup / scan), docs/DECISIONS.md
     * (ap): a non-current removal syncs incrementally and playback is never
     * touched; removing the current track advances to its successor (or
     * predecessor at the end) at that track's saved position, keeping the
     * play/pause state, instead of stopping with an empty queue.
     */
    private fun handleQueueAfterRemoval(oldQueue: List<Track>, nextQueue: List<Track>) {
        refreshSnapshot()
        val currentId = _snapshot.value.currentId
        val removedIds = oldQueue.map { it.id }.toSet() - nextQueue.map { it.id }.toSet()
        _queue.value = nextQueue
        if (currentId.isBlank() || currentId !in removedIds) {
            PlaybackStore.syncQueue(nextQueue.map { it.toQueueItem() })
            refreshSelectedTrack(nextQueue)
            return
        }
        val oldIndex = oldQueue.indexOfFirst { it.id == currentId }
        val successor = oldQueue.drop(oldIndex + 1).firstOrNull { it.id !in removedIds }
            ?: oldQueue.take(oldIndex).lastOrNull { it.id !in removedIds }
        if (successor == null) {
            _selectedTrack.value = null
            PlaybackStore.stopPlayback()
            return
        }
        val freshSuccessor = nextQueue.first { it.id == successor.id }
        _selectedTrack.value = freshSuccessor
        val start = resumePositionMs(freshSuccessor)
        armResumeGuard(freshSuccessor.id, start)
        PlaybackStore.setQueue(
            nextQueue.map { it.toQueueItem() },
            nextQueue.indexOfFirst { it.id == freshSuccessor.id },
            start,
            // isPlaying is false while buffering/erroring; play intent counts.
            autoplay = _snapshot.value.playing || PlaybackStore.playWhenReady(),
            suppressPrompt = true,
        )
    }

    /** Selected track follows renames/metadata refreshes; gone means cleared. */
    private fun refreshSelectedTrack(tracks: List<Track>) {
        val selected = _selectedTrack.value ?: return
        _selectedTrack.value = tracks.firstOrNull { it.id == selected.id }
    }

    /** Push settings into flows + player immediately (reset/clear must not wait for restart). */
    private fun applySettingsToPlayer(settings: Settings) {
        _volume.value = settings.defaultVolume.coerceIn(0f, 1f)
        _speed.value = settings.defaultPlaybackSpeed.coerceIn(0.5f, 2.0f)
        PlaybackStore.updateRepeatModePref(settings.repeatMode)
        PlaybackStore.updateShufflePref(settings.shuffleEnabled)
        PlaybackStore.updateSkipPrefs(settings.skipForwardSeconds, settings.skipBackwardSeconds)
        PlaybackStore.updatePositionModePref(dev.pulse.kmp.data.ResumeLogic.PositionMode.fromStored(settings.playbackPositionMode, settings.resumePlaybackOnTrackTap))
        PlaybackStore.setVolume(_volume.value)
        PlaybackStore.setSpeed(_speed.value)
    }

    private fun clearSleepMirrors() {
        _sleepDeadline.value = 0L
        _sleepEndOfTrack.value = false
    }

    fun clearLibrary() {
        PlaybackStore.stopPlayback()
        clearSleepMirrors()
        clearResumeGuard()
        lastSnapshotTrackId = ""
        _queue.value = emptyList()
        _selectedTrack.value = null
        saveJob?.cancel()
        saveGeneration++
        writeGeneration++
        val cleared = _data.value.copy(
            tracks = emptyList(),
            playlists = emptyList(),
            positions = emptyMap(),
            lastQueueIds = emptyList(),
            lastCurrentId = "",
            lastPositionMs = 0L,
            deletedFolderPaths = emptyList(),
        )
        _data.value = cleared
        persistClearSynchronously(cleared)
    }

    /**
     * Explicit clear writes synchronously (not viewModelScope): an immediate
     * exit must not resurrect cleared data. Queued older writes are voided
     * by the writeGeneration bump; onCleared re-runs this if interrupted.
     */
    private fun persistClearSynchronously(cleared: LibraryData) {
        pendingClearData = cleared
        try {
            repo.unblockForExplicitClear()
            positionStore.clearAll()
            repo.clearPlaybackState()
            repo.save(cleared)
            pendingClearData = null
        } catch (t: Throwable) {
            android.util.Log.e("PulseAppViewModel", "synchronous clear failed", t)
        }
    }

    fun clearAllData() {
        PlaybackStore.stopPlayback()
        clearSleepMirrors()
        clearResumeGuard()
        lastSnapshotTrackId = ""
        _queue.value = emptyList()
        _selectedTrack.value = null
        saveJob?.cancel()
        saveGeneration++
        writeGeneration++
        _data.value = LibraryData()
        applySettingsToPlayer(_data.value.settings)
        persistClearSynchronously(LibraryData())
    }

    fun resetSettings() {
        updateData { d -> d.copy(settings = Settings(locale = d.settings.locale)) }
        applySettingsToPlayer(_data.value.settings)
    }

    // scanning

    /**
     * Auto-scan (docs/DECISIONS.md (g)/(bb)): single MediaStore query,
     * throttled; [force] bypasses. A successful scan is authoritative:
     * library rows under a mounted volume that the scan did not find —
     * and whose file is verifiably gone — are deleted with all their
     * references. Query failure, missing permission, an unmounted
     * volume, or a file that still exists (index rebuilding) never
     * deletes anything.
     */
    fun autoScan(force: Boolean = false) {
        if (_scanState.value is ScanState.Scanning) {
            // A rename/delete during the scan must not be lost; run once more
            // after this scan (bounded, so observer echoes cannot loop).
            if (force) pendingRescan = true
            return
        }
        if (!hasAudioPermission()) return
        val nowMs = System.currentTimeMillis()
        if (!force && nowMs - lastAutoScanAt < AUTO_SCAN_THROTTLE_MS) return
        lastAutoScanAt = nowMs
        _scanState.value = ScanState.Scanning(0)
        viewModelScope.launch {
            try {
                val ctx = getApplication<Application>()
                val base = _data.value
                val outcome = withContext(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    // Hint indexer so fresh files appear sooner. The query
                    // below never relies on the hint having landed: stale
                    // rows are filtered by existence, not by index state.
                    Scanner.kickMediaScan(
                        ctx,
                        listOf("/storage/emulated/0/Music", "/storage/emulated/0/Download"),
                    )
                    when (val result = Scanner.queryAllMediaStore(ctx, now)) {
                        is Scanner.ScanResult.Failure -> ProtectedScan(result, emptySet())
                        is Scanner.ScanResult.Success -> {
                            if (!hasAudioPermission()) {
                                ProtectedScan(
                                    Scanner.ScanResult.Failure("audio permission lost during scan"),
                                    emptySet(),
                                )
                            } else {
                                // Rows the scan missed but whose file still
                                // exists (index rebuilding, .nomedia, flag
                                // flip) are protected: authoritative
                                // deletion only takes verifiably-gone files.
                                val (protectedRows, deadUriIds) =
                                    protectedTracks(ctx, base.tracks, result)
                                ProtectedScan(
                                    result.copy(tracks = result.tracks + protectedRows),
                                    deadUriIds,
                                )
                            }
                        }
                    }
                }
                if (outcome.result is Scanner.ScanResult.Failure) {
                    // Failed query: library untouched, error visible.
                    android.util.Log.e("PulseAppViewModel", "scan failed: ${outcome.result.message}")
                    _scanState.value = ScanState.Failed(outcome.result.message)
                    finishScan()
                    return@launch
                }
                val success = outcome.result as Scanner.ScanResult.Success
                val found = success.tracks
                // Degraded (some rows unverifiable) or no mounted root
                // known: add/update only this pass.
                val authoritativeRoots =
                    if (success.degraded) emptyList() else success.authoritativeRoots
                val now = System.currentTimeMillis()
                // Merge against current data so edits made during the scan survive.
                val merged = if (_data.value.tracks === base.tracks &&
                    _data.value.playlists === base.playlists
                ) {
                    withContext(Dispatchers.Default) {
                        ScanMerge.merge(
                            base.tracks, base.playlists, found,
                            authoritativeRoots, now, base.deletedFolderPaths,
                        )
                    }
                } else {
                    mergeScanResult(base, found, authoritativeRoots, now)
                }
                // Data may have changed again during the Default-dispatcher merge;
                // re-merge against the newest copy in that case.
                val finalMerged = if (_data.value.tracks !== base.tracks ||
                    _data.value.playlists !== base.playlists
                ) {
                    mergeScanResult(base, found, authoritativeRoots, now)
                } else {
                    merged
                }
                // Rows kept only because the file exists, whose MediaStore
                // URI is definitively dead: drop the URI so playback uses
                // the path (ScanMerge would refill a blank from the old row).
                val mergedTracks = if (outcome.deadUriIds.isEmpty()) {
                    finalMerged.tracks
                } else {
                    finalMerged.tracks.map { track ->
                        if (track.id in outcome.deadUriIds) track.copy(contentUri = "") else track
                    }
                }
                val live = mergedTracks.map { it.id }.toSet()
                val byId = mergedTracks.associateBy { it.id }
                val oldQueue = _queue.value
                val nextQueue = oldQueue.mapNotNull { queued -> byId[queued.id] }
                // Full queue-item compare: a title-only change (rename) must
                // reach the player/notification too, not just path changes.
                val queueChanged = nextQueue.map { it.toQueueItem() } !=
                    oldQueue.map { it.toQueueItem() }
                val current = _data.value
                val pruned = ResumeLogic.pruneOrphans(current, live, finalMerged.idRemap)
                val libraryChanged = mergedTracks != current.tracks ||
                    finalMerged.playlists != current.playlists ||
                    finalMerged.deletedFolderPaths != current.deletedFolderPaths ||
                    pruned.positions != current.positions ||
                    pruned.lastQueueIds != current.lastQueueIds ||
                    pruned.lastCurrentId != current.lastCurrentId
                if (libraryChanged) {
                    updateData { d ->
                        // Re-prune against the newest copy: edits made
                        // during the merge keep their references.
                        val p = ResumeLogic.pruneOrphans(d, live, finalMerged.idRemap)
                        d.copy(
                            tracks = mergedTracks,
                            playlists = finalMerged.playlists,
                            positions = p.positions,
                            lastQueueIds = p.lastQueueIds,
                            lastCurrentId = p.lastCurrentId,
                            lastPositionMs = p.lastPositionMs,
                            deletedFolderPaths = finalMerged.deletedFolderPaths,
                        )
                    }
                    PlaybackStore.updateSavedPositions(_data.value.positions)
                    // SQLite orphans go too, including rows for tracks
                    // deleted before this version ever pruned them.
                    // Remapped duplicate positions move to the
                    // canonical id first, or the orphan cleanup would
                    // delete the only copy.
                    val remap = finalMerged.idRemap
                    launchWrite {
                        try {
                            for ((duplicateId, canonicalId) in remap) {
                                val kept = ResumeLogic.remapPositionValue(
                                    positionStore.get(duplicateId),
                                    positionStore.get(canonicalId),
                                )
                                if (kept != null) positionStore.upsert(canonicalId, kept)
                            }
                            positionStore.deleteOrphans(live)
                        } catch (t: Throwable) {
                            android.util.Log.e("PulseAppViewModel", "position orphan cleanup failed", t)
                        }
                    }
                }
                // A no-op scan (e.g. the observer echo after a delete) must
                // not recompose the list or touch the player: that was the
                // visible flash after deleting (docs/DECISIONS.md (ap)).
                if (queueChanged) {
                    if (nextQueue.size < oldQueue.size) {
                        handleQueueAfterRemoval(oldQueue, nextQueue)
                    } else {
                        _queue.value = nextQueue
                        PlaybackStore.syncQueue(nextQueue.map { it.toQueueItem() })
                        refreshSelectedTrack(nextQueue)
                    }
                } else {
                    refreshSelectedTrack(mergedTracks)
                }
                _scanState.value = ScanState.Done(mergedTracks.size)
                finishScan()
            } catch (t: Throwable) {
                _scanState.value = ScanState.Failed(t.message ?: "scan failed")
                finishScan()
            }
        }
    }

    /** Scan outcome plus ids whose contentUri is dead but file exists. */
    private data class ProtectedScan(
        val result: Scanner.ScanResult,
        val deadUriIds: Set<String>,
    )

    /**
     * Existing rows the scan did not report but that must survive it:
     * the file verifiably still exists / cannot be proven gone.
     * Returned as extra found rows so identity, favourite and position
     * carry over, plus ids whose contentUri is dead (cleared post-merge
     * so playback uses the path instead of a dead MediaStore row).
     */
    private fun protectedTracks(
        ctx: Application,
        existing: List<Track>,
        result: Scanner.ScanResult.Success,
    ): Pair<List<Track>, Set<String>> {
        if (result.degraded || result.authoritativeRoots.isEmpty()) {
            return emptyList<Track>() to emptySet()
        }
        val foundPaths = result.tracks.map { MediaPaths.canonicalize(it.path) }.toSet()
        val foundUris = result.tracks.mapNotNull { it.contentUri.takeIf { u -> u.isNotBlank() } }.toSet()
        val deadUriIds = mutableSetOf<String>()
        val protectedRows = existing.mapNotNull { old ->
            val path = MediaPaths.canonicalize(old.path)
            if (path in foundPaths) return@mapNotNull null
            if (old.contentUri.isNotBlank() && old.contentUri in foundUris) return@mapNotNull null
            val underMounted = result.authoritativeRoots.any { MediaPaths.isUnder(path, it) }
            if (!underMounted) return@mapNotNull null
            when (Scanner.reachability(ctx, old)) {
                Scanner.Reachability.GONE -> null
                Scanner.Reachability.REACHABLE -> {
                    // Reachable by path only, with a URI the scan no
                    // longer reports: verify the URI itself before
                    // trusting it for playback.
                    if (File(path).isFile && old.contentUri.isNotBlank() &&
                        Scanner.uriState(ctx, old.contentUri) == Scanner.Reachability.GONE
                    ) {
                        deadUriIds += old.id
                    }
                    old.copy(path = path)
                }
                Scanner.Reachability.UNKNOWN -> old
            }
        }
        return protectedRows to deadUriIds
    }

    /** Honour a scan requested mid-scan, at most a short bounded chain. */
    private fun finishScan() {
        if (!pendingRescan) {
            pendingRescanChain = 0
            return
        }
        pendingRescan = false
        if (++pendingRescanChain > MAX_PENDING_RESCAN_CHAIN) {
            pendingRescanChain = 0
            return
        }
        autoScan(force = true)
    }

    /**
     * Merge scan results into current data. Tracks the user removed while the
     * scan ran stay removed even though MediaStore still reports their files.
     */
    private fun mergeScanResult(
        base: LibraryData,
        found: List<Track>,
        authoritativeRoots: List<String>,
        now: Long,
    ): ScanMerge.Merged {
        val current = _data.value
        val currentIds = current.tracks.map { it.id }.toSet()
        val removedPaths = base.tracks
            .filter { it.id !in currentIds }
            .map { MediaPaths.canonicalize(it.path) }
            .toSet()
        val usable = if (removedPaths.isEmpty()) {
            found
        } else {
            found.filterNot { MediaPaths.canonicalize(it.path) in removedPaths }
        }
        return ScanMerge.merge(
            current.tracks, current.playlists, usable,
            authoritativeRoots, now, current.deletedFolderPaths,
        )
    }

    /** Manual rescan (Library status screen). Bypasses the throttle. */
    fun rescanLibrary() = autoScan(force = true)

    /**
     * Manual cleanup: remove rows whose file is verifiably gone (same
     * reachability rule as the rescan — a surviving MediaStore row no
     * longer counts as alive). Unknown stays.
     */
    fun cleanupMissing() {
        // Same guards as the rescan: without audio permission or with
        // a volume unmounted, "gone" proves nothing and deleting
        // would wipe rows for files that are still there.
        if (!hasAudioPermission()) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val tracks = _data.value.tracks
            val missingIds = withContext(Dispatchers.IO) {
                if (!hasAudioPermission()) {
                    emptySet()
                } else {
                    val gone = tracks
                        .filter { Scanner.reachability(ctx, it) == Scanner.Reachability.GONE }
                        .map { it.id }.toSet()
                    dev.pulse.kmp.data.LibraryNormalize.deletableMissing(
                        tracks, gone, Scanner.mountedRoots(ctx),
                    )
                }
            }
            val present = _data.value.tracks.filter { it.id in missingIds }
            if (present.isEmpty()) {
                showToast(t("cleanupDone", 0))
                return@launch
            }
            val ids = present.map { it.id }.toSet()
            val cleanupNow = System.currentTimeMillis()
            updateData { d ->
                val live = d.tracks.map { it.id }.toSet() - ids
                val p = ResumeLogic.pruneOrphans(d, live)
                d.copy(
                    tracks = d.tracks.filterNot { it.id in ids },
                    playlists = d.playlists.map { playlist ->
                        if (playlist.trackIds.any { it in ids }) {
                            playlist.copy(
                                trackIds = playlist.trackIds.filterNot { it in ids },
                                updatedAt = cleanupNow,
                            )
                        } else {
                            playlist
                        }
                    },
                    positions = p.positions,
                    lastQueueIds = p.lastQueueIds,
                    lastCurrentId = p.lastCurrentId,
                    lastPositionMs = p.lastPositionMs,
                )
            }
            PlaybackStore.updateSavedPositions(_data.value.positions)
            launchWrite {
                try {
                    positionStore.deleteOrphans(_data.value.tracks.map { it.id }.toSet())
                } catch (t: Throwable) {
                    android.util.Log.e("PulseAppViewModel", "position orphan cleanup failed", t)
                }
            }
            val oldQueue = _queue.value
            if (oldQueue.any { it.id in ids }) {
                handleQueueAfterRemoval(oldQueue, oldQueue.filterNot { it.id in ids })
            } else if (_selectedTrack.value?.id?.let { it in ids } == true) {
                _selectedTrack.value = null
            }
            showToast(t("cleanupDone", present.size))
        }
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
        // Already checking/showing a result: restarting only makes dialogs flash.
        when (_updateState.value) {
            UpdateState.Checking, is UpdateState.Available,
            is UpdateState.Downloading, is UpdateState.Downloaded -> return
            else -> {}
        }
        if (!interactive) {
            val prefs = getApplication<Application>()
                .getSharedPreferences("pulse_update_check", android.content.Context.MODE_PRIVATE)
            val lastAt = prefs.getLong("fullCheckedAt", 0L)
            if (lastAt > 0L && System.currentTimeMillis() - lastAt < 24 * 60 * 60 * 1000L) return
            prefs.edit().putLong("fullCheckedAt", System.currentTimeMillis()).apply()
        }
        updateJob?.cancel()
        val generation = ++updateGeneration
        updateJob = viewModelScope.launch(startupExceptionHandler) {
            if (interactive) _updateState.value = UpdateState.Checking
            val abis = Build.SUPPORTED_ABIS?.toList().orEmpty()
                .ifEmpty { listOf("arm64-v8a", "armeabi-v7a") }
            val lookup = Updater.lookup(abis)
            if (generation != updateGeneration) return@launch
            when (lookup) {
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
        val generation = ++updateGeneration
        updateJob = viewModelScope.launch(startupExceptionHandler) { downloadUpdate(info, generation) }
    }

    fun cancelUpdateDownload() {
        if (_updateState.value !is UpdateState.Downloading) return
        updateGeneration++
        updateJob?.cancel()
        _updateState.value = UpdateState.Idle
    }

    private suspend fun downloadUpdate(info: ReleaseInfo, generation: Int) {
        _updateState.value = UpdateState.Downloading(info, 0)
        val file = Updater.download(getApplication(), info) { pct ->
            if (generation != updateGeneration) return@download
            val current = _updateState.value
            if (current is UpdateState.Downloading && current.percent == pct) return@download
            _updateState.value = UpdateState.Downloading(info, pct)
        }
        if (generation != updateGeneration) return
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
        updateGeneration++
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

        /** Cap on chained pending rescans; observer echoes must not loop scans. */
        const val MAX_PENDING_RESCAN_CHAIN = 3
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
