package com.ielali.simpletv.tv

import com.ielali.simpletv.guard.ButtonRoles
import com.ielali.simpletv.player.QueueKeys
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScreenKeysTest {

    @Test
    fun `number keys know their digit`() {
        (0..9).forEach { assertEquals(it, RemoteKey.digit(it).digit) }
        assertNull(RemoteKey.OK.digit)
        assertNull(RemoteKey.CHANNEL_UP.digit)
    }

    @Test
    fun `the screen always keeps the channel keys and never a key without a name`() {
        listOf(RemoteKey.digit(5), RemoteKey.CHANNEL_UP, RemoteKey.UP, RemoteKey.OK, RemoteKey.BACK, RemoteKey.MENU).forEach {
            assertTrue(ScreenKeys.handles(it, hasRole = false, listOpen = false, movesWithin = false), "$it")
        }
        assertFalse(ScreenKeys.handles(null, hasRole = false, listOpen = true, movesWithin = true))
        assertTrue(ScreenKeys.handles(null, hasRole = true, listOpen = false, movesWithin = false), "a caregiver's button")
    }

    @Test
    fun `left and right and media keys only while the list is open or a film channel plays`() {
        for (key in listOf(RemoteKey.LEFT, RemoteKey.RIGHT, RemoteKey.PLAY_PAUSE, RemoteKey.REWIND)) {
            assertFalse(ScreenKeys.handles(key, hasRole = false, listOpen = false, movesWithin = false), "$key")
            assertTrue(ScreenKeys.handles(key, hasRole = false, listOpen = true, movesWithin = false), "$key in the list")
            assertTrue(ScreenKeys.handles(key, hasRole = false, listOpen = false, movesWithin = true), "$key on a film")
        }
        // HOME and TV are the guard's to handle; ESCAPE only closes the list.
        assertFalse(ScreenKeys.handles(RemoteKey.HOME, hasRole = false, listOpen = true, movesWithin = true))
        assertFalse(ScreenKeys.handles(RemoteKey.ESCAPE, hasRole = false, listOpen = false, movesWithin = true))
        assertTrue(ScreenKeys.handles(RemoteKey.ESCAPE, hasRole = false, listOpen = true, movesWithin = false))
    }

    private fun down(
        key: RemoteKey?, role: ButtonRoles.Role? = null, list: Boolean = false, overlay: Boolean = false,
        digits: Boolean = false, film: Boolean = false, playlist: Boolean = false,
    ) = ScreenKeys.onKeyDown(key, role, list, overlay, digits, film, playlist, { 60_000L }, { 0L })

    @Test
    fun `a caregiver's button wins over everything else`() {
        assertEquals(ScreenKeys.KeyDown.ToggleList, down(null, ButtonRoles.Role.CHANNEL_LIST, list = true, overlay = true))
        assertEquals(ScreenKeys.KeyDown.PreviousChannel, down(RemoteKey.OK, ButtonRoles.Role.PREVIOUS_CHANNEL, film = true))
    }

    @Test
    fun `the list then the settings card then film keys then channel control`() {
        assertEquals(ScreenKeys.KeyDown.ListToSettings, down(RemoteKey.SETTINGS, list = true, overlay = true))
        assertEquals(ScreenKeys.KeyDown.ListKey, down(null, list = true))
        assertEquals(ScreenKeys.KeyDown.CloseSettings, down(RemoteKey.BACK, overlay = true))
        assertEquals(ScreenKeys.KeyDown.Swallow, down(RemoteKey.SETTINGS, overlay = true), "settings does not close the card")
        assertEquals(ScreenKeys.KeyDown.Film(QueueKeys.Action.RESTART), down(RemoteKey.LEFT, film = true))
        assertEquals(ScreenKeys.KeyDown.Playlist(QueueKeys.Action.PREVIOUS), down(RemoteKey.LEFT, playlist = true))
        assertEquals(ScreenKeys.KeyDown.Remote, down(RemoteKey.OK, film = true, digits = true), "typed digits tune on OK")
        assertEquals(ScreenKeys.KeyDown.OpenSettings, down(RemoteKey.MENU))
        assertEquals(ScreenKeys.KeyDown.Remote, down(null))
    }

    @Test
    fun `held arrow and channel keys move through the open list only`() {
        assertTrue(ScreenKeys.repeatsInList(RemoteKey.RIGHT, listOpen = true))
        assertFalse(ScreenKeys.repeatsInList(RemoteKey.RIGHT, listOpen = false))
        assertFalse(ScreenKeys.repeatsInList(RemoteKey.OK, listOpen = true))
        assertFalse(ScreenKeys.repeatsInList(null, listOpen = true))
    }

    @Test
    fun `a key with no name closes an empty list and passes a full one`() {
        assertEquals(ChannelListNav.Step.Close, ChannelListNav.onKey(null, 0, 0, 5))
        assertEquals(ChannelListNav.Step.Pass, ChannelListNav.onKey(null, 3, 12, 5))
    }

    @Test
    fun `a caregiver's Menu button is MENU - the settings card and closing it`() {
        assertEquals(RemoteKey.MENU, ScreenKeys.named(null, ButtonRoles.Role.MENU))
        assertEquals(RemoteKey.OK, ScreenKeys.named(RemoteKey.OK, null))
        assertEquals(RemoteKey.INFO, ScreenKeys.named(RemoteKey.INFO, ButtonRoles.Role.CHANNEL_LIST))
        assertEquals(ScreenKeys.KeyDown.OpenSettings, down(null, role = ButtonRoles.Role.MENU))
        assertEquals(ScreenKeys.KeyDown.CloseSettings, down(null, role = ButtonRoles.Role.MENU, overlay = true))
        assertEquals(ScreenKeys.KeyDown.ListToSettings, down(null, role = ButtonRoles.Role.MENU, list = true))
    }
}
