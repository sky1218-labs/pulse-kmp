package dev.pulse.kmp.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.pulse.kmp.BuildConfig
import dev.pulse.kmp.data.Track
import dev.pulse.kmp.ui.AppViewModel

/**
 * Debug-only agent control surface, driven over adb:
 * `adb shell am broadcast -a dev.pulse.kmp.AGENT -p dev.pulse.kmp --es cmd state`
 *
 * Declared only in the debug manifest with the DUMP permission, so
 * release builds have no receiver and third-party apps cannot send
 * to it even in debug. Commands run through the same AppViewModel
 * APIs the UI uses; results return as ordered-broadcast resultData.
 */
class AgentControlReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val cmd = intent.getStringExtra("cmd")
        if (!BuildConfig.DEBUG) {
            reply(cmd, ok = false, AgentJson.obj("ok" to false, "error" to "not a debug build"))
            return
        }
        val extras = mutableMapOf<String, Any?>()
        intent.extras?.let { bundle ->
            for (key in bundle.keySet()) {
                @Suppress("DEPRECATION")
                extras[key] = bundle.get(key)
            }
        }
        when (val result = AgentCommandParser.parse(cmd, extras)) {
            is AgentCommandParser.Result.Failure ->
                reply(cmd, ok = false, AgentJson.obj("ok" to false, "error" to result.message))
            is AgentCommandParser.Result.Success -> execute(context, cmd, result.command)
        }
    }

    private fun execute(context: Context, cmd: String?, command: AgentCommand) {
        val viewModel = DebugControlSeam.viewModel
        if (command is AgentCommand.Help) {
            reply(
                cmd,
                ok = true,
                AgentJson.obj(
                    "ok" to true,
                    "commandCount" to AgentCommandParser.COMMAND_NAMES.size,
                    "commands" to AgentCommandParser.COMMAND_NAMES,
                ),
            )
            return
        }
        if (command is AgentCommand.Ping) {
            reply(
                cmd,
                ok = true,
                AgentJson.obj(
                    "ok" to true,
                    "running" to (viewModel != null),
                    "versionName" to BuildConfig.VERSION_NAME,
                    "screen" to DebugControlSeam.currentScreenName,
                ),
            )
            return
        }
        if (viewModel == null) {
            reply(cmd, ok = false, AgentJson.obj("ok" to false, "error" to "app not running"))
            return
        }
        if (command is AgentCommand.SeedFixtures || command is AgentCommand.ClearFixtures) {
            // Fixture I/O must not block the broadcast main thread.
            val pendingResult = goAsync()
            Thread {
                try {
                    val fileCount = if (command is AgentCommand.SeedFixtures) {
                        FixtureSeeder.seed(context)
                    } else {
                        FixtureSeeder.clear(context)
                    }
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        viewModel.rescanLibrary()
                    }
                    reply(
                        cmd,
                        ok = true,
                        AgentJson.obj("ok" to true, "accepted" to true, "fileCount" to fileCount),
                        pendingResult,
                    )
                } catch (error: Throwable) {
                    Log.e(TAG, "agent fixture command failed: $cmd", error)
                    reply(
                        cmd,
                        ok = false,
                        AgentJson.obj("ok" to false, "error" to (error.message ?: error.javaClass.simpleName)),
                        pendingResult,
                    )
                }
            }.start()
            return
        }
        try {
            val json = dispatch(context, viewModel, command)
            reply(cmd, ok = true, json)
        } catch (error: AgentCommandException) {
            reply(cmd, ok = false, AgentJson.obj("ok" to false, "error" to error.message))
        } catch (error: Throwable) {
            Log.e(TAG, "agent command failed: $cmd", error)
            reply(
                cmd,
                ok = false,
                AgentJson.obj("ok" to false, "error" to (error.message ?: error.javaClass.simpleName)),
            )
        }
    }

    private fun dispatch(context: Context, viewModel: AppViewModel, command: AgentCommand): String {
        when (command) {
            is AgentCommand.Ping, is AgentCommand.Help -> Unit // handled in execute
            is AgentCommand.Navigate -> {
                val navigate = DebugControlSeam.onNavigateToScreen
                    ?: throw AgentCommandException("navigation not attached")
                if (navigate(command.screen)) {
                    // SideEffect confirms after recomposition; set now so
                    // this reply's state dump is not one screen behind.
                    DebugControlSeam.currentScreenName = command.screen
                } else {
                    throw AgentCommandException("unknown screen: ${command.screen}")
                }
            }
            is AgentCommand.Back -> {
                val back = DebugControlSeam.onNavigateBack
                    ?: throw AgentCommandException("navigation not attached")
                if (!back()) throw AgentCommandException("nothing to go back to")
            }
            is AgentCommand.Play -> if (!viewModel.snapshot.value.playWhenReady) viewModel.togglePlay()
            is AgentCommand.Pause -> if (viewModel.snapshot.value.playWhenReady) viewModel.togglePlay()
            is AgentCommand.Toggle -> viewModel.togglePlay()
            is AgentCommand.Next -> viewModel.next()
            is AgentCommand.Previous -> viewModel.previous()
            is AgentCommand.PlayTrack -> playTrack(viewModel, command)
            is AgentCommand.SeekTo -> viewModel.seekTo(command.positionMs)
            is AgentCommand.SeekBy -> viewModel.seekBy(command.deltaMs)
            is AgentCommand.SetRepeat -> setRepeat(viewModel, command.mode)
            is AgentCommand.SetShuffle ->
                if (viewModel.settings.value.shuffleEnabled != command.isEnabled) viewModel.toggleShuffle()
            is AgentCommand.SetSpeed -> {
                viewModel.setSpeed(command.speed)
                viewModel.commitSpeed()
            }
            is AgentCommand.SetVolume -> {
                viewModel.setVolume(command.volume)
                viewModel.commitVolume()
            }
            is AgentCommand.Queue -> return queueJson(viewModel)
            is AgentCommand.FavoriteToggle -> favoriteToggle(viewModel, command.id)
            is AgentCommand.Favorites -> return favoritesJson(viewModel)
            is AgentCommand.Playlists -> return playlistsJson(viewModel)
            is AgentCommand.PlaylistCreate -> {
                viewModel.createPlaylist(command.name)
                val created = viewModel.playlists.value.lastOrNull { it.name == command.name }
                    ?: throw AgentCommandException("playlist was not created")
                return AgentJson.obj("ok" to true, "playlistId" to created.id, "name" to created.name)
            }
            is AgentCommand.PlaylistAdd -> {
                val track = viewModel.tracks.value.firstOrNull { it.id == command.trackId }
                    ?: throw AgentCommandException("track not found: ${command.trackId}")
                requirePlaylist(viewModel, command.playlistId)
                viewModel.addToPlaylist(command.playlistId, track)
            }
            is AgentCommand.PlayNext ->
                viewModel.playNext(findTrack(viewModel, command.trackId, command.title))
            is AgentCommand.QueueAdd ->
                viewModel.addToQueue(findTrack(viewModel, command.trackId, command.title))
            is AgentCommand.PlaylistRename -> {
                requirePlaylist(viewModel, command.playlistId)
                viewModel.renamePlaylist(command.playlistId, command.name)
            }
            is AgentCommand.PlaylistDelete -> {
                requirePlaylist(viewModel, command.playlistId)
                viewModel.deletePlaylist(command.playlistId)
            }
            is AgentCommand.PlaylistRemove -> {
                requirePlaylist(viewModel, command.playlistId)
                viewModel.removeFromPlaylist(command.playlistId, command.trackId)
            }
            is AgentCommand.AnswerResume -> viewModel.answerResumePrompt(command.isJump)
            is AgentCommand.JumpQueue -> {
                val track = viewModel.queue.value.getOrNull(command.index)
                    ?: throw AgentCommandException("queue index out of range: ${command.index}")
                viewModel.jumpToQueueTrack(track)
            }
            is AgentCommand.SetSetting -> setSetting(viewModel, command)
            is AgentCommand.SleepTimer ->
                if (command.minutes == 0) viewModel.stopSleep()
                else viewModel.startSleepTimed(command.minutes * 60_000L)
            is AgentCommand.Scan -> {
                viewModel.rescanLibrary()
                return AgentJson.obj("ok" to true, "accepted" to true)
            }
            is AgentCommand.SeedFixtures, is AgentCommand.ClearFixtures ->
                return AgentJson.obj("ok" to true, "accepted" to true) // handled async in execute
            is AgentCommand.State -> Unit // falls through to state dump
            is AgentCommand.ResetState -> resetState(viewModel, command.scope)
        }
        return AgentStateDump.stateJson(viewModel, DebugControlSeam.currentScreenName)
    }

    private fun playTrack(viewModel: AppViewModel, command: AgentCommand.PlayTrack) {
        val tracks = viewModel.tracks.value
        val track = when {
            command.index != null -> tracks.getOrNull(command.index)
            command.id != null -> tracks.firstOrNull { it.id == command.id }
            else -> tracks.firstOrNull {
                it.displayTitle.equals(command.title, ignoreCase = true) ||
                    it.title.equals(command.title, ignoreCase = true)
            }
        } ?: throw AgentCommandException("track not found")
        viewModel.playTrack(track, tracks)
    }

    private fun findTrack(
        viewModel: AppViewModel,
        trackId: String?,
        title: String?,
    ): Track =
        viewModel.tracks.value.firstOrNull { track ->
            if (trackId != null) {
                track.id == trackId
            } else {
                track.displayTitle.equals(title, ignoreCase = true) ||
                    track.title.equals(title, ignoreCase = true)
            }
        } ?: throw AgentCommandException("track not found")

    private fun requirePlaylist(viewModel: AppViewModel, playlistId: String) {
        if (viewModel.playlists.value.none { it.id == playlistId }) {
            throw AgentCommandException("playlist not found: $playlistId")
        }
    }

    private fun setRepeat(viewModel: AppViewModel, mode: String) {
        // cycleRepeat is the only repeat entry point; at most two
        // cycles reach any target from any current mode.
        repeat(3) {
            if (viewModel.settings.value.repeatMode == mode) return
            viewModel.cycleRepeat()
        }
        if (viewModel.settings.value.repeatMode != mode) {
            throw AgentCommandException("repeat mode did not settle to $mode")
        }
    }

    private fun favoriteToggle(viewModel: AppViewModel, id: String?) {
        val trackId = id ?: viewModel.snapshot.value.currentId.takeIf { it.isNotEmpty() }
            ?: throw AgentCommandException("no current track")
        if (viewModel.tracks.value.none { it.id == trackId }) {
            throw AgentCommandException("track not found: $trackId")
        }
        viewModel.toggleFavorite(trackId)
    }

    private fun setSetting(viewModel: AppViewModel, command: AgentCommand.SetSetting) {
        when (command.key) {
            "skip_forward_seconds" ->
                viewModel.updateSettings { it.copy(skipForwardSeconds = command.value as Int) }
            "skip_backward_seconds" ->
                viewModel.updateSettings { it.copy(skipBackwardSeconds = command.value as Int) }
            "auto_resume" ->
                viewModel.updateSettings { it.copy(autoResume = command.value as Boolean) }
            "haptics" ->
                viewModel.updateSettings { it.copy(hapticsEnabled = command.value as Boolean) }
            "dark_mode" -> viewModel.updateSettings {
                it.copy(darkMode = (command.value as? Boolean))
            }
            "locale" ->
                viewModel.updateSettings { it.copy(locale = command.value as String) }
            "default_speed" ->
                viewModel.updateSettings { it.copy(defaultPlaybackSpeed = command.value as Float) }
            "default_volume" ->
                viewModel.updateSettings { it.copy(defaultVolume = command.value as Float) }
            "sleep_fade_out" ->
                viewModel.updateSettings { it.copy(sleepTimerFadeOutEnabled = command.value as Boolean) }
            "sleep_fade_seconds" ->
                viewModel.updateSettings { it.copy(sleepTimerFadeOutSeconds = command.value as Int) }
            // Stop-at-track-end is the sleep end-of-track mode, not a
            // persisted setting; drive it through the same ViewModel
            // entry points the sleep dialog uses.
            "stop_at_track_end" ->
                if (command.value as Boolean) viewModel.startSleepEndOfTrack() else viewModel.stopSleep()
            else -> throw AgentCommandException("unknown setting: ${command.key}")
        }
    }

    private fun resetState(viewModel: AppViewModel, scope: String) {
        when (scope) {
            "positions" -> viewModel.clearSavedPositions()
            "favorites" -> viewModel.tracks.value
                .filter { it.favorite }
                .forEach { viewModel.toggleFavorite(it.id) }
            else -> throw AgentCommandException("unknown scope: $scope")
        }
    }

    private fun queueJson(viewModel: AppViewModel): String {
        val queue = viewModel.queue.value
        val currentId = viewModel.snapshot.value.currentId
        return AgentJson.obj(
            "ok" to true,
            "queueSize" to queue.size,
            "queueIndex" to queue.indexOfFirst { it.id == currentId },
            "currentId" to currentId,
            "trackIds" to queue.take(MAX_LIST_ITEMS).map { it.id },
            "truncated" to (queue.size > MAX_LIST_ITEMS),
        )
    }

    private fun favoritesJson(viewModel: AppViewModel): String {
        val favorites = viewModel.tracks.value.filter { it.favorite }
        return AgentJson.obj(
            "ok" to true,
            "favoriteCount" to favorites.size,
            "trackIds" to favorites.take(MAX_LIST_ITEMS).map { it.id },
            "truncated" to (favorites.size > MAX_LIST_ITEMS),
        )
    }

    private fun playlistsJson(viewModel: AppViewModel): String {
        val playlists = viewModel.playlists.value
        return AgentJson.obj(
            "ok" to true,
            "playlistCount" to playlists.size,
            "playlists" to playlists.take(MAX_LIST_ITEMS).map { playlist ->
                AgentJson.Raw(
                    AgentJson.obj(
                        "id" to playlist.id,
                        "name" to playlist.name,
                        "trackCount" to playlist.trackIds.size,
                    ),
                )
            },
            "truncated" to (playlists.size > MAX_LIST_ITEMS),
        )
    }

    private fun reply(cmd: String?, ok: Boolean, json: String, pendingResult: PendingResult? = null) {
        val bounded = if (json.length <= MAX_RESULT_CHARS) json else AgentJson.obj(
            "ok" to false,
            "error" to "result too large",
        )
        Log.i(TAG, AgentJson.obj("cmd" to (cmd ?: ""), "ok" to ok, "result" to AgentJson.Raw(bounded)))
        if (pendingResult != null) {
            pendingResult.setResultCode(if (ok) RESULT_OK else RESULT_ERROR)
            pendingResult.setResultData(bounded)
            pendingResult.finish()
        } else {
            resultCode = if (ok) RESULT_OK else RESULT_ERROR
            resultData = bounded
        }
    }

    private class AgentCommandException(message: String) : Exception(message)

    private companion object {
        const val TAG = "PulseAgent"
        const val RESULT_OK = 1
        const val RESULT_ERROR = 2
        const val MAX_RESULT_CHARS = 8_000
        const val MAX_LIST_ITEMS = 100
    }
}
