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

    private val libraryRepository = LibraryRepository(app.filesDir)

    // SQLite is the position authority (DECISIONS (m)); JSON keeps session state only.
    private val positionStore = PositionStore.getInstance(app)

    /** Legacy JSON positions were migrated; JSON copies still need clearing once. */
    private var legacyJsonPositionsPresent = false

    private val _data = MutableStateFlow(
        libraryRepository.load().let { loaded ->
            val state = libraryRepository.loadPlaybackState()
            val withSession = if (state == null) {
                loaded
            } else {
                loaded.copy(
                    lastQueueIds = state.lastQueueIds,
                    lastCurrentId = state.lastCurrentId,
                    lastPositionMs = state.lastPositionMs,
                )
            }
            val databasePositions = try {
                val imported = positionStore.migratePositions(
                    ResumeLogic.mergePositions(state?.positions ?: emptyMap(), loaded.positions),
                )
                if (imported > 0) {
                    android.util.Log.i("PulseAppViewModel", "migrated $imported positions JSON->SQLite")
                }
                legacyJsonPositionsPresent =
                    loaded.positions.isNotEmpty() || (state?.positions?.isNotEmpty() == true)
                positionStore.getAll()
            } catch (error: Throwable) {
                android.util.Log.e("PulseAppViewModel", "position store init failed, using JSON copy", error)
                ResumeLogic.mergePositions(state?.positions ?: emptyMap(), loaded.positions)
            }
            withSession.copy(positions = databasePositions)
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

    /** Current track + play intent (not isPlaying: buffering must still show pause). */
    val currentPlaying: StateFlow<Pair<String, Boolean>> = _snapshot
        .map { it.currentId to it.playWhenReady }
        .distinctUntilChanged()
        .stateIn(
            viewModelScope, SharingStarted.Eagerly,
            _snapshot.value.let { it.currentId to it.playWhenReady },
        )

    /** Actually audible right now; drives equalizer/artwork animation only. */
    val isPlayingNow: StateFlow<Boolean> = _snapshot
        .map { it.isPlaying }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, _snapshot.value.isPlaying)

    /** Progress fraction only, so ticks recompose the bar leaf, not the whole pill. */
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
            } catch (error: Throwable) {
                android.util.Log.e("PulseAppViewModel", "serialized write failed", error)
            }
        }
    }

    /** Pending explicit clear, completed synchronously in onCleared if needed. */
    private var pendingClearData: LibraryData? = null
    private var lastPositionSaveAt = 0L

    // Last progress written; unchanged periodic saves skip all writes.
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
            } catch (error: Throwable) {
                android.util.Log.e("PulseAppViewModel", "startService playback failed", error)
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
                        controllerFuture = null // retry on next play
                    } catch (error: Throwable) {
                        android.util.Log.e("PulseAppViewModel", "MediaController connect failed", error)
                        controllerFuture = null
                    }
                },
                { it.run() },
            )
        } catch (error: Throwable) {
            android.util.Log.e("PulseAppViewModel", "MediaController connect failed", error)
            controllerFuture = null
        }
    }

    fun translate(key: String, vararg args: Any): String = Strings.translate(_data.value.settings.locale, key, *args)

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
    private val startupExceptionHandler = CoroutineExceptionHandler { _, error ->
        android.util.Log.e("PulseAppViewModel", "background startup work failed", error)
    }

    init {
        try {
            PlaybackStore.setAppContext(app)
            PlaybackStore.updateRepeatModePreference(_data.value.settings.repeatMode)
            PlaybackStore.updateShufflePreference(_data.value.settings.shuffleEnabled)
            PlaybackStore.updateSkipPreferences(
                _data.value.settings.skipForwardSeconds,
                _data.value.settings.skipBackwardSeconds,
            )
            PlaybackStore.updatePositionModePreference(positionMode())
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
        } catch (error: Throwable) {
            android.util.Log.e("PulseAppViewModel", "playback prefs init failed", error)
        }

        ensureController()

        // Auto-scan: DECISIONS (g).
        try {
            app.contentResolver.registerContentObserver(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                true,
                mediaObserver,
            )
        } catch (error: Throwable) {
            android.util.Log.e("PulseAppViewModel", "MediaStore observer registration failed", error)
        }

        // Event-driven save: DECISIONS (f).
        PlaybackStore.onStateChanged = {
            refreshSnapshot()
            persistPlaybackProgress()
        }

        // Outgoing-position saves from the service (DECISIONS (af)).
        PlaybackStore.onPersistOutgoingPosition = { trackId, positionMs, durationMs, hasEnded ->
            persistOutgoingFromService(trackId, positionMs, durationMs, hasEnded)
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
        // Explicit seek: persist the target directly so a pre-seek snapshot cannot overwrite it.
        PlaybackStore.onExplicitSeek = { trackId, targetMs ->
            persistSeekTarget(trackId, targetMs)
        }

        if (legacyJsonPositionsPresent) {
            // Erase JSON position copies so they cannot resurrect a SQLite position.
            legacyJsonPositionsPresent = false
            launchWrite {
                libraryRepository.save(_data.value)
                val d = _data.value
                libraryRepository.savePlaybackState(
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
                val foundIndex = restored.indexOfFirst { it.id == d.lastCurrentId }
                val startIndex = foundIndex.coerceAtLeast(0)
                // Current track gone: never apply its position to the first track.
                val startPositionMs = if (foundIndex >= 0) {
                    dev.pulse.kmp.data.ResumeLogic.restorePositionMs(
                        savedPositionMs = d.positions[d.lastCurrentId],
                        sessionPositionMs = d.lastPositionMs,
                        recordsPositions = dev.pulse.kmp.data.ResumeLogic.PositionMode.fromStored(
                            d.settings.playbackPositionMode, d.settings.resumePlaybackOnTrackTap,
                        ).recordsPositions,
                    )
                } else {
                    0L
                }
                if (restored.isNotEmpty()) {
                    val snap = PlaybackStore.snapshot()
                    if (!ResumeLogic.sessionRestoreNeedsQueue(
                            snap.isPlayerBound, snap.currentId, restored.map { it.id },
                        )
                    ) {
                        // UI recreated mid-playback: sync state only, never rebuild the live queue.
                        _queue.value = restored
                        _selectedTrack.value =
                            restored.firstOrNull { it.id == snap.currentId }
                                ?: restored.getOrNull(startIndex)
                        _snapshot.value = snap
                    } else {
                        _queue.value = restored
                        _selectedTrack.value = restored.getOrNull(startIndex)
                        if (foundIndex >= 0) armResumeGuard(d.lastCurrentId, startPositionMs)
                        PlaybackStore.setQueue(
                            restored.map { it.toQueueItem() },
                            startIndex,
                            startPositionMs,
                            autoplay = d.settings.autoResume,
                            suppressPrompt = true,
                        )
                        PlaybackStore.setVolume(_volume.value)
                        PlaybackStore.setSpeed(_speed.value)
                    }
                }
            }
        } catch (error: Throwable) {
            android.util.Log.e("PulseAppViewModel", "session restore failed, starting empty", error)
            _queue.value = emptyList()
        }

        viewModelScope.launch(startupExceptionHandler) {
            while (true) {
                try {
                    refreshSnapshot()
                    persistPlaybackProgress()
                } catch (error: Throwable) {
                    android.util.Log.e("PulseAppViewModel", "snapshot loop tick failed", error)
                }
                // Background: slow tick only (DECISIONS (u)).
                delay(
                    when {
                        !uiForeground -> BACKGROUND_TICK_MS
                        _snapshot.value.isPlaying -> FOREGROUND_PLAYING_TICK_MS
                        else -> FOREGROUND_IDLE_TICK_MS
                    },
                )
            }
        }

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
                libraryRepository.clearPlaybackState()
                libraryRepository.save(cleared)
            } catch (error: Throwable) {
                android.util.Log.e("PulseAppViewModel", "pending clear flush failed", error)
            }
        }
        // Final progress + pending debounced library save, synchronously.
        saveJob?.cancel()
        saveGeneration++
        try { persistPlaybackProgress(force = true, sync = true) } catch (error: Throwable) {
            android.util.Log.e("PulseAppViewModel", "final progress flush failed", error)
        }
        try { libraryRepository.save(_data.value) } catch (error: Throwable) {
            android.util.Log.e("PulseAppViewModel", "final library flush failed", error)
        }
        writeDispatcher.close()
        try {
            controllerFuture?.let { MediaController.releaseFuture(it) }
        } catch (error: Throwable) {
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
        } catch (error: Throwable) {
            // Teardown must not crash.
        }
        super.onCleared()
    }

    private fun refreshSnapshot() {
        val snap = PlaybackStore.snapshot()
        _snapshot.value = snap
        // Track changed: near-zero reports must not erase the resume point (DECISIONS (af)).
        if (snap.isPlayerBound && snap.currentId.isNotBlank() && snap.currentId != lastSnapshotTrackId) {
            lastSnapshotTrackId = snap.currentId
            _data.value.positions[snap.currentId]?.let { saved ->
                if (snap.positionMs < saved) armResumeGuard(snap.currentId, saved)
            }
        }
        // Sleep state lives in PlaybackStore; mirrors follow it (fired/cancelled/stopped).
        if (_sleepDeadline.value != PlaybackStore.sleepDeadlineMs) {
            _sleepDeadline.value = PlaybackStore.sleepDeadlineMs
        }
        if (_sleepEndOfTrack.value != PlaybackStore.isStopAtTrackEndEnabled) {
            _sleepEndOfTrack.value = PlaybackStore.isStopAtTrackEndEnabled
        }
    }

    /** Persist progress (DECISIONS (f)); unbound/guard-blocked reports never overwrite a saved position. */
    private fun persistPlaybackProgress(force: Boolean = false, sync: Boolean = false) {
        val snap = _snapshot.value
        if (!ResumeLogic.mayPersist(snap.isPlayerBound, snap.currentId)) return
        if (!positionMode().recordsPositions) {
            // Recording off: keep the session fresh but store no position.
            val nowOff = System.currentTimeMillis()
            if (!force && nowOff - lastPositionSaveAt < POSITION_SAVE_THROTTLE_MS) return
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
                libraryRepository.savePlaybackState(stateOff)
            } else {
                launchWrite { libraryRepository.savePlaybackState(stateOff, shouldFsync = force) }
            }
            return
        }
        if (ResumeLogic.guardBlocksSave(guardTrackId, guardPositionMs, snap.currentId, snap.positionMs, snap.hasEnded)) return
        if (ResumeLogic.guardSatisfied(guardPositionMs, snap.positionMs) && guardTrackId == snap.currentId) {
            guardTrackId = null
            guardPositionMs = 0L
        }
        val nowMs = System.currentTimeMillis()
        if (!force && nowMs - lastPositionSaveAt < POSITION_SAVE_THROTTLE_MS) return
        lastPositionSaveAt = nowMs
        val queueIds = currentQueueIds()
        val clear = ResumeLogic.shouldClearOnSave(snap.positionMs, snap.durationMs, snap.hasEnded)
        // A zero report must never overwrite a saved resume point.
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
        // Unchanged tick: skip write/upsert/copy; teardown sync always writes (DECISIONS (af)).
        if (!sync && !sessionChanged && !positionChanged) return
        lastPersistedSession = state
        lastPersistedTrackId = snap.currentId
        lastPersistedPositionMs = savedPosition
        // Sync in-memory copy only on change, without a full library.json write.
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
                } catch (error: Throwable) {
                    android.util.Log.e("PulseAppViewModel", "position upsert failed", error)
                }
            }
            // Periodic writes skip fsync; forced/teardown writes keep it.
            libraryRepository.savePlaybackState(state, shouldFsync = force || sync)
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
        if (!ResumeLogic.mayPersist(snap.isPlayerBound, snap.currentId)) return
        persistPlaybackProgress(force = true)
    }

    /** Service-reported outgoing save (DECISIONS (af)); writes only the per-track position. */
    private fun persistOutgoingFromService(trackId: String, positionMs: Long, durationMs: Long, hasEnded: Boolean) {
        if (!positionMode().recordsPositions) return
        if (ResumeLogic.guardBlocksSave(guardTrackId, guardPositionMs, trackId, positionMs, hasEnded)) return
        val action = ResumeLogic.outgoingAction(positionMs, durationMs, hasEnded)
        if (action == ResumeLogic.OutgoingAction.SKIP) return
        val clear = action == ResumeLogic.OutgoingAction.CLEAR
        // Already persisted at this position: skip the write.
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
            } catch (error: Throwable) {
                android.util.Log.e("PulseAppViewModel", "outgoing position save failed", error)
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
            delay(LIBRARY_SAVE_DEBOUNCE_MS)
            val snapshotData = _data.value
            withContext(writeDispatcher) {
                // A newer update (or teardown flush) supersedes this snapshot.
                if (generation == saveGeneration) libraryRepository.save(snapshotData)
            }
        }
    }

    fun showToast(message: String) {
        val generation = ++toastGeneration
        _toast.value = message
        viewModelScope.launch {
            delay(TOAST_DURATION_MS)
            if (generation == toastGeneration) _toast.value = null
        }
    }

    private fun Track.toQueueItem() = QueueItemData(
        id = id, uri = playableUri, title = displayTitle, artist = artist, album = album, durationMs = durationMs,
    )

    fun playTrack(track: Track, queueTracks: List<Track>) {
        // Snapshot still points at outgoing track; save it before switching.
        if (_snapshot.value.currentId.isNotBlank() && _snapshot.value.currentId != track.id) {
            persistOutgoingPosition()
        }
        val list = if (queueTracks.any { it.id == track.id }) queueTracks else listOf(track) + queueTracks
        val trackIndex = list.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        _queue.value = list
        _selectedTrack.value = track
        ensureController()
        val ids = list.map { it.id }
        // Already-loaded track: keep playing; never seek to 0 on tap.
        if (track.id == _snapshot.value.currentId && PlaybackStore.queueReadyForSeek(ids)) {
            if (!_snapshot.value.playWhenReady) {
                _snapshot.value = _snapshot.value.copy(isPlaying = true, playWhenReady = true)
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
            PlaybackStore.seekToIndex(trackIndex, start, autoplay = true)
        } else {
            PlaybackStore.setQueue(list.map { it.toQueueItem() }, trackIndex, start, autoplay = true)
        }
        PlaybackStore.setVolume(_volume.value)
        PlaybackStore.setSpeed(_speed.value)
    }

    /** Saved position used as-is; only near-end restarts. */
    private fun resumePositionMs(track: Track): Long =
        ResumeLogic.resolveResume(
            savedPositionMs = _data.value.positions[track.id],
            durationMs = track.durationMs,
            resumeEnabled = positionMode().recordsPositions,
        )

    fun jumpToQueueTrack(track: Track) {
        val queueTracks = _queue.value
        if (queueTracks.any { it.id == track.id }) playTrack(track, queueTracks)
        else playTrack(track, queueTracks + track)
    }

    fun togglePlay() {
        // Play intent, not isPlaying: while buffering or focus-ducked
        // isPlaying is false but the user means pause.
        val hasPlayIntent = _snapshot.value.playWhenReady
        _snapshot.value = _snapshot.value.copy(isPlaying = !hasPlayIntent, playWhenReady = !hasPlayIntent)
        if (hasPlayIntent) {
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
    fun seekTo(positionMs: Long) {
        // onExplicitSeek arms the guard + persists the target.
        PlaybackStore.seekTo(positionMs)
    }

    fun seekBy(deltaMs: Long) {
        PlaybackStore.seekBy(deltaMs)
    }

    /** Persist an explicit seek target now; guard armed to it until playback passes it. */
    private fun persistSeekTarget(trackId: String, targetMs: Long) {
        if (!positionMode().recordsPositions) return
        val duration = _data.value.tracks.firstOrNull { it.id == trackId }?.durationMs ?: 0L
        val clear = targetMs <= 0L ||
            ResumeLogic.shouldClearOnSave(targetMs, duration, hasEnded = false)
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
            } catch (error: Throwable) {
                android.util.Log.e("PulseAppViewModel", "seek target save failed", error)
            }
            libraryRepository.savePlaybackState(
                PlaybackStateData(
                    lastQueueIds = queueIds,
                    lastCurrentId = trackId,
                    lastPositionMs = saved,
                ),
            )
        }
    }

    /** Live volume only; [commitVolume] persists on slider release. */
    fun setVolume(volume: Float) {
        _volume.value = volume.coerceIn(0f, 1f)
        PlaybackStore.setVolume(_volume.value)
    }

    fun commitVolume() {
        val volume = _volume.value
        if (volume == _data.value.settings.defaultVolume) return
        _data.value = _data.value.copy(settings = _data.value.settings.copy(defaultVolume = volume))
        flushLibrarySaveNow()
    }

    /** Live speed only; [commitSpeed] persists on slider release / chip tap. */
    fun setSpeed(speed: Float) {
        _speed.value = speed.coerceIn(0.5f, 2.0f)
        PlaybackStore.setSpeed(_speed.value)
    }

    fun commitSpeed() {
        val speed = _speed.value
        if (speed == _data.value.settings.defaultPlaybackSpeed) return
        _data.value = _data.value.copy(
            settings = _data.value.settings.copy(defaultPlaybackSpeed = speed),
        )
        flushLibrarySaveNow()
    }

    /** Write library.json now (serialized), skipping the 800ms debounce loss window. */
    private fun flushLibrarySaveNow() {
        saveJob?.cancel()
        saveGeneration++
        val snapshotData = _data.value
        launchWrite { libraryRepository.save(snapshotData) }
    }

    fun cycleRepeat() {
        val next = when (_data.value.settings.repeatMode) {
            "all" -> "one"
            "one" -> "off"
            else -> "all"
        }
        updateSettings { it.copy(repeatMode = next) }
        PlaybackStore.updateRepeatModePreference(next)
    }

    fun toggleShuffle() {
        val next = !_data.value.settings.shuffleEnabled
        updateSettings { it.copy(shuffleEnabled = next) }
        PlaybackStore.updateShufflePreference(next)
    }

    fun playNext(track: Track) {
        val current = currentTrack
        if (current == null || _queue.value.isEmpty()) {
            playTrack(track, listOf(track))
            return
        }
        val without = _queue.value.filter { it.id != track.id }
        val currentIndex = without.indexOfFirst { it.id == current.id }
        val next = without.toMutableList().apply { add(currentIndex + 1, track) }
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

    fun startSleepTimed(durationMs: Long) {
        val settings = _data.value.settings
        val deadlineMs = System.currentTimeMillis() + durationMs
        PlaybackStore.setStopAtTrackEndEnabled(false)
        _sleepEndOfTrack.value = false
        PlaybackStore.setSleepTimer(deadlineMs, if (settings.sleepTimerFadeOutEnabled) settings.sleepTimerFadeOutSeconds else 0)
        _sleepDeadline.value = deadlineMs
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

    /** Any saved resume positions exist (drives the OFF-mode confirm). */
    fun hasSavedPositions(): Boolean = _data.value.positions.isNotEmpty()

    /** Delete every saved resume position (OFF-mode confirm: yes). */
    fun clearSavedPositions() {
        _data.value = _data.value.copy(positions = emptyMap(), lastPositionMs = 0L)
        PlaybackStore.updateSavedPositions(emptyMap())
        launchWrite {
            try {
                positionStore.clearAll()
            } catch (error: Throwable) {
                android.util.Log.e("PulseAppViewModel", "clear positions failed", error)
            }
        }
    }

    fun updateSettings(transform: (Settings) -> Settings) {
        updateData { d -> d.copy(settings = transform(d.settings)) }
        val s = _data.value.settings
        PlaybackStore.updateSkipPreferences(s.skipForwardSeconds, s.skipBackwardSeconds)
        PlaybackStore.updatePositionModePreference(dev.pulse.kmp.data.ResumeLogic.PositionMode.fromStored(s.playbackPositionMode, s.resumePlaybackOnTrackTap))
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
        val nowMs = System.currentTimeMillis()
        val playlist = Playlist(
            id = "p_${nowMs}_" + java.util.UUID.randomUUID().toString().take(8),
            name = name.ifBlank { "Playlist" },
            createdAt = nowMs,
            updatedAt = nowMs,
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
            try { positionStore.delete(trackId) } catch (error: Throwable) { /* best effort */ }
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
     * Queue after removals (DECISIONS (ap)): non-current removals never touch
     * playback; removing the current track advances to its successor.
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
            autoplay = _snapshot.value.isPlaying || PlaybackStore.playWhenReady(),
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
        PlaybackStore.updateRepeatModePreference(settings.repeatMode)
        PlaybackStore.updateShufflePreference(settings.shuffleEnabled)
        PlaybackStore.updateSkipPreferences(settings.skipForwardSeconds, settings.skipBackwardSeconds)
        PlaybackStore.updatePositionModePreference(dev.pulse.kmp.data.ResumeLogic.PositionMode.fromStored(settings.playbackPositionMode, settings.resumePlaybackOnTrackTap))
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

    /** Explicit clear writes synchronously so an immediate exit cannot resurrect data. */
    private fun persistClearSynchronously(cleared: LibraryData) {
        pendingClearData = cleared
        try {
            libraryRepository.unblockForExplicitClear()
            positionStore.clearAll()
            libraryRepository.clearPlaybackState()
            libraryRepository.save(cleared)
            pendingClearData = null
        } catch (error: Throwable) {
            android.util.Log.e("PulseAppViewModel", "synchronous clear failed", error)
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

    /**
     * Auto-scan (DECISIONS (g)/(bb)): a successful scan is authoritative, but
     * query failure, missing permission, an unmounted volume, or a file that
     * still exists never deletes anything.
     */
    fun autoScan(force: Boolean = false) {
        if (_scanState.value is ScanState.Scanning) {
            // A change during the scan must not be lost; rerun once (bounded).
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
                val context = getApplication<Application>()
                val base = _data.value
                val outcome = withContext(Dispatchers.IO) {
                    val nowMs = System.currentTimeMillis()
                    // Hint the indexer; the query never relies on it having landed.
                    Scanner.requestMediaScan(
                        context,
                        listOf("/storage/emulated/0/Music", "/storage/emulated/0/Download"),
                    )
                    when (val result = Scanner.queryAllMediaStore(context, nowMs)) {
                        is Scanner.ScanResult.Failure -> ProtectedScan(result, emptySet())
                        is Scanner.ScanResult.Success -> {
                            if (!hasAudioPermission()) {
                                ProtectedScan(
                                    Scanner.ScanResult.Failure("audio permission lost during scan"),
                                    emptySet(),
                                )
                            } else {
                                // Rows whose file still exists are protected from deletion.
                                val (protectedRows, deadUriIds) =
                                    protectedTracks(context, base.tracks, result)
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
                // Degraded scan or no mounted root: add/update only.
                val authoritativeRoots =
                    if (success.isDegraded) emptyList() else success.authoritativeRoots
                val nowMs = System.currentTimeMillis()
                // Merge against current data so edits made during the scan survive.
                val merged = if (_data.value.tracks === base.tracks &&
                    _data.value.playlists === base.playlists
                ) {
                    withContext(Dispatchers.Default) {
                        ScanMerge.merge(
                            base.tracks, base.playlists, found,
                            authoritativeRoots, nowMs, base.deletedFolderPaths,
                        )
                    }
                } else {
                    mergeScanResult(base, found, authoritativeRoots, nowMs)
                }
                // Data may have changed again during the Default-dispatcher merge;
                // re-merge against the newest copy in that case.
                val finalMerged = if (_data.value.tracks !== base.tracks ||
                    _data.value.playlists !== base.playlists
                ) {
                    mergeScanResult(base, found, authoritativeRoots, nowMs)
                } else {
                    merged
                }
                // Dead MediaStore URI but file exists: drop the URI, play by path.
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
                // Full queue-item compare so renames reach the player/notification.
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
                        // Re-prune against the newest copy to keep mid-merge edits.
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
                    // Prune SQLite orphans; remapped positions move to the canonical id first.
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
                        } catch (error: Throwable) {
                            android.util.Log.e("PulseAppViewModel", "position orphan cleanup failed", error)
                        }
                    }
                }
                // A no-op scan must not recompose or touch the player (DECISIONS (ap)).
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
            } catch (error: Throwable) {
                _scanState.value = ScanState.Failed(error.message ?: "scan failed")
                finishScan()
            }
        }
    }

    /** Scan outcome plus ids whose contentUri is dead but file exists. */
    private data class ProtectedScan(
        val result: Scanner.ScanResult,
        val deadUriIds: Set<String>,
    )

    /** Rows the scan missed but that must survive it, plus ids with a dead contentUri. */
    private fun protectedTracks(
        context: Application,
        existing: List<Track>,
        result: Scanner.ScanResult.Success,
    ): Pair<List<Track>, Set<String>> {
        if (result.isDegraded || result.authoritativeRoots.isEmpty()) {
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
            when (Scanner.reachability(context, old)) {
                Scanner.Reachability.GONE -> null
                Scanner.Reachability.REACHABLE -> {
                    // Verify a path-only row's URI before trusting it for playback.
                    if (File(path).isFile && old.contentUri.isNotBlank() &&
                        Scanner.reachabilityForUri(context, old.contentUri) == Scanner.Reachability.GONE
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

    /** Merge scan results; tracks removed mid-scan stay removed. */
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

    /** Manual cleanup: remove verifiably-gone rows only; unknown stays. */
    fun cleanupMissing() {
        // Same guards as the rescan: without permission/mounted volume, "gone" proves nothing.
        if (!hasAudioPermission()) return
        viewModelScope.launch {
            val context = getApplication<Application>()
            val tracks = _data.value.tracks
            val missingIds = withContext(Dispatchers.IO) {
                if (!hasAudioPermission()) {
                    emptySet()
                } else {
                    val gone = tracks
                        .filter { Scanner.reachability(context, it) == Scanner.Reachability.GONE }
                        .map { it.id }.toSet()
                    dev.pulse.kmp.data.LibraryNormalize.deletableMissing(
                        tracks, gone, Scanner.mountedRoots(context),
                    )
                }
            }
            val present = _data.value.tracks.filter { it.id in missingIds }
            if (present.isEmpty()) {
                showToast(translate("cleanupDone", 0))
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
                } catch (error: Throwable) {
                    android.util.Log.e("PulseAppViewModel", "position orphan cleanup failed", error)
                }
            }
            val oldQueue = _queue.value
            if (oldQueue.any { it.id in ids }) {
                handleQueueAfterRemoval(oldQueue, oldQueue.filterNot { it.id in ids })
            } else if (_selectedTrack.value?.id?.let { it in ids } == true) {
                _selectedTrack.value = null
            }
            showToast(translate("cleanupDone", present.size))
        }
    }

    /** Android 11+ needs MediaStore consent via [deleteConsent]; older/app-owned delete directly. */
    fun requestDeleteFile(track: Track) {
        viewModelScope.launch {
            val context = getApplication<Application>()
            var isConsentLaunched = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val uri = withContext(Dispatchers.IO) { findMediaStoreUri(context, track.path) }
                if (uri != null) {
                    val request = MediaStore.createDeleteRequest(context.contentResolver, listOf(uri))
                    _deleteConsent.value = request to track
                    isConsentLaunched = true
                }
            }
            if (!isConsentLaunched) {
                val isDeleted = withContext(Dispatchers.IO) {
                    try { File(track.path).delete() } catch (error: Throwable) { false }
                }
                if (isDeleted) {
                    removeTrackFromLibrary(track.id)
                    showToast(translate("fileDeleted"))
                } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                    showToast(translate("fileDeleteFailed"))
                } else {
                    showToast(translate("fileDeleteFailed"))
                }
            }
        }
    }

    fun onDeleteConsentResult(isGranted: Boolean) {
        val pending = _deleteConsent.value ?: return
        _deleteConsent.value = null
        if (isGranted) {
            removeTrackFromLibrary(pending.second.id)
            showToast(translate("fileDeleted"))
        } else {
            showToast(translate("fileDeleteFailed"))
        }
    }

    private fun findMediaStoreUri(context: Application, path: String): Uri? {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        return try {
            context.contentResolver.query(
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
        } catch (error: Throwable) {
            null
        }
    }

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
            if (lastAt > 0L && System.currentTimeMillis() - lastAt < UPDATE_CHECK_INTERVAL_MS) return
            prefs.edit().putLong("fullCheckedAt", System.currentTimeMillis()).apply()
        }
        updateJob?.cancel()
        val generation = ++updateGeneration
        updateJob = viewModelScope.launch(startupExceptionHandler) {
            if (interactive) _updateState.value = UpdateState.Checking
            val supportedAbis = Build.SUPPORTED_ABIS?.toList().orEmpty()
                .ifEmpty { listOf("arm64-v8a", "armeabi-v7a") }
            val lookup = Updater.lookup(supportedAbis)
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
                        _updateState.value = UpdateState.Failed(null, translate("updateCheckFailed"))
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
        val file = Updater.download(getApplication(), info) { percent ->
            if (generation != updateGeneration) return@download
            val current = _updateState.value
            if (current is UpdateState.Downloading && current.percent == percent) return@download
            _updateState.value = UpdateState.Downloading(info, percent)
        }
        if (generation != updateGeneration) return
        _updateState.value = if (file != null) {
            UpdateState.Downloaded(info, file)
        } else {
            UpdateState.Failed(info, translate("updateDownloadFailed"))
        }
    }

    /** The system installer intent for a downloaded update, or null. */
    fun updateInstallIntent(): Intent? {
        val state = _updateState.value as? UpdateState.Downloaded ?: return null
        val context = getApplication<Application>()
        return if (Updater.canInstall(context)) {
            Updater.installIntent(context, state.file)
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

    /** Ignore this version: no automatic prompt for it again; the next version prompts. */
    fun ignoreUpdateVersion(version: String) {
        UpdateChecker.dismiss(getApplication(), version)
        if (_updateHint.value == version) _updateHint.value = null
        resetUpdateState()
    }

    fun dismissUpdateHint() {
        val version = _updateHint.value ?: return
        UpdateChecker.dismiss(getApplication(), version)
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
        const val POSITION_SAVE_THROTTLE_MS = 5_000L
        const val LIBRARY_SAVE_DEBOUNCE_MS = 800L
        const val TOAST_DURATION_MS = 2_200L
        const val FOREGROUND_PLAYING_TICK_MS = 500L
        const val FOREGROUND_IDLE_TICK_MS = 2_000L
        const val UPDATE_CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L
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
