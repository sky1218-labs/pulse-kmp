package dev.pulse.kmp.agent

/** One validated agent command; the receiver only ever executes these. */
sealed interface AgentCommand {
    data object Ping : AgentCommand
    data object Help : AgentCommand
    data class Navigate(val screen: String) : AgentCommand
    data object Back : AgentCommand
    data object Play : AgentCommand
    data object Pause : AgentCommand
    data object Toggle : AgentCommand
    data object Next : AgentCommand
    data object Previous : AgentCommand
    data class PlayTrack(
        val index: Int? = null,
        val id: String? = null,
        val title: String? = null,
    ) : AgentCommand
    data class SeekTo(val positionMs: Long) : AgentCommand
    data class SeekBy(val deltaMs: Long) : AgentCommand
    data class SetRepeat(val mode: String) : AgentCommand
    data class SetShuffle(val isEnabled: Boolean) : AgentCommand
    data class SetSpeed(val speed: Float) : AgentCommand
    data class SetVolume(val volume: Float) : AgentCommand
    data object Queue : AgentCommand
    data class FavoriteToggle(val id: String?) : AgentCommand
    data object Favorites : AgentCommand
    data object Playlists : AgentCommand
    data class PlaylistCreate(val name: String) : AgentCommand
    data class PlaylistAdd(val playlistId: String, val trackId: String) : AgentCommand
    data class PlayNext(val trackId: String? = null, val title: String? = null) : AgentCommand
    data class QueueAdd(val trackId: String? = null, val title: String? = null) : AgentCommand
    data class PlaylistRename(val playlistId: String, val name: String) : AgentCommand
    data class PlaylistDelete(val playlistId: String) : AgentCommand
    data class PlaylistRemove(val playlistId: String, val trackId: String) : AgentCommand
    data class AnswerResume(val isJump: Boolean) : AgentCommand
    data class JumpQueue(val index: Int) : AgentCommand
    data class SetSetting(val key: String, val value: Any) : AgentCommand
    data class SleepTimer(val minutes: Int) : AgentCommand
    data object Scan : AgentCommand
    data object SeedFixtures : AgentCommand
    data object ClearFixtures : AgentCommand
    data object State : AgentCommand
    data class ResetState(val scope: String) : AgentCommand
}

/**
 * Pure validation for the debug agent surface: command and parameter
 * whitelists, type checks and clamps live here so they unit-test
 * without Android. Anything not listed is rejected, never forwarded.
 */
object AgentCommandParser {

    sealed interface Result {
        data class Success(val command: AgentCommand) : Result
        data class Failure(val message: String) : Result
    }

    val SCREENS = setOf("home", "player", "playlists", "favorites", "scanner", "settings")
    val REPEAT_MODES = setOf("off", "all", "one")
    val SETTING_KEYS = setOf(
        "skip_forward_seconds",
        "skip_backward_seconds",
        "stop_at_track_end",
        "auto_resume",
        "haptics",
        "dark_mode",
        "locale",
        "default_speed",
        "default_volume",
        "sleep_fade_out",
        "sleep_fade_seconds",
    )
    val LOCALES = setOf("zh-TW", "zh-CN", "en")
    val COMMAND_NAMES = listOf(
        "ping", "help", "nav", "back", "play", "pause", "toggle", "next", "prev",
        "play_track", "seek_to", "seek_by", "set_repeat", "set_shuffle",
        "set_speed", "set_volume", "queue", "favorite_toggle", "favorites",
        "playlists", "playlist_create", "playlist_add", "play_next", "queue_add",
        "playlist_rename", "playlist_delete", "playlist_remove", "answer_resume",
        "jump_queue", "set_setting", "sleep_timer", "scan", "seed_fixtures",
        "clear_fixtures", "state", "reset_state",
    )
    val RESET_SCOPES = setOf("positions", "favorites")

    const val MAX_SEEK_BY_MS = 3_600_000L
    const val MAX_SLEEP_MINUTES = 1_440
    const val MIN_SKIP_SECONDS = 1
    const val MAX_SKIP_SECONDS = 120
    const val MIN_SPEED = 0.5f
    const val MAX_SPEED = 2.0f
    const val MAX_SLEEP_FADE_SECONDS = 30

    fun parse(cmd: String?, extras: Map<String, Any?>): Result {
        if (cmd.isNullOrBlank()) return failure("missing cmd")
        return when (cmd) {
            "ping" -> success(AgentCommand.Ping)
            "help" -> success(AgentCommand.Help)
            "back" -> success(AgentCommand.Back)
            "play" -> success(AgentCommand.Play)
            "pause" -> success(AgentCommand.Pause)
            "toggle" -> success(AgentCommand.Toggle)
            "next" -> success(AgentCommand.Next)
            "prev" -> success(AgentCommand.Previous)
            "queue" -> success(AgentCommand.Queue)
            "favorites" -> success(AgentCommand.Favorites)
            "playlists" -> success(AgentCommand.Playlists)
            "scan" -> success(AgentCommand.Scan)
            "seed_fixtures" -> success(AgentCommand.SeedFixtures)
            "clear_fixtures" -> success(AgentCommand.ClearFixtures)
            "state" -> success(AgentCommand.State)
            "nav" -> parseNavigate(extras)
            "play_track" -> parsePlayTrack(extras)
            "seek_to" -> longExtra(extras, "position_ms")
                ?.let { success(AgentCommand.SeekTo(it.coerceAtLeast(0L))) }
                ?: failure("seek_to needs numeric position_ms")
            "seek_by" -> longExtra(extras, "delta_ms")
                ?.let { success(AgentCommand.SeekBy(it.coerceIn(-MAX_SEEK_BY_MS, MAX_SEEK_BY_MS))) }
                ?: failure("seek_by needs numeric delta_ms")
            "set_repeat" -> stringExtra(extras, "mode")
                ?.takeIf { it in REPEAT_MODES }
                ?.let { success(AgentCommand.SetRepeat(it)) }
                ?: failure("set_repeat mode must be one of $REPEAT_MODES")
            "set_shuffle" -> booleanExtra(extras, "enabled")
                ?.let { success(AgentCommand.SetShuffle(it)) }
                ?: failure("set_shuffle needs boolean enabled")
            "set_speed" -> floatExtra(extras, "speed")
                ?.let { success(AgentCommand.SetSpeed(it.coerceIn(MIN_SPEED, MAX_SPEED))) }
                ?: failure("set_speed needs numeric speed")
            "set_volume" -> floatExtra(extras, "volume")
                ?.let { success(AgentCommand.SetVolume(it.coerceIn(0f, 1f))) }
                ?: failure("set_volume needs numeric volume")
            "favorite_toggle" -> parseFavoriteToggle(extras)
            "playlist_create" -> stringExtra(extras, "name")
                ?.takeIf { it.isNotBlank() }
                ?.let { success(AgentCommand.PlaylistCreate(it)) }
                ?: failure("playlist_create needs non-blank name")
            "playlist_add" -> parsePlaylistAdd(extras)
            "play_next" -> parseTrackSelector(extras, "play_next") { id, title ->
                AgentCommand.PlayNext(id, title)
            }
            "queue_add" -> parseTrackSelector(extras, "queue_add") { id, title ->
                AgentCommand.QueueAdd(id, title)
            }
            "playlist_rename" -> parsePlaylistRename(extras)
            "playlist_delete" -> stringExtra(extras, "playlist_id")
                ?.takeIf { it.isNotBlank() }
                ?.let { success(AgentCommand.PlaylistDelete(it)) }
                ?: failure("playlist_delete needs playlist_id")
            "playlist_remove" -> parsePlaylistRemove(extras)
            "answer_resume" -> booleanExtra(extras, "jump")
                ?.let { success(AgentCommand.AnswerResume(it)) }
                ?: failure("answer_resume needs boolean jump")
            "jump_queue" -> parseJumpQueue(extras)
            "set_setting" -> parseSetSetting(extras)
            "sleep_timer" -> parseSleepTimer(extras)
            "reset_state" -> stringExtra(extras, "scope")
                ?.takeIf { it in RESET_SCOPES }
                ?.let { success(AgentCommand.ResetState(it)) }
                ?: failure("reset_state scope must be one of $RESET_SCOPES")
            else -> failure("unknown cmd: $cmd")
        }
    }

    private fun parseNavigate(extras: Map<String, Any?>): Result {
        val screen = stringExtra(extras, "screen")
        // Playlist detail routes as playlist:<id>; ids are p_<...>
        // with word characters and dashes only.
        val isPlaylistDetail = screen != null &&
            screen.startsWith("playlist:") &&
            screen.removePrefix("playlist:").matches(Regex("[A-Za-z0-9_-]+"))
        return if (screen != null && (screen in SCREENS || isPlaylistDetail)) {
            success(AgentCommand.Navigate(screen))
        } else {
            failure("nav screen must be one of $SCREENS or playlist:<id>")
        }
    }

    private fun parseTrackSelector(
        extras: Map<String, Any?>,
        commandName: String,
        build: (String?, String?) -> AgentCommand,
    ): Result {
        val trackId = stringExtra(extras, "track_id")
        val title = stringExtra(extras, "title")
        val selectorCount = listOf(trackId != null, title != null).count { it }
        if (selectorCount != 1) return failure("$commandName needs exactly one of track_id/title")
        if (trackId != null && trackId.isBlank()) return failure("$commandName track_id must be non-blank")
        if (title != null && title.isBlank()) return failure("$commandName title must be non-blank")
        return success(build(trackId, title))
    }

    private fun parsePlaylistRename(extras: Map<String, Any?>): Result {
        val playlistId = stringExtra(extras, "playlist_id")
        val name = stringExtra(extras, "name")
        return if (!playlistId.isNullOrBlank() && !name.isNullOrBlank()) {
            success(AgentCommand.PlaylistRename(playlistId, name))
        } else {
            failure("playlist_rename needs playlist_id and non-blank name")
        }
    }

    private fun parsePlaylistRemove(extras: Map<String, Any?>): Result {
        val playlistId = stringExtra(extras, "playlist_id")
        val trackId = stringExtra(extras, "track_id")
        return if (!playlistId.isNullOrBlank() && !trackId.isNullOrBlank()) {
            success(AgentCommand.PlaylistRemove(playlistId, trackId))
        } else {
            failure("playlist_remove needs playlist_id and track_id")
        }
    }

    private fun parseJumpQueue(extras: Map<String, Any?>): Result {
        val index = longExtra(extras, "index")
            ?: return failure("jump_queue needs numeric index")
        if (index < 0 || index > Int.MAX_VALUE) return failure("jump_queue index out of range")
        return success(AgentCommand.JumpQueue(index.toInt()))
    }

    private fun parsePlayTrack(extras: Map<String, Any?>): Result {
        val hasIndex = extras.containsKey("index")
        val id = stringExtra(extras, "id")
        val title = stringExtra(extras, "title")
        val selectorCount = listOf(hasIndex, id != null, title != null).count { it }
        if (selectorCount != 1) return failure("play_track needs exactly one of index/id/title")
        if (hasIndex) {
            val index = longExtra(extras, "index") ?: return failure("play_track index must be numeric")
            if (index < 0 || index > Int.MAX_VALUE) return failure("play_track index out of range")
            return success(AgentCommand.PlayTrack(index = index.toInt()))
        }
        if (id != null) {
            return if (id.isNotBlank()) success(AgentCommand.PlayTrack(id = id))
            else failure("play_track id must be non-blank")
        }
        return if (!title.isNullOrBlank()) success(AgentCommand.PlayTrack(title = title))
        else failure("play_track title must be non-blank")
    }

    private fun parseFavoriteToggle(extras: Map<String, Any?>): Result {
        if (!extras.containsKey("id")) return success(AgentCommand.FavoriteToggle(null))
        val id = stringExtra(extras, "id")
        return if (!id.isNullOrBlank()) success(AgentCommand.FavoriteToggle(id))
        else failure("favorite_toggle id must be non-blank")
    }

    private fun parsePlaylistAdd(extras: Map<String, Any?>): Result {
        val playlistId = stringExtra(extras, "playlist_id")
        val trackId = stringExtra(extras, "track_id")
        return if (!playlistId.isNullOrBlank() && !trackId.isNullOrBlank()) {
            success(AgentCommand.PlaylistAdd(playlistId, trackId))
        } else {
            failure("playlist_add needs playlist_id and track_id")
        }
    }

    private fun parseSetSetting(extras: Map<String, Any?>): Result {
        val key = stringExtra(extras, "key")
            ?: return failure("set_setting needs key")
        if (key !in SETTING_KEYS) return failure("set_setting key must be one of $SETTING_KEYS")
        return when (key) {
            "locale" -> {
                val locale = stringExtra(extras, "value")
                if (locale != null && locale in LOCALES) {
                    success(AgentCommand.SetSetting(key, locale))
                } else {
                    failure("set_setting locale must be one of $LOCALES")
                }
            }
            "dark_mode" -> {
                // Boolean forces dark/light; "system" clears the override.
                val isDark = booleanExtra(extras, "value")
                when {
                    isDark != null -> success(AgentCommand.SetSetting(key, isDark))
                    stringExtra(extras, "value") == "system" ->
                        success(AgentCommand.SetSetting(key, "system"))
                    else -> failure("set_setting dark_mode needs boolean value or system")
                }
            }
            "default_speed" -> floatExtra(extras, "value")
                ?.let { success(AgentCommand.SetSetting(key, it.coerceIn(MIN_SPEED, MAX_SPEED))) }
                ?: failure("set_setting default_speed needs numeric value")
            "default_volume" -> floatExtra(extras, "value")
                ?.let { success(AgentCommand.SetSetting(key, it.coerceIn(0f, 1f))) }
                ?: failure("set_setting default_volume needs numeric value")
            "sleep_fade_seconds" -> {
                val seconds = longExtra(extras, "value")
                    ?: return failure("set_setting sleep_fade_seconds needs numeric value")
                success(
                    AgentCommand.SetSetting(
                        key,
                        seconds.coerceIn(0L, MAX_SLEEP_FADE_SECONDS.toLong()).toInt(),
                    ),
                )
            }
            "skip_forward_seconds", "skip_backward_seconds" -> {
                val seconds = longExtra(extras, "value")
                    ?: return failure("set_setting $key needs numeric value")
                success(
                    AgentCommand.SetSetting(
                        key,
                        seconds.coerceIn(MIN_SKIP_SECONDS.toLong(), MAX_SKIP_SECONDS.toLong()).toInt(),
                    ),
                )
            }
            else -> {
                val isEnabled = booleanExtra(extras, "value")
                    ?: return failure("set_setting $key needs boolean value")
                success(AgentCommand.SetSetting(key, isEnabled))
            }
        }
    }

    private fun parseSleepTimer(extras: Map<String, Any?>): Result {
        val minutes = longExtra(extras, "minutes")
            ?: return failure("sleep_timer needs numeric minutes")
        if (minutes < 0) return failure("sleep_timer minutes must be >= 0")
        return success(AgentCommand.SleepTimer(minutes.coerceAtMost(MAX_SLEEP_MINUTES.toLong()).toInt()))
    }

    private fun stringExtra(extras: Map<String, Any?>, key: String): String? =
        extras[key] as? String

    private fun longExtra(extras: Map<String, Any?>, key: String): Long? = when (val value = extras[key]) {
        is Number -> value.toLong()
        is String -> value.toLongOrNull()
        else -> null
    }

    private fun floatExtra(extras: Map<String, Any?>, key: String): Float? = when (val value = extras[key]) {
        is Number -> value.toFloat().takeIf { it.isFinite() }
        is String -> value.toFloatOrNull()?.takeIf { it.isFinite() }
        else -> null
    }

    private fun booleanExtra(extras: Map<String, Any?>, key: String): Boolean? = when (val value = extras[key]) {
        is Boolean -> value
        is String -> value.toBooleanStrictOrNull()
        else -> null
    }

    private fun success(command: AgentCommand): Result = Result.Success(command)

    private fun failure(message: String): Result = Result.Failure(message)
}
