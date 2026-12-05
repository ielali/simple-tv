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
}
