package com.ielali.simpletv.tv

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
}
