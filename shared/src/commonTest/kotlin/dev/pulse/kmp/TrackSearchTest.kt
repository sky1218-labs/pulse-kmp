package dev.pulse.kmp

import dev.pulse.kmp.data.Track
import dev.pulse.kmp.data.TrackSearch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrackSearchTest {

    private fun track(
        id: String,
        title: String = id,
        artist: String = "",
        album: String = "",
        path: String = "/music/$id.mp3",
    ) = Track(id = id, path = path, title = title, artist = artist, album = album)

    @Test
    fun exactSubstringInTitleMatches() {
        val t = track("a", title = "2_真人男_我嗅到了鬼味_417")
        assertTrue(TrackSearch.matches(t, "鬼味"))
        assertTrue(TrackSearch.matches(t, "真人男"))
    }

    @Test
    fun nonContainedKeywordDoesNotMatch() {
        val t = track("a", title = "2_真人男_我嗅到了鬼味_417")
        assertFalse(TrackSearch.matches(t, "真人女"))
        assertFalse(TrackSearch.matches(t, "鬼味417")) // not a literal substring
        assertFalse(TrackSearch.matches(t, "不存在"))
    }

    @Test
    fun multipleKeywordsAllMustHit() {
        val t = track("a", title = "2_真人男_我嗅到了鬼味_417", artist = "成语接聋")
        assertTrue(TrackSearch.matches(t, "真人男 417"))
        assertTrue(TrackSearch.matches(t, "鬼味 成语"))
        assertFalse(TrackSearch.matches(t, "真人男 不存在"))
    }

    @Test
    fun caseInsensitive() {
        val t = track("a", title = "Hello World", artist = "ABC")
        assertTrue(TrackSearch.matches(t, "hello"))
        assertTrue(TrackSearch.matches(t, "WORLD"))
        assertTrue(TrackSearch.matches(t, "abc"))
    }

    @Test
    fun matchesArtistAlbumAndFileName() {
        val t = track("a", title = "", artist = "某作者", album = "某專輯", path = "/storage/Music/1_宿命_335.mp3")
        assertTrue(TrackSearch.matches(t, "某作者"))
        assertTrue(TrackSearch.matches(t, "某專輯"))
        assertTrue(TrackSearch.matches(t, "宿命"))
        assertTrue(TrackSearch.matches(t, "335"))
    }

    @Test
    fun blankQueryMatchesEverything() {
        val t = track("a")
        assertTrue(TrackSearch.matches(t, ""))
        assertTrue(TrackSearch.matches(t, "   "))
        assertEquals(listOf(t), TrackSearch.filter(listOf(t), ""))
    }

    @Test
    fun filterDropsUnrelatedTracks() {
        val tracks = listOf(
            track("a", title = "真人男_鬼味"),
            track("b", title = "完全無關"),
            track("c", title = "真人男_宿命"),
        )
        assertEquals(listOf("a", "c"), TrackSearch.filter(tracks, "真人男").map { it.id })
        assertEquals(emptyList(), TrackSearch.filter(tracks, "真人男 不存在"))
    }

    @Test
    fun simplifiedQueryFindsTraditionalTitle() {
        val t = track("a", title = "音樂播放器", artist = "周杰倫", album = "葉惠美")
        assertTrue(TrackSearch.matches(t, "音乐"))
        assertTrue(TrackSearch.matches(t, "周杰伦"))
        assertTrue(TrackSearch.matches(t, "叶惠美"))
        assertTrue(TrackSearch.matches(t, "音乐 周杰伦"))
    }

    @Test
    fun traditionalQueryFindsSimplifiedTitle() {
        val t = track("a", title = "音乐播放器", artist = "周杰伦", path = "/music/爱在西元前.mp3")
        assertTrue(TrackSearch.matches(t, "音樂"))
        assertTrue(TrackSearch.matches(t, "周杰倫"))
        assertTrue(TrackSearch.matches(t, "愛在西元前"))
    }

    @Test
    fun crossScriptStillStrict() {
        val t = track("a", title = "音樂播放器")
        assertFalse(TrackSearch.matches(t, "音乐盒")) // folded, but not a substring
        assertFalse(TrackSearch.matches(t, "视频"))
    }

    @Test
    fun playlistNameCrossScript() {
        assertTrue(TrackSearch.matchesName("我的有聲書清單", "有声书"))
        assertTrue(TrackSearch.matchesName("我的有声书清单", "有聲書"))
    }

    @Test
    fun playlistNameMatchingIsStrictAnd() {
        assertTrue(TrackSearch.matchesName("我的有聲書清單", "有聲書"))
        assertTrue(TrackSearch.matchesName("我的有聲書清單", "我的 清單"))
        assertFalse(TrackSearch.matchesName("我的有聲書清單", "我的 音樂"))
        assertTrue(TrackSearch.matchesName("Anything", ""))
    }
}
