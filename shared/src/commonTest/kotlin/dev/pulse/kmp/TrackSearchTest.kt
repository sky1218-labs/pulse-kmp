package dev.pulse.kmp

import dev.pulse.kmp.data.TrackSearch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrackSearchTest {

    @Test
    fun exactSubstringInTitleMatches() {
        val track = testTrack("a", title = "2_真人男_我嗅到了鬼味_417")
        assertTrue(TrackSearch.matches(track, "鬼味"))
        assertTrue(TrackSearch.matches(track, "真人男"))
    }

    @Test
    fun nonContainedKeywordDoesNotMatch() {
        val track = testTrack("a", title = "2_真人男_我嗅到了鬼味_417")
        assertFalse(TrackSearch.matches(track, "真人女"))
        assertFalse(TrackSearch.matches(track, "鬼味417"))
        assertFalse(TrackSearch.matches(track, "不存在"))
    }

    @Test
    fun everyKeywordMustMatch() {
        val track = testTrack("a", title = "2_真人男_我嗅到了鬼味_417", artist = "成语接聋")
        assertTrue(TrackSearch.matches(track, "真人男 417"))
        assertTrue(TrackSearch.matches(track, "鬼味 成语"))
        assertFalse(TrackSearch.matches(track, "真人男 不存在"))
    }

    @Test
    fun matchingIsCaseInsensitive() {
        val track = testTrack("a", title = "Hello World", artist = "ABC")
        assertTrue(TrackSearch.matches(track, "hello"))
        assertTrue(TrackSearch.matches(track, "WORLD"))
        assertTrue(TrackSearch.matches(track, "abc"))
    }

    @Test
    fun matchesArtistAlbumAndFileName() {
        val track = testTrack("a", title = "", artist = "某作者", album = "某專輯", path = "/storage/Music/1_宿命_335.mp3")
        assertTrue(TrackSearch.matches(track, "某作者"))
        assertTrue(TrackSearch.matches(track, "某專輯"))
        assertTrue(TrackSearch.matches(track, "宿命"))
        assertTrue(TrackSearch.matches(track, "335"))
    }

    @Test
    fun blankQueryMatchesEverything() {
        val track = testTrack("a")
        assertTrue(TrackSearch.matches(track, ""))
        assertTrue(TrackSearch.matches(track, "   "))
        assertEquals(listOf(track), TrackSearch.filter(listOf(track), ""))
    }

    @Test
    fun filterDropsUnrelatedTracks() {
        val tracks = listOf(
            testTrack("a", title = "真人男_鬼味"),
            testTrack("b", title = "完全無關"),
            testTrack("c", title = "真人男_宿命"),
        )
        assertEquals(listOf("a", "c"), TrackSearch.filter(tracks, "真人男").map { it.id })
        assertEquals(emptyList(), TrackSearch.filter(tracks, "真人男 不存在"))
    }

    @Test
    fun simplifiedQueryFindsTraditionalTitle() {
        val track = testTrack("a", title = "音樂播放器", artist = "周杰倫", album = "葉惠美")
        assertTrue(TrackSearch.matches(track, "音乐"))
        assertTrue(TrackSearch.matches(track, "周杰伦"))
        assertTrue(TrackSearch.matches(track, "叶惠美"))
        assertTrue(TrackSearch.matches(track, "音乐 周杰伦"))
    }

    @Test
    fun traditionalQueryFindsSimplifiedTitle() {
        val track = testTrack("a", title = "音乐播放器", artist = "周杰伦", path = "/music/爱在西元前.mp3")
        assertTrue(TrackSearch.matches(track, "音樂"))
        assertTrue(TrackSearch.matches(track, "周杰倫"))
        assertTrue(TrackSearch.matches(track, "愛在西元前"))
    }

    @Test
    fun crossScriptMatchingStaysStrict() {
        val track = testTrack("a", title = "音樂播放器")
        assertFalse(TrackSearch.matches(track, "音乐盒"))
        assertFalse(TrackSearch.matches(track, "视频"))
    }

    @Test
    fun playlistNameMatchesAcrossScripts() {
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
