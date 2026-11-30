package com.ielali.simpletv.tv

import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.tv.ChannelListNav.Step
import kotlin.test.Test
import kotlin.test.assertEquals

class ChannelListNavTest {

    private fun ch(n: Int) = Channel(id = "c$n", number = n, name = "TV $n", url = "http://x/$n")
    private val sorted = (1..12).map(::ch)

    @Test
    fun `opens on the channel being watched or else the first`() {
        assertEquals(4, ChannelListNav.start(ch(5), sorted))
        assertEquals(0, ChannelListNav.start(null, sorted))
        assertEquals(0, ChannelListNav.start(ch(99), sorted))
    }

    @Test
    fun `up and down move one row and wrap round`() {
        assertEquals(Step.Highlight(4), ChannelListNav.onKey(RemoteKey.DOWN, 3, 12, 5))
        assertEquals(Step.Highlight(0), ChannelListNav.onKey(RemoteKey.DOWN, 11, 12, 5))
        assertEquals(Step.Highlight(11), ChannelListNav.onKey(RemoteKey.UP, 0, 12, 5))
    }

    @Test
    fun `channel keys and left right move a page and stop at the ends before wrapping`() {
        assertEquals(Step.Highlight(8), ChannelListNav.onKey(RemoteKey.CHANNEL_DOWN, 3, 12, 5))
        assertEquals(Step.Highlight(11), ChannelListNav.onKey(RemoteKey.RIGHT, 8, 12, 5))
        assertEquals(Step.Highlight(0), ChannelListNav.onKey(RemoteKey.PAGE_DOWN, 11, 12, 5))
        assertEquals(Step.Highlight(0), ChannelListNav.onKey(RemoteKey.CHANNEL_UP, 3, 12, 5))
        assertEquals(Step.Highlight(11), ChannelListNav.onKey(RemoteKey.LEFT, 0, 12, 5))
    }

    @Test
    fun `ok watches and back closes and digits start typing a number`() {
        // ENTER and NUMPAD_ENTER are OK, and the numpad's digits are digits (RemoteKeys, checked in the app).
        assertEquals(Step.Watch(6), ChannelListNav.onKey(RemoteKey.OK, 6, 12, 5))
        assertEquals(Step.Close, ChannelListNav.onKey(RemoteKey.BACK, 6, 12, 5))
        assertEquals(Step.Digit(7), ChannelListNav.onKey(RemoteKey.digit(7), 6, 12, 5))
        assertEquals(Step.Digit(3), ChannelListNav.onKey(RemoteKey.digit(3), 6, 12, 5))
    }

    @Test
    fun `other keys pass through and media keys do nothing behind the list`() {
        // Volume and power have no RemoteKey, so they never get here (RemoteKeysEquivalenceTest in the app).
        assertEquals(Step.Pass, ChannelListNav.onKey(RemoteKey.MENU, 6, 12, 5))
        assertEquals(Step.Pass, ChannelListNav.onKey(RemoteKey.HOME, 6, 12, 5))
        assertEquals(Step.Ignore, ChannelListNav.onKey(RemoteKey.PLAY_PAUSE, 6, 12, 5))
        assertEquals(Step.Close, ChannelListNav.onKey(RemoteKey.DOWN, 0, 0, 5))
    }

    @Test
    fun `the highlighted row sits in the middle of the window where it can`() {
        assertEquals(0, ChannelListNav.windowStart(1, 12, 5))
        assertEquals(4, ChannelListNav.windowStart(6, 12, 5))
        assertEquals(7, ChannelListNav.windowStart(11, 12, 5))
        assertEquals(0, ChannelListNav.windowStart(3, 4, 5))
    }
}
