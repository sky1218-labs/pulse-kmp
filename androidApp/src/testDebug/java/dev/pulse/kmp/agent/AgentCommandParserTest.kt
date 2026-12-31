package dev.pulse.kmp.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentCommandParserTest {

    private fun parsed(cmd: String?, extras: Map<String, Any?> = emptyMap()): AgentCommand {
        return when (val result = AgentCommandParser.parse(cmd, extras)) {
            is AgentCommandParser.Result.Success -> result.command
            is AgentCommandParser.Result.Failure ->
                throw AssertionError("expected success for $cmd, got $result")
        }
    }

    private fun rejected(cmd: String?, extras: Map<String, Any?> = emptyMap()) {
        val result = AgentCommandParser.parse(cmd, extras)
        assertTrue("expected failure for $cmd, got $result", result is AgentCommandParser.Result.Failure)
    }

    @Test
    fun simpleCommandsParse() {
        assertEquals(AgentCommand.Ping, parsed("ping"))
        assertEquals(AgentCommand.Help, parsed("help"))
        assertEquals(AgentCommand.Back, parsed("back"))
        assertEquals(AgentCommand.Play, parsed("play"))
        assertEquals(AgentCommand.Pause, parsed("pause"))
        assertEquals(AgentCommand.Toggle, parsed("toggle"))
        assertEquals(AgentCommand.Next, parsed("next"))
        assertEquals(AgentCommand.Previous, parsed("prev"))
        assertEquals(AgentCommand.Queue, parsed("queue"))
        assertEquals(AgentCommand.Favorites, parsed("favorites"))
        assertEquals(AgentCommand.Playlists, parsed("playlists"))
        assertEquals(AgentCommand.Scan, parsed("scan"))
        assertEquals(AgentCommand.SeedFixtures, parsed("seed_fixtures"))
        assertEquals(AgentCommand.ClearFixtures, parsed("clear_fixtures"))
        assertEquals(AgentCommand.State, parsed("state"))
    }

    @Test
    fun unknownAndMissingCommandsAreRejected() {
        rejected(null)
        rejected("")
        rejected("rm_rf")
        rejected("PLAY")
        rejected("play_trackk")
    }

    @Test
    fun navAcceptsOnlyWhitelistedScreens() {
        for (screen in listOf("home", "player", "playlists", "favorites", "scanner", "settings")) {
            assertEquals(AgentCommand.Navigate(screen), parsed("nav", mapOf("screen" to screen)))
        }
        rejected("nav")
        rejected("nav", mapOf("screen" to "admin"))
        rejected("nav", mapOf("screen" to 3))
        rejected("nav", mapOf("screen" to ""))
        assertEquals(
            AgentCommand.Navigate("playlist:p_123_ab-cd"),
            parsed("nav", mapOf("screen" to "playlist:p_123_ab-cd")),
        )
        rejected("nav", mapOf("screen" to "playlist:"))
        rejected("nav", mapOf("screen" to "playlist:../etc"))
        rejected("nav", mapOf("screen" to "playlist:a b"))
    }

    @Test
    fun playTrackNeedsExactlyOneSelector() {
        assertEquals(AgentCommand.PlayTrack(index = 2), parsed("play_track", mapOf("index" to 2)))
        assertEquals(AgentCommand.PlayTrack(id = "abc"), parsed("play_track", mapOf("id" to "abc")))
        assertEquals(AgentCommand.PlayTrack(title = "Song"), parsed("play_track", mapOf("title" to "Song")))
        rejected("play_track")
        rejected("play_track", mapOf("index" to 1, "id" to "abc"))
        rejected("play_track", mapOf("index" to -1))
        rejected("play_track", mapOf("index" to "x"))
        rejected("play_track", mapOf("id" to ""))
    }

    @Test
    fun seekValuesAreValidatedAndClamped() {
        assertEquals(AgentCommand.SeekTo(5_000L), parsed("seek_to", mapOf("position_ms" to 5_000)))
        assertEquals(AgentCommand.SeekTo(0L), parsed("seek_to", mapOf("position_ms" to -50)))
        assertEquals(AgentCommand.SeekTo(7_000L), parsed("seek_to", mapOf("position_ms" to "7000")))
        rejected("seek_to")
        rejected("seek_to", mapOf("position_ms" to "soon"))
        assertEquals(AgentCommand.SeekBy(-10_000L), parsed("seek_by", mapOf("delta_ms" to -10_000L)))
        assertEquals(
            AgentCommand.SeekBy(AgentCommandParser.MAX_SEEK_BY_MS),
            parsed("seek_by", mapOf("delta_ms" to Long.MAX_VALUE)),
        )
        rejected("seek_by")
    }

    @Test
    fun repeatShuffleSpeedVolumeAreValidatedAndClamped() {
        for (mode in listOf("off", "all", "one")) {
            assertEquals(AgentCommand.SetRepeat(mode), parsed("set_repeat", mapOf("mode" to mode)))
        }
        rejected("set_repeat", mapOf("mode" to "forever"))
        assertEquals(AgentCommand.SetShuffle(true), parsed("set_shuffle", mapOf("enabled" to true)))
        assertEquals(AgentCommand.SetShuffle(false), parsed("set_shuffle", mapOf("enabled" to "false")))
        rejected("set_shuffle", mapOf("enabled" to "yes"))
        rejected("set_shuffle")
        assertEquals(AgentCommand.SetSpeed(1.25f), parsed("set_speed", mapOf("speed" to 1.25f)))
        assertEquals(AgentCommand.SetSpeed(2.0f), parsed("set_speed", mapOf("speed" to 99f)))
        assertEquals(AgentCommand.SetSpeed(0.5f), parsed("set_speed", mapOf("speed" to 0f)))
        rejected("set_speed", mapOf("speed" to "fast"))
        assertEquals(AgentCommand.SetVolume(0.5f), parsed("set_volume", mapOf("volume" to 0.5)))
        assertEquals(AgentCommand.SetVolume(1.0f), parsed("set_volume", mapOf("volume" to 7)))
        assertEquals(AgentCommand.SetVolume(0.0f), parsed("set_volume", mapOf("volume" to -1)))
        rejected("set_volume")
    }

    @Test
    fun favoriteAndPlaylistCommandsValidate() {
        assertEquals(AgentCommand.FavoriteToggle(null), parsed("favorite_toggle"))
        assertEquals(AgentCommand.FavoriteToggle("t1"), parsed("favorite_toggle", mapOf("id" to "t1")))
        rejected("favorite_toggle", mapOf("id" to ""))
        assertEquals(AgentCommand.PlaylistCreate("Road"), parsed("playlist_create", mapOf("name" to "Road")))
        rejected("playlist_create", mapOf("name" to "  "))
        rejected("playlist_create")
        assertEquals(
            AgentCommand.PlaylistAdd("p1", "t1"),
            parsed("playlist_add", mapOf("playlist_id" to "p1", "track_id" to "t1")),
        )
        rejected("playlist_add", mapOf("playlist_id" to "p1"))
        rejected("playlist_add", mapOf("track_id" to "t1"))
    }

    @Test
    fun setSettingWhitelistAndValueTypes() {
        assertEquals(
            AgentCommand.SetSetting("skip_forward_seconds", 45),
            parsed("set_setting", mapOf("key" to "skip_forward_seconds", "value" to 45)),
        )
        assertEquals(
            AgentCommand.SetSetting("skip_backward_seconds", 120),
            parsed("set_setting", mapOf("key" to "skip_backward_seconds", "value" to 999)),
        )
        assertEquals(
            AgentCommand.SetSetting("auto_resume", false),
            parsed("set_setting", mapOf("key" to "auto_resume", "value" to "false")),
        )
        assertEquals(
            AgentCommand.SetSetting("haptics", true),
            parsed("set_setting", mapOf("key" to "haptics", "value" to true)),
        )
        assertEquals(
            AgentCommand.SetSetting("stop_at_track_end", true),
            parsed("set_setting", mapOf("key" to "stop_at_track_end", "value" to true)),
        )
        assertEquals(
            AgentCommand.SetSetting("locale", "en"),
            parsed("set_setting", mapOf("key" to "locale", "value" to "en")),
        )
        assertEquals(
            AgentCommand.SetSetting("locale", "zh-CN"),
            parsed("set_setting", mapOf("key" to "locale", "value" to "zh-CN")),
        )
        rejected("set_setting", mapOf("key" to "locale", "value" to "fr"))
        rejected("set_setting", mapOf("key" to "locale", "value" to 3))
        assertEquals(
            AgentCommand.SetSetting("dark_mode", true),
            parsed("set_setting", mapOf("key" to "dark_mode", "value" to true)),
        )
        assertEquals(
            AgentCommand.SetSetting("dark_mode", "system"),
            parsed("set_setting", mapOf("key" to "dark_mode", "value" to "system")),
        )
        rejected("set_setting", mapOf("key" to "dark_mode", "value" to "auto"))
        assertEquals(
            AgentCommand.SetSetting("default_speed", 1.5f),
            parsed("set_setting", mapOf("key" to "default_speed", "value" to 1.5f)),
        )
        assertEquals(
            AgentCommand.SetSetting("default_speed", 2.0f),
            parsed("set_setting", mapOf("key" to "default_speed", "value" to 99f)),
        )
        rejected("set_setting", mapOf("key" to "default_speed", "value" to "fast"))
        assertEquals(
            AgentCommand.SetSetting("default_volume", 0.25f),
            parsed("set_setting", mapOf("key" to "default_volume", "value" to 0.25)),
        )
        assertEquals(
            AgentCommand.SetSetting("default_volume", 1.0f),
            parsed("set_setting", mapOf("key" to "default_volume", "value" to 7)),
        )
        assertEquals(
            AgentCommand.SetSetting("sleep_fade_out", false),
            parsed("set_setting", mapOf("key" to "sleep_fade_out", "value" to "false")),
        )
        rejected("set_setting", mapOf("key" to "sleep_fade_out", "value" to 1))
        assertEquals(
            AgentCommand.SetSetting("sleep_fade_seconds", 30),
            parsed("set_setting", mapOf("key" to "sleep_fade_seconds", "value" to 999)),
        )
        assertEquals(
            AgentCommand.SetSetting("sleep_fade_seconds", 0),
            parsed("set_setting", mapOf("key" to "sleep_fade_seconds", "value" to -3)),
        )
        rejected("set_setting", mapOf("key" to "skip_forward_seconds", "value" to "soon"))
        rejected("set_setting", mapOf("key" to "auto_resume", "value" to 1))
        rejected("set_setting", mapOf("value" to 1))
    }

    @Test
    fun queueAndPlaylistManagementCommandsValidate() {
        assertEquals(
            AgentCommand.PlayNext(trackId = "t1"),
            parsed("play_next", mapOf("track_id" to "t1")),
        )
        assertEquals(
            AgentCommand.PlayNext(title = "Song"),
            parsed("play_next", mapOf("title" to "Song")),
        )
        rejected("play_next")
        rejected("play_next", mapOf("track_id" to "t1", "title" to "Song"))
        rejected("play_next", mapOf("track_id" to ""))
        assertEquals(
            AgentCommand.QueueAdd(trackId = "t2"),
            parsed("queue_add", mapOf("track_id" to "t2")),
        )
        assertEquals(
            AgentCommand.QueueAdd(title = "Song"),
            parsed("queue_add", mapOf("title" to "Song")),
        )
        rejected("queue_add")
        rejected("queue_add", mapOf("title" to "  "))
        assertEquals(
            AgentCommand.PlaylistRename("p1", "New"),
            parsed("playlist_rename", mapOf("playlist_id" to "p1", "name" to "New")),
        )
        rejected("playlist_rename", mapOf("playlist_id" to "p1"))
        rejected("playlist_rename", mapOf("playlist_id" to "p1", "name" to " "))
        assertEquals(
            AgentCommand.PlaylistDelete("p1"),
            parsed("playlist_delete", mapOf("playlist_id" to "p1")),
        )
        rejected("playlist_delete")
        assertEquals(
            AgentCommand.PlaylistRemove("p1", "t1"),
            parsed("playlist_remove", mapOf("playlist_id" to "p1", "track_id" to "t1")),
        )
        rejected("playlist_remove", mapOf("playlist_id" to "p1"))
        assertEquals(AgentCommand.AnswerResume(true), parsed("answer_resume", mapOf("jump" to true)))
        assertEquals(
            AgentCommand.AnswerResume(false),
            parsed("answer_resume", mapOf("jump" to "false")),
        )
        rejected("answer_resume")
        rejected("answer_resume", mapOf("jump" to "yes"))
        assertEquals(AgentCommand.JumpQueue(3), parsed("jump_queue", mapOf("index" to 3)))
        rejected("jump_queue", mapOf("index" to -1))
        rejected("jump_queue", mapOf("index" to "x"))
        rejected("jump_queue")
    }

    @Test
    fun helpListsEveryCommandName() {
        assertEquals(36, AgentCommandParser.COMMAND_NAMES.size)
        assertEquals(
            AgentCommandParser.COMMAND_NAMES.size,
            AgentCommandParser.COMMAND_NAMES.toSet().size,
        )
        for (name in AgentCommandParser.COMMAND_NAMES) {
            assertTrue("help name must parse or fail on params only: $name",
                AgentCommandParser.parse(name, emptyMap()).let {
                    it is AgentCommandParser.Result.Success ||
                        (it is AgentCommandParser.Result.Failure && !it.message.startsWith("unknown cmd"))
                })
        }
    }

    @Test
    fun sleepTimerAndResetStateValidate() {
        assertEquals(AgentCommand.SleepTimer(30), parsed("sleep_timer", mapOf("minutes" to 30)))
        assertEquals(AgentCommand.SleepTimer(0), parsed("sleep_timer", mapOf("minutes" to 0)))
        assertEquals(
            AgentCommand.SleepTimer(AgentCommandParser.MAX_SLEEP_MINUTES),
            parsed("sleep_timer", mapOf("minutes" to 100_000)),
        )
        rejected("sleep_timer", mapOf("minutes" to -5))
        rejected("sleep_timer")
        assertEquals(AgentCommand.ResetState("positions"), parsed("reset_state", mapOf("scope" to "positions")))
        assertEquals(AgentCommand.ResetState("favorites"), parsed("reset_state", mapOf("scope" to "favorites")))
        rejected("reset_state", mapOf("scope" to "all"))
        rejected("reset_state")
    }
}
