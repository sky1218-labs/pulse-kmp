package dev.pulse.kmp.agent

import dev.pulse.kmp.playback.PlaybackStore
import dev.pulse.kmp.ui.AppViewModel
import dev.pulse.kmp.ui.ScanState

/**
 * State snapshot for agent assertions. Playback fields come from
 * PlaybackStore directly so store/player divergence stays visible;
 * library fields come from the ViewModel flows the UI renders.
 */
object AgentStateDump {

    fun stateJson(viewModel: AppViewModel, screen: String): String {
        val snapshot = PlaybackStore.snapshot()
        val tracks = viewModel.tracks.value
        val queue = viewModel.queue.value
        val settings = viewModel.settings.value
        val currentTrack = tracks.firstOrNull { it.id == snapshot.currentId }
            ?: queue.firstOrNull { it.id == snapshot.currentId }
        return AgentJson.obj(
            "ok" to true,
            "screen" to screen,
            "trackCount" to tracks.size,
            "queueSize" to queue.size,
            "queueIndex" to queue.indexOfFirst { it.id == snapshot.currentId },
            "currentId" to snapshot.currentId,
            "currentTitle" to (currentTrack?.displayTitle ?: ""),
            "isPlaying" to snapshot.isPlaying,
            "playWhenReady" to snapshot.playWhenReady,
            "positionMs" to snapshot.positionMs,
            "durationMs" to snapshot.durationMs,
            "repeatMode" to settings.repeatMode,
            "shuffleEnabled" to settings.shuffleEnabled,
            "speed" to viewModel.speed.value,
            "volume" to viewModel.volume.value,
            "favoriteCount" to tracks.count { it.favorite },
            "hasResumePrompt" to (viewModel.resumePrompt.value != null),
            "queueTrackIds" to queue.take(MAX_QUEUE_TRACK_IDS).map { it.id },
            "settings" to AgentJson.Raw(
                AgentJson.obj(
                    "skipForwardSeconds" to settings.skipForwardSeconds,
                    "skipBackwardSeconds" to settings.skipBackwardSeconds,
                    "darkMode" to (settings.darkMode ?: "system"),
                    "locale" to settings.locale,
                    "autoResume" to settings.autoResume,
                    "hapticsEnabled" to settings.hapticsEnabled,
                    "defaultSpeed" to settings.defaultPlaybackSpeed,
                    "defaultVolume" to settings.defaultVolume,
                    "sleepFadeOutEnabled" to settings.sleepTimerFadeOutEnabled,
                    "sleepFadeOutSeconds" to settings.sleepTimerFadeOutSeconds,
                ),
            ),
            "playlistCount" to viewModel.playlists.value.size,
            "sleepDeadlineMs" to viewModel.sleepDeadline.value,
            "scanState" to scanStateName(viewModel.scanState.value),
            "error" to snapshot.error,
        )
    }

    private const val MAX_QUEUE_TRACK_IDS = 100

    fun scanStateName(scanState: ScanState): String = when (scanState) {
        is ScanState.Idle -> "idle"
        is ScanState.Scanning -> "scanning:${scanState.found}"
        is ScanState.Done -> "done:${scanState.total}"
        is ScanState.Failed -> "failed:${scanState.message}"
    }
}
