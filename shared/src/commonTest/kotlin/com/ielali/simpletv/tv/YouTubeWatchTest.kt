package com.ielali.simpletv.tv

import com.ielali.simpletv.player.QueueKeys
import com.ielali.simpletv.youtube.YouTubeReports
import com.ielali.simpletv.youtube.YouTubeReports.Report
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What Full mode's YouTube page tells the TV, as the TV hears it (M7b slice 4 review). */
@OptIn(ExperimentalCoroutinesApi::class)
class YouTubeWatchTest {

    private val news = LiveChannel("lineup:y1", "News Live", number = 4, lineupId = "y1", youtube = true)
    private val songs = LiveChannel("lineup:y2", "Songs", number = 6, lineupId = "y2", youtube = true, playlist = true)
    private val lineup = listOf(news, songs)

    private class Data(val lineup: List<LiveChannel>) : LiveData {
        override suspend fun mine() = lineup
        override suspend fun sources() = emptyList<LiveSource>()
        override suspend fun categories(source: LiveSource) = emptyList<LiveCategory>()
        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int) =
            LivePage(0, offset, emptyList())
    }

    private fun TestScope.setUp(ch: LiveChannel): Pair<PlaybackController, YouTubeWatch> {
        val p = PlaybackController(backgroundScope, Data(lineup), mine = { lineup })
        val w = YouTubeWatch(p) { testScheduler.currentTime }
        p.position = { w.positionMs }
        runCurrent()
        p.open(ch, Place.mine(lineup.indexOf(ch), lineup.size))
        w.start(ch.lineupId!!, ch.playlist)
        return p to w
    }

    @Test fun `the page's error report shows no signal`() = runTest {
        val (p, w) = setUp(news)
        w.report(Report.of(-1, null, null, 0, YouTubeReports.STUCK))
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage)
    }

    @Test fun `the page's picture report plays`() = runTest {
        val (p, w) = setUp(news)
        w.report(Report.of(-1, "abcdefghijk", "Talk", 0, YouTubeReports.PLAYING))
        assertEquals(PlayerStage.PLAYING, p.state.value?.stage)
    }

    @Test fun `a report for another channel is ignored`() = runTest {
        val (p, w) = setUp(news)
        w.report(Report.of(-1, "", "", 0, YouTubeReports.STUCK), channelId = "y2")
        assertEquals(PlayerStage.LOADING, p.state.value?.stage)
    }

    @Test fun `a playlist's report names the video and gives where to resume`() = runTest {
        val (p, w) = setUp(songs)
        val spot = w.report(Report.of(3, "abcdefghijk", "Song four", 42, YouTubeReports.PLAYING))
        assertEquals("Song four", p.state.value?.title)
        assertEquals(Report.of(3, "abcdefghijk", "Song four", 42, YouTubeReports.PLAYING), spot)
        assertNull(w.report(Report.of(-1, "", "", 0, YouTubeReports.BUFFERING)), "nothing to resume from")
    }

    @Test fun `left restarts a video that has played on past the window since its last report`() = runTest {
        val (p, w) = setUp(songs)
        val moves = mutableListOf<QueueKeys.Action>()
        p.queueKey = { moves += it }
        w.report(Report.of(0, "abcdefghijk", "Song one", 2, YouTubeReports.PLAYING))
        advanceTimeBy(9_000); runCurrent()
        p.onKey(RemoteKey.LEFT)
        assertEquals(listOf(QueueKeys.Action.RESTART), moves, "2 s reported and 9 s played since")
    }

    @Test fun `left goes back a video when paused near its start`() = runTest {
        val (p, w) = setUp(songs)
        val moves = mutableListOf<QueueKeys.Action>()
        p.queueKey = { moves += it }
        w.report(Report.of(0, "abcdefghijk", "Song one", 2, YouTubeReports.PAUSED))
        advanceTimeBy(60_000); runCurrent()
        p.onKey(RemoteKey.LEFT)
        assertEquals(listOf(QueueKeys.Action.PREVIOUS), moves, "a paused video does not move on")
    }

    @Test fun `a move from the remote becomes the page's command`() = runTest {
        val (p, w) = setUp(songs)
        w.report(Report.of(0, "abcdefghijk", "Song one", 2, YouTubeReports.PLAYING))
        assertEquals("pause", w.move(QueueKeys.Action.TOGGLE_PAUSE))
        assertTrue(p.state.value!!.paused)
        assertEquals("play", w.move(QueueKeys.Action.TOGGLE_PAUSE))
    }
}
