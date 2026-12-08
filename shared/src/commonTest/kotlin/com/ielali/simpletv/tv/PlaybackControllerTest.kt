package com.ielali.simpletv.tv

import com.ielali.simpletv.player.PlaybackState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackControllerTest {

    private val sport = LiveSource("harbour", SourceKind.SUBSCRIPTION, "harbour", 482, 1)
    private val sportCat = LiveCategory("Sport", "Sport", 5)

    /** My channels numbered 3, 5, 7, 12; Sport holds five channels, "Sport 0" to "Sport 4". */
    private class Data : LiveData {
        var fail = false
        /** While set, reads wait for it: a database that has not answered yet. */
        var gate: CompletableDeferred<Unit>? = null
        val reads = mutableListOf<Int>()
        val mine = listOf(3, 5, 7, 12).map { LiveChannel("lineup:l$it", "Mine $it", number = it, lineupId = "l$it") }
        override suspend fun mine() = mine
        override suspend fun sources() = emptyList<LiveSource>()
        override suspend fun categories(source: LiveSource) = emptyList<LiveCategory>()
        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int): LivePage {
            reads += offset
            gate?.await()
            if (fail) error("unreachable")
            val all = (0 until 5).map { LiveChannel("item:harbour:$it", "Sport $it", providerId = "harbour", itemId = "$it") }
            return LivePage(all.size, offset, all.drop(offset).take(limit))
        }
    }

    private fun TestScope.player(data: Data = Data()): PlaybackController {
        val p = PlaybackController(backgroundScope, data, mine = { data.mine })
        runCurrent()
        return p
    }

    private fun sportChannel(i: Int) = LiveChannel("item:harbour:$i", "Sport $i", providerId = "harbour", itemId = "$i")

    private fun PlaybackController.openSport(i: Int) = open(sportChannel(i), Place(sport, sportCat, "", i, 5))

    // Changing channel

    @Test fun `up and down move through the list it was opened from`() = runTest {
        val p = player()
        p.openSport(1)
        p.onKey(RemoteKey.UP); runCurrent()
        assertEquals("Sport 2", p.state.value?.channel?.name)
        p.onKey(RemoteKey.CHANNEL_DOWN); p.onKey(RemoteKey.DOWN); runCurrent()
        assertEquals("Sport 0", p.state.value?.channel?.name)
        assertEquals(0, p.state.value?.place?.index)
    }

    @Test fun `the list wraps at both ends`() = runTest {
        val p = player()
        p.openSport(0)
        p.onKey(RemoteKey.DOWN); runCurrent()
        assertEquals("Sport 4", p.state.value?.channel?.name)
        p.onKey(RemoteKey.UP); runCurrent()
        assertEquals("Sport 0", p.state.value?.channel?.name)
    }

    @Test fun `quick presses tune only where they end`() = runTest {
        val data = Data()
        val p = player(data)
        p.openSport(0)
        repeat(3) { p.onKey(RemoteKey.UP) }
        runCurrent()
        assertEquals("Sport 3", p.state.value?.channel?.name)
        assertEquals(3, p.state.value?.place?.index)
        assertEquals(listOf(3), data.reads, "only the last press is read")
    }

    @Test fun `My channels step through their numbers`() = runTest {
        val data = Data()
        val p = player(data)
        p.open(data.mine[3], Place.mine(3, 4))
        p.onKey(RemoteKey.UP); runCurrent()
        assertEquals(3, p.state.value?.channel?.number, "past 12 wraps to the first")
        assertTrue(data.reads.isEmpty(), "My channels need no read")
    }

    @Test fun `a list that cannot be read keeps the channel`() = runTest {
        val data = Data()
        val p = player(data)
        p.openSport(1)
        data.fail = true
        p.onKey(RemoteKey.UP); runCurrent()
        assertEquals("Sport 1", p.state.value?.channel?.name)
        assertEquals(1, p.state.value?.place?.index, "BACK still lands on the channel playing")
        data.fail = false
        p.onKey(RemoteKey.UP); runCurrent()
        assertEquals("Sport 2", p.state.value?.channel?.name, "the next press starts from the channel playing")
    }

    @Test fun `BACK before the next channel is read lands on the one playing`() = runTest {
        val data = Data()
        val p = player(data)
        p.openSport(1)
        data.gate = CompletableDeferred()
        p.onKey(RemoteKey.UP); runCurrent()
        val closed = p.onKey(RemoteKey.BACK).closed!!
        assertEquals("Sport 1", closed.channel.name)
        assertEquals(1, closed.place.index)
        data.gate!!.complete(Unit); runCurrent()
        assertNull(p.state.value, "the late read opens nothing")
    }

    @Test fun `filtered My channels step through the filtered list`() = runTest {
        val data = Data()
        val p = player(data)
        val filtered = Place.mine(0, 2).copy(filter = "sport")
        p.open(data.mine[0], filtered)
        p.onKey(RemoteKey.UP); runCurrent()
        assertEquals(listOf(1), data.reads, "read with its filter, as Categories reads it")
        assertEquals("Sport 1", p.state.value?.channel?.name)
    }

    // Numbers

    @Test fun `digits tune My channels from full screen`() = runTest {
        val p = player()
        p.openSport(1)
        p.onKey(RemoteKey.DIGIT_7)
        assertEquals("7", p.digits.value)
        advanceTimeBy(1_501); runCurrent()
        val s = p.state.value!!
        assertEquals(7, s.channel.number)
        assertTrue(s.place.mine)
        assertEquals(2, s.place.index)
    }

    @Test fun `OK tunes typed digits at once`() = runTest {
        val p = player()
        p.openSport(1)
        p.onKey(RemoteKey.DIGIT_1); p.onKey(RemoteKey.DIGIT_2); p.onKey(RemoteKey.OK); runCurrent()
        assertEquals(12, p.state.value?.channel?.number)
        assertEquals("", p.digits.value)
    }

    @Test fun `a missing number lands on the next one up`() = runTest {
        val p = player()
        p.digit(6); p.confirmDigits(); runCurrent()
        assertEquals(7, p.state.value?.channel?.number)
        p.digit(9); p.digit(9); p.confirmDigits(); runCurrent()
        assertEquals(3, p.state.value?.channel?.number, "past the last wraps to the first")
    }

    @Test fun `digits from another screen open full screen`() = runTest {
        val p = player()
        assertNull(p.state.value)
        p.digit(5); p.confirmDigits(); runCurrent()
        assertEquals(5, p.state.value?.channel?.number)
    }

    @Test fun `BACK cancels digits before it closes`() = runTest {
        val p = player()
        p.openSport(1)
        p.onKey(RemoteKey.DIGIT_3)
        val first = p.onKey(RemoteKey.BACK)
        assertNull(first.closed)
        assertEquals("", p.digits.value)
        advanceTimeBy(1_501); runCurrent()
        assertEquals("Sport 1", p.state.value?.channel?.name, "nothing tuned")
        val second = p.onKey(RemoteKey.BACK)
        assertEquals("Sport 1", second.closed?.channel?.name)
        assertNull(p.state.value)
    }

    @Test fun `BACK reports where the channel is now`() = runTest {
        val p = player()
        p.openSport(1)
        p.onKey(RemoteKey.UP); runCurrent()
        val closed = p.onKey(RemoteKey.BACK).closed!!
        assertEquals(2, closed.place.index)
        assertEquals("Sport 2", closed.channel.name)
    }

    // Loading, playing, no signal

    @Test fun `loading turns into no signal after fifteen seconds`() = runTest {
        val p = player()
        p.openSport(1)
        p.onStream("item:harbour:1", PlaybackState.TUNING)
        assertEquals(PlayerStage.LOADING, p.state.value?.stage)
        advanceTimeBy(14_999); runCurrent()
        assertEquals(PlayerStage.LOADING, p.state.value?.stage)
        advanceTimeBy(2); runCurrent()
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage)
    }

    @Test fun `an error shows no signal at once and the picture clears it`() = runTest {
        val p = player()
        p.openSport(1)
        p.onStream("item:harbour:1", PlaybackState.ERROR)
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage)
        p.onStream("item:harbour:1", PlaybackState.PLAYING)
        assertEquals(PlayerStage.PLAYING, p.state.value?.stage)
        assertTrue(p.state.value!!.banner)
    }

    @Test fun `an error once the picture played shows no signal too`() = runTest {
        val p = player()
        p.openSport(1)
        p.onStream("item:harbour:1", PlaybackState.PLAYING)
        advanceTimeBy(5_001); runCurrent()
        p.onStream("item:harbour:1", PlaybackState.ERROR)
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage)
        p.onStream("item:harbour:1", PlaybackState.TUNING)
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage, "still no signal while it retries")
        p.onStream("item:harbour:1", PlaybackState.PLAYING)
        assertEquals(PlayerStage.PLAYING, p.state.value?.stage)
    }

    @Test fun `a channel already failing in the window opens on no signal`() = runTest {
        val data = Data()
        val p = player(data)
        p.onStream("l5", PlaybackState.ERROR)
        p.open(data.mine[1], Place.mine(1, 4))
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage)
    }

    @Test fun `what the engine says of another channel is ignored`() = runTest {
        val p = player()
        p.openSport(1)
        p.onStream("item:harbour:0", PlaybackState.PLAYING)
        assertEquals(PlayerStage.LOADING, p.state.value?.stage)
    }

    @Test fun `a channel already in the window opens playing`() = runTest {
        val data = Data()
        val p = player(data)
        p.onStream("l5", PlaybackState.PLAYING)
        p.open(data.mine[1], Place.mine(1, 4))
        assertEquals(PlayerStage.PLAYING, p.state.value?.stage)
        assertTrue(p.state.value!!.banner)
    }

    @Test fun `a new channel waits for its own picture`() = runTest {
        val p = player()
        p.openSport(1)
        p.onStream("item:harbour:1", PlaybackState.PLAYING)
        p.onKey(RemoteKey.UP); runCurrent()
        assertEquals(PlayerStage.LOADING, p.state.value?.stage, "the engine's PLAYING was for the last channel")
        assertFalse(p.state.value!!.banner)
    }

    @Test fun `a channel that is not a live stream says so`() = runTest {
        val p = player()
        p.openSport(1)
        p.cannotPlay("item:harbour:1", elsewhere = true)
        assertEquals(PlayerStage.ELSEWHERE, p.state.value?.stage)
        advanceTimeBy(15_001); runCurrent()
        assertEquals(PlayerStage.ELSEWHERE, p.state.value?.stage, "never turns into no signal")
        p.cannotPlay("item:harbour:9", elsewhere = false)
        assertEquals(PlayerStage.ELSEWHERE, p.state.value?.stage, "another channel's report is ignored")
    }

    @Test fun `a channel found unplayable before it opened says so at once`() = runTest {
        val data = Data()
        val p = player(data)
        p.cannotPlay("lineup:l5", elsewhere = true) // Home's window rested on it
        p.open(data.mine[1], Place.mine(1, 4))
        assertEquals(PlayerStage.ELSEWHERE, p.state.value?.stage)
        p.digit(5); p.confirmDigits(); runCurrent()
        assertEquals(PlayerStage.ELSEWHERE, p.state.value?.stage, "its own number again")
        p.close()
        p.canPlay("lineup:l5")
        p.open(data.mine[1], Place.mine(1, 4))
        assertEquals(PlayerStage.LOADING, p.state.value?.stage)
    }

    // The banner

    @Test fun `the banner shows on a new picture for five seconds`() = runTest {
        val p = player()
        p.openSport(1)
        assertFalse(p.state.value!!.banner, "the Loading card says the name instead")
        p.onStream("item:harbour:1", PlaybackState.PLAYING)
        assertTrue(p.state.value!!.banner)
        advanceTimeBy(4_999); runCurrent()
        assertTrue(p.state.value!!.banner)
        advanceTimeBy(2); runCurrent()
        assertFalse(p.state.value!!.banner)
    }

    @Test fun `OK and INFO show the banner again`() = runTest {
        val p = player()
        p.openSport(1)
        p.onStream("item:harbour:1", PlaybackState.PLAYING)
        advanceTimeBy(5_001); runCurrent()
        p.onKey(RemoteKey.OK)
        assertTrue(p.state.value!!.banner)
        advanceTimeBy(5_001); runCurrent()
        p.onKey(RemoteKey.INFO)
        assertTrue(p.state.value!!.banner)
    }

    // Giving up a list

    @Test fun `one of My channels gives up the list it was chosen from`() = runTest {
        val data = Data()
        val p = player(data)
        p.open(data.mine[2], Place(sport, sportCat, "", 1, 5))
        p.backToMine()
        assertEquals("Mine 7", p.state.value?.channel?.name)
        assertEquals(Place.mine(2, 4), p.state.value?.place)
        p.onKey(RemoteKey.UP); runCurrent()
        assertEquals("Mine 12", p.state.value?.channel?.name)
    }

    @Test fun `given up - its banner shows My channels' number - not the provider's`() = runTest {
        val data = Data()
        val p = player(data)
        // Mine 7 browsed in its subscription: the provider's number, no number of its own.
        val browsed = data.mine[2].copy(number = null, providerNumber = 101)
        p.open(browsed, Place(sport, sportCat, "", 1, 5))
        p.backToMine()
        assertEquals(7, p.state.value?.channel?.number)
        assertNull(p.state.value?.channel?.providerNumber)
    }

    @Test fun `a channel no longer among My channels leaves when its list is given up`() = runTest {
        val p = player()
        // Chosen from Sport as one of My channels; its entry has been taken out since.
        p.open(LiveChannel("lineup:l9", "Mine 9", lineupId = "l9", providerId = "harbour", itemId = "2"), Place(sport, sportCat, "", 2, 5))
        p.backToMine()
        assertNull(p.state.value)
    }

    // Keys

    @Test fun `system keys pass and held OK or BACK act once`() = runTest {
        val p = player()
        p.openSport(1)
        assertFalse(p.onKey(RemoteKey.HOME).handled)
        assertFalse(p.onKey(RemoteKey.PLAY_PAUSE).handled)
        assertFalse(p.onKey(null).handled)
        assertTrue(p.onKey(RemoteKey.MENU).handled)
        val held = p.onKey(RemoteKey.BACK, repeat = true)
        assertTrue(held.handled)
        assertNull(held.closed)
        assertEquals("Sport 1", p.state.value?.channel?.name)
    }

    @Test fun `closed it takes no keys`() = runTest {
        val p = player()
        assertFalse(p.onKey(RemoteKey.UP).handled)
    }

    // Film and series channels (M5 slice 5, Q9): full screen with ADR-019's keys

    private val films = LiveChannel("lineup:f9", "Action films", number = 9, lineupId = "f9", queue = true)
    private fun PlaybackController.openFilms() = open(films, Place.mine(0, 1))

    @Test fun `right left and ok move within a film channel`() = runTest {
        val p = player()
        val asked = mutableListOf<com.ielali.simpletv.player.QueueKeys.Action>()
        var at = 0L
        p.queueKey = { asked += it }
        p.position = { at }
        p.openFilms()
        p.onStream("f9", PlaybackState.PLAYING)
        p.onKey(RemoteKey.RIGHT)
        // Left near the start goes to the one before; further in, back to this one's start.
        p.onKey(RemoteKey.LEFT)
        at = 60_000L
        p.onKey(RemoteKey.LEFT)
        p.onKey(RemoteKey.OK)
        p.onKey(RemoteKey.PLAY_PAUSE)
        p.onKey(RemoteKey.FAST_FORWARD)
        val a = com.ielali.simpletv.player.QueueKeys.Action.entries.associateBy { it.name }
        assertEquals(listOf(a["NEXT"], a["PREVIOUS"], a["RESTART"], a["TOGGLE_PAUSE"], a["TOGGLE_PAUSE"], a["FORWARD"]), asked)
        // A held key moves once.
        assertTrue(p.onKey(RemoteKey.RIGHT, repeat = true).handled)
        assertEquals(6, asked.size)
    }

    @Test fun `a live channel's arrows and OK never move a queue - LEFT opens its list and OK shows the banner`() = runTest {
        val p = player()
        var asked = 0
        p.queueKey = { asked++ }
        p.openSport(1)
        p.onKey(RemoteKey.RIGHT)
        assertNull(p.miniList.state.value, "the end side's arrow does nothing")
        p.onKey(RemoteKey.LEFT)
        assertNotNull(p.miniList.state.value, "the start side's arrow opens the channel list (M7b)")
        p.onKey(RemoteKey.BACK)
        p.onKey(RemoteKey.OK)
        assertEquals(0, asked)
        assertTrue(p.state.value!!.banner)
    }

    @Test fun `ok tunes typed digits on a film channel before it pauses`() = runTest {
        val p = player()
        var asked = 0
        p.queueKey = { asked++ }
        p.openFilms()
        p.onKey(RemoteKey.digit(5))
        p.onKey(RemoteKey.OK); runCurrent()
        assertEquals(0, asked)
        assertEquals("Mine 5", p.state.value?.channel?.name)
    }

    @Test fun `the film playing shows in the banner and a pause keeps it up`() = runTest {
        val p = player()
        p.openFilms()
        p.onStream("f9", PlaybackState.PLAYING)
        p.queueState("f9", title = "The Long Road · PG", paused = false)
        assertEquals("The Long Road · PG", p.state.value?.title)
        advanceTimeBy(PlaybackController.BANNER_MS + 1)
        assertFalse(p.state.value!!.banner)
        p.queueState("f9", title = "The Long Road · PG", paused = true)
        assertTrue(p.state.value!!.paused)
        assertTrue(p.state.value!!.banner)
        advanceTimeBy(PlaybackController.BANNER_MS * 3)
        assertTrue(p.state.value!!.banner, "paused, the banner stays")
        p.queueState("f9", title = "The Long Road · PG", paused = false)
        advanceTimeBy(PlaybackController.BANNER_MS + 1)
        assertFalse(p.state.value!!.banner)
        // Another channel's word changes nothing here.
        p.queueState("other", title = "Else", paused = true)
        assertEquals("The Long Road · PG", p.state.value?.title)
    }

    @Test fun `an empty film channel says so and plays once a film comes`() = runTest {
        val p = player()
        var asked = 0
        p.queueKey = { asked++ }
        p.openFilms()
        p.queueEmpty("f9", checking = true)
        assertEquals(PlayerStage.EMPTY, p.state.value?.stage)
        assertTrue(p.state.value!!.checking)
        // Nothing to move through: Right and OK do nothing, and are kept from Live TV.
        assertTrue(p.onKey(RemoteKey.RIGHT).handled)
        assertTrue(p.onKey(RemoteKey.OK).handled)
        assertEquals(0, asked)
        // Not No signal after a while: the TV looks again each minute (A2).
        advanceTimeBy(PlaybackController.NO_SIGNAL_AFTER_MS * 2)
        assertEquals(PlayerStage.EMPTY, p.state.value?.stage)
        p.queueEmpty("f9", checking = false)
        assertFalse(p.state.value!!.checking)
        p.onStream("f9", PlaybackState.PLAYING)
        assertEquals(PlayerStage.PLAYING, p.state.value?.stage)
    }

    @Test fun `word that a film channel has something to play leaves its banner to hide`() = runTest {
        val p = player()
        p.openFilms()
        p.onStream("f9", PlaybackState.PLAYING)
        assertTrue(p.state.value!!.banner)
        // The app says so each time what plays changes; none of it is news to the banner.
        p.queueEmpty("f9", checking = null)
        p.queueState("f9", title = "The Long Road", paused = false)
        p.queueEmpty("f9", checking = null)
        advanceTimeBy(PlaybackController.BANNER_MS + 1)
        assertFalse(p.state.value!!.banner)
        assertEquals(PlayerStage.PLAYING, p.state.value?.stage)
    }

    @Test fun `a film found after an empty spell turns to no signal if it never plays`() = runTest {
        val p = player()
        p.openFilms()
        p.queueEmpty("f9", checking = true)
        advanceTimeBy(PlaybackController.NO_SIGNAL_AFTER_MS * 2)
        p.queueEmpty("f9", checking = null)
        assertEquals(PlayerStage.LOADING, p.state.value?.stage)
        advanceTimeBy(PlaybackController.NO_SIGNAL_AFTER_MS + 1)
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage)
    }

    @Test fun `word of the film while it loads keeps the no signal timer`() = runTest {
        val p = player()
        p.openFilms()
        p.queueEmpty("f9", checking = null)
        p.queueState("f9", title = "The Long Road", paused = false)
        advanceTimeBy(PlaybackController.NO_SIGNAL_AFTER_MS + 1)
        assertEquals(PlayerStage.NO_SIGNAL, p.state.value?.stage)
    }
}
