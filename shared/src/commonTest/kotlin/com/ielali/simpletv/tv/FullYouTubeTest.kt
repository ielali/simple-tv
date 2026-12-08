package com.ielali.simpletv.tv

import com.ielali.simpletv.player.PlaybackState
import com.ielali.simpletv.player.QueueKeys
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** YouTube channels full screen in Full mode (M7b slice 4): their own player, the app hand-off, retries. */
@OptIn(ExperimentalCoroutinesApi::class)
class FullYouTubeTest {

    private val news = LiveChannel("lineup:y1", "News Live", number = 4, lineupId = "y1", youtube = true)
    private val songs = LiveChannel("lineup:y2", "Songs", number = 6, lineupId = "y2", youtube = true, playlist = true)
    private val stream = LiveChannel("lineup:s1", "Harbour One", number = 1, lineupId = "s1")
    private val lineup = listOf(stream, news, songs)

    private class Data(val lineup: List<LiveChannel>) : LiveData {
        override suspend fun mine() = lineup
        override suspend fun sources() = emptyList<LiveSource>()
        override suspend fun categories(source: LiveSource) = emptyList<LiveCategory>()
        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int) =
            LivePage(0, offset, emptyList())
    }

    private fun TestScope.player(app: Boolean = false): PlaybackController {
        val p = PlaybackController(backgroundScope, Data(lineup), mine = { lineup })
        p.youtubeApp = { app }
        runCurrent()
        return p
    }

    private fun PlaybackController.play(ch: LiveChannel) = open(ch, Place.mine(lineup.indexOf(ch), lineup.size))

    // Played here, in YouTube's own player

    @Test fun `a youtube channel loads until its player says it plays`() = runTest {
        val p = player()
        p.play(news)
        assertEquals(PlayerStage.LOADING, p.state.value?.stage)
        p.onStream("y1", PlaybackState.PLAYING)
        assertEquals(PlayerStage.PLAYING, p.state.value?.stage)
        assertTrue(p.state.value!!.banner, "the banner shows on the new picture")
    }

    @Test fun `a youtube channel with no picture turns to no signal and loads again`() = runTest {
        val p = player()
        p.play(news)
        advanceTimeBy(15_001); runCurrent()
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage)
        assertEquals(0, p.state.value?.attempt)
        advanceTimeBy(10_001); runCurrent()
        assertEquals(PlayerStage.LOADING, p.state.value?.stage, "its player is loaded again")
        assertEquals(1, p.state.value?.attempt)
        advanceTimeBy(15_001); runCurrent()
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage)
        advanceTimeBy(10_001); runCurrent()
        assertEquals(1, p.state.value?.attempt, "the second wait is longer")
        advanceTimeBy(20_000); runCurrent()
        assertEquals(2, p.state.value?.attempt)
    }

    @Test fun `a youtube player error shows no signal and keeps trying`() = runTest {
        val p = player()
        p.play(news)
        p.onStream("y1", PlaybackState.PLAYING)
        p.onStream("y1", PlaybackState.ERROR)
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage)
        advanceTimeBy(10_001); runCurrent()
        assertEquals(PlayerStage.LOADING, p.state.value?.stage)
        assertEquals(1, p.state.value?.attempt)
        p.onStream("y1", PlaybackState.PLAYING)
        assertEquals(PlayerStage.PLAYING, p.state.value?.stage, "the picture back clears it")
        // Tries count again from the start after a picture.
        p.onStream("y1", PlaybackState.ERROR)
        advanceTimeBy(10_001); runCurrent()
        assertEquals(2, p.state.value?.attempt)
    }

    @Test fun `a stream channel is left to the engine and never reloaded`() = runTest {
        val p = player()
        p.play(stream)
        p.onStream("s1", PlaybackState.ERROR)
        advanceTimeBy(600_000); runCurrent()
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage)
        assertEquals(0, p.state.value?.attempt)
    }

    @Test fun `changing channel stops the retries of the one before`() = runTest {
        val p = player()
        p.play(news)
        p.onStream("y1", PlaybackState.ERROR)
        p.onKey(RemoteKey.DOWN); runCurrent()
        assertEquals("Harbour One", p.state.value?.channel?.name)
        p.onStream("s1", PlaybackState.ERROR)
        advanceTimeBy(60_000); runCurrent()
        assertEquals(0, p.state.value?.attempt, "the stream is not reloaded by the last channel's wait")
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage)
    }

    // The YouTube app

    @Test fun `the youtube app gets the channel once per tune`() = runTest {
        val p = player(app = true)
        p.play(news)
        assertEquals(PlayerStage.IN_APP, p.state.value?.stage)
        val ask = assertNotNull(p.handOff.value)
        assertEquals(news.key, ask.channel.key)
        p.handedOff(ask.token, opened = true)
        assertNull(p.handOff.value, "asked once")
        advanceTimeBy(600_000); runCurrent()
        assertNull(p.handOff.value, "coming back to Telly asks nothing again")
        assertEquals(PlayerStage.IN_APP, p.state.value?.stage)
        val r = p.onKey(RemoteKey.BACK)
        assertTrue(r.handled)
        assertNull(p.state.value)
        assertNull(p.handOff.value, "BACK does not open it again")
    }

    @Test fun `ok opens the youtube app again`() = runTest {
        val p = player(app = true)
        p.play(news)
        val first = p.handOff.value!!
        p.handedOff(first.token, opened = true)
        p.onKey(RemoteKey.OK)
        val again = assertNotNull(p.handOff.value)
        assertNotEquals(first.token, again.token)
    }

    @Test fun `with no youtube app the tv says so and ok plays it here`() = runTest {
        val p = player(app = true)
        p.play(news)
        p.handedOff(p.handOff.value!!.token, opened = false)
        assertEquals(PlayerStage.NO_APP, p.state.value?.stage)
        advanceTimeBy(60_000); runCurrent()
        assertEquals(PlayerStage.NO_APP, p.state.value?.stage, "nothing retries behind the message")
        p.onKey(RemoteKey.OK)
        assertEquals(PlayerStage.LOADING, p.state.value?.stage)
        assertTrue(p.state.value!!.here)
        assertNull(p.handOff.value)
        p.onStream("y1", PlaybackState.PLAYING)
        assertEquals(PlayerStage.PLAYING, p.state.value?.stage)
    }

    @Test fun `an answer for a channel no longer playing is ignored`() = runTest {
        val p = player(app = true)
        p.play(news)
        val old = p.handOff.value!!.token
        p.play(stream)
        p.handedOff(old, opened = false)
        assertEquals(PlayerStage.LOADING, p.state.value?.stage)
        assertNull(p.handOff.value, "a stream asks nothing of the app")
    }

    @Test fun `a playlist always plays here with its own keys`() = runTest {
        val p = player(app = true)
        val moves = mutableListOf<QueueKeys.Action>()
        p.queueKey = { moves += it }
        p.position = { 3_000L }
        p.play(songs)
        assertEquals(PlayerStage.LOADING, p.state.value?.stage)
        assertNull(p.handOff.value, "playlists stay in Telly (ADR-023)")
        p.onStream("y2", PlaybackState.PLAYING)
        p.onKey(RemoteKey.RIGHT)
        p.onKey(RemoteKey.LEFT)
        p.onKey(RemoteKey.OK)
        assertEquals(listOf(QueueKeys.Action.NEXT, QueueKeys.Action.PREVIOUS, QueueKeys.Action.TOGGLE_PAUSE), moves)
        p.queueState("y2", "Song two", paused = true)
        assertEquals("Song two", p.state.value?.title)
        assertTrue(p.state.value!!.paused)
        p.onKey(RemoteKey.UP); runCurrent()
        assertEquals("Harbour One", p.state.value?.channel?.name, "up and down still change channel")
    }

    @Test fun `a single video keeps the start-side arrow for the channel list`() = runTest {
        val p = player()
        val moves = mutableListOf<QueueKeys.Action>()
        p.queueKey = { moves += it }
        p.play(news)
        p.onStream("y1", PlaybackState.PLAYING)
        p.onKey(RemoteKey.LEFT)
        assertTrue(p.miniList.isOpen)
        assertEquals(emptyList(), moves)
    }

    @Test fun `a channel gone from its catalog shows no signal`() = runTest {
        val p = player()
        p.play(stream)
        p.cannotPlay(stream.key)
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage)
    }

    // The engine's key for what plays

    @Test fun `full screen and the window ask for a youtube channel apart`() {
        assertNotEquals(FullPlayKey.of(news, full = false), FullPlayKey.of(news, full = true))
        assertNotEquals(FullPlayKey.of(songs, full = false), FullPlayKey.of(songs, full = true))
        assertEquals(FullPlayKey.of(stream, full = false), FullPlayKey.of(stream, full = true), "a stream carries on from the window")
        val film = LiveChannel("lineup:f1", "Films", lineupId = "f1", queue = true)
        assertNotEquals(FullPlayKey.of(film, full = false), FullPlayKey.of(film, full = true))
    }

    // Review fixes

    private val talks = LiveChannel("item:p:8", "Talks", providerId = "p", itemId = "8")

    @Test fun `a subscription's youtube entry found from its address plays as a youtube channel`() = runTest {
        val p = player()
        p.open(talks, Place.mine(0, 1))
        p.youtube(talks.key, playlist = false)
        assertTrue(p.state.value!!.channel.youtube)
        advanceTimeBy(15_001); runCurrent()
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage)
        advanceTimeBy(10_001); runCurrent()
        assertEquals(1, p.state.value?.attempt, "its player is loaded again as a youtube channel's is")
    }

    @Test fun `a subscription's youtube entry goes to the youtube app when the household chose it`() = runTest {
        val p = player(app = true)
        p.open(talks, Place.mine(0, 1))
        p.youtube(talks.key, playlist = false)
        assertEquals(PlayerStage.IN_APP, p.state.value?.stage)
        assertEquals(talks.key, p.handOff.value?.channel?.key)
    }

    @Test fun `the same channel's number again keeps the loading deadline`() = runTest {
        val p = player()
        p.play(news)
        advanceTimeBy(10_000); runCurrent()
        p.onKey(RemoteKey.DIGIT_4); p.onKey(RemoteKey.OK); runCurrent()
        assertEquals(PlayerStage.LOADING, p.state.value?.stage)
        advanceTimeBy(15_001); runCurrent()
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage, "never Loading for ever")
    }

    @Test fun `a new page for a playing channel must show its picture in time`() = runTest {
        val p = player()
        p.play(news)
        p.onStream("y1", PlaybackState.PLAYING)
        p.newPage("y1")
        advanceTimeBy(15_001); runCurrent()
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage, "a page that never loads is not a blank screen")
        advanceTimeBy(10_001); runCurrent()
        assertEquals(1, p.state.value?.attempt)
    }

    @Test fun `a page for another channel is not counted`() = runTest {
        val p = player()
        p.play(news)
        p.onStream("y1", PlaybackState.PLAYING)
        p.newPage("y2")
        advanceTimeBy(60_000); runCurrent()
        assertEquals(PlayerStage.PLAYING, p.state.value?.stage)
    }

    @Test fun `a player ready but idle turns to no signal`() = runTest {
        val p = player()
        p.play(news)
        advanceTimeBy(10_000); runCurrent()
        p.onStream("y1", PlaybackState.TUNING)
        advanceTimeBy(14_000); runCurrent()
        assertEquals(PlayerStage.LOADING, p.state.value?.stage, "ready starts the wait for the picture again")
        advanceTimeBy(1_001); runCurrent()
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage)
    }
}
