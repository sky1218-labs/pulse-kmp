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
        rejected("set_setting", mapOf("key" to "locale", "value" to "en"))
        rejected("set_setting", mapOf("key" to "skip_forward_seconds", "value" to "soon"))
        rejected("set_setting", mapOf("key" to "auto_resume", "value" to 1))
        rejected("set_setting", mapOf("value" to 1))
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
