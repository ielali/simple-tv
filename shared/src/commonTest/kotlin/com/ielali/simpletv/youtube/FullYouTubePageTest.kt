package com.ielali.simpletv.youtube

import com.ielali.simpletv.player.PlaybackState
import com.ielali.simpletv.player.QueueKeys
import com.ielali.simpletv.youtube.YouTubeEmbed.Target
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Full mode's YouTube page (M7b slice 4): the official IFrame player, and what it tells the TV. */
class FullYouTubePageTest {

    @Test fun `a single video plays through the official player and reports to the tv`() {
        val page = YouTubeEmbed.watchHtml(Target.Video("dQw4w9WgXcQ"))
        assertTrue("https://www.youtube.com/iframe_api" in page)
        assertTrue("videoId:'dQw4w9WgXcQ'" in page)
        assertTrue("SimpleTv.report(" in page, "the TV hears when it plays and when it fails")
        assertTrue("onError" in page)
        assertFalse("googlevideo" in page, "never a stream address (A4)")
    }

    @Test fun `a channel's live stream asks the player for that channel's live`() {
        val page = YouTubeEmbed.watchHtml(Target.ChannelLive("UCupvZG-5ko_eiXAupbDfxWw"))
        assertTrue("videoId:'live_stream'" in page)
        assertTrue("channel:'UCupvZG-5ko_eiXAupbDfxWw'" in page)
    }

    @Test fun `a playlist gets the playlist page`() {
        val t = Target.Playlist("PLabcdefghij123")
        assertEquals(YouTubeEmbed.playlistHtml(t, null), YouTubeEmbed.watchHtml(t))
    }

    @Test fun `simple mode's page is left as it was`() {
        val page = YouTubeEmbed.html(Target.Video("dQw4w9WgXcQ"))
        assertTrue("<iframe src=\"https://www.youtube.com/embed/dQw4w9WgXcQ?" in page)
        assertFalse("SimpleTv" in page)
    }

    @Test fun `the player's states become the engine's words`() {
        assertEquals(PlaybackState.PLAYING, YouTubeReports.playback(YouTubeReports.PLAYING))
        assertEquals(PlaybackState.ERROR, YouTubeReports.playback(YouTubeReports.STUCK))
        assertNull(YouTubeReports.playback(YouTubeReports.BUFFERING), "buffering before the first picture is not a picture")
        assertNull(YouTubeReports.playback(YouTubeReports.PAUSED))
        assertNull(YouTubeReports.playback(-1))
        assertTrue(YouTubeReports.paused(YouTubeReports.PAUSED) == true)
        assertTrue(YouTubeReports.paused(YouTubeReports.PLAYING) == false)
        assertNull(YouTubeReports.paused(YouTubeReports.BUFFERING))
    }

    @Test fun `a playlist's moves become the page's commands`() {
        assertEquals("next", YouTubeReports.command(QueueKeys.Action.NEXT, paused = false))
        assertEquals("prev", YouTubeReports.command(QueueKeys.Action.PREVIOUS, paused = false))
        assertEquals("restart", YouTubeReports.command(QueueKeys.Action.RESTART, paused = false))
        assertEquals("pause", YouTubeReports.command(QueueKeys.Action.TOGGLE_PAUSE, paused = false))
        assertEquals("play", YouTubeReports.command(QueueKeys.Action.TOGGLE_PAUSE, paused = true))
        assertEquals("fwd", YouTubeReports.command(QueueKeys.Action.FORWARD, paused = false))
        assertEquals("back", YouTubeReports.command(QueueKeys.Action.BACK, paused = false))
    }

    @Test fun `only the official youtube apps are asked to play`() {
        val apps = YouTubeReports.APPS
        assertEquals(listOf("com.google.android.youtube.tv", "com.google.android.youtube"), apps)
    }
}
