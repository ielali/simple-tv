package com.ielali.simpletv.guard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ButtonRolesTest {

    /** settings.json holds Android key codes; spare buttons the table does not name. */
    private object Keys {
        const val HOME = SavedKeyCodes.HOME
        const val TV = SavedKeyCodes.TV
        const val GUIDE = SavedKeyCodes.GUIDE
        const val INFO = SavedKeyCodes.INFO
        const val FEATURED_APP_1 = SavedKeyCodes.FEATURED_APP_1
        const val BACK = SavedKeyCodes.BACK
        const val DIGIT_0 = SavedKeyCodes.DIGIT_0
        const val DPAD_UP = SavedKeyCodes.DPAD_UP
        const val DPAD_CENTER = SavedKeyCodes.DPAD_CENTER
        const val VOLUME_UP = SavedKeyCodes.VOLUME_UP
        const val MUTE = SavedKeyCodes.MUTE
        const val POWER = SavedKeyCodes.POWER
        const val CHANNEL_UP = SavedKeyCodes.CHANNEL_UP
        const val MENU = SavedKeyCodes.MENU
        const val SETTINGS = SavedKeyCodes.SETTINGS
        const val MEDIA_PLAY_PAUSE = SavedKeyCodes.MEDIA_PLAY_PAUSE
        const val BOOKMARK = 174
        const val PROG_BLUE = 186
    }

    @Test
    fun `live tv and guide and info and spare buttons can take a job`() {
        listOf(Keys.TV, Keys.GUIDE, Keys.INFO, Keys.BOOKMARK, Keys.PROG_BLUE, 1000).forEach {
            assertTrue(ButtonRoles.assignable(it), "key $it")
        }
    }

    @Test
    fun `buttons with a fixed job never take another`() {
        listOf(Keys.HOME, Keys.BACK, Keys.DIGIT_0, Keys.DPAD_UP, Keys.DPAD_CENTER,
            Keys.VOLUME_UP, Keys.MUTE, Keys.POWER, Keys.CHANNEL_UP, Keys.MENU,
            Keys.SETTINGS, Keys.MEDIA_PLAY_PAUSE, 0, -5).forEach {
            assertFalse(ButtonRoles.assignable(it), "key $it")
        }
    }

    @Test
    fun `one job per button with the channel list first and a button with a job is not blocked`() {
        val a = ButtonRoles.sanitize(
            list = listOf(Keys.GUIDE, Keys.TV, Keys.GUIDE, Keys.HOME, Keys.VOLUME_UP),
            previous = listOf(Keys.TV, Keys.BOOKMARK),
            blocked = listOf(Keys.BOOKMARK, 1000, Keys.BACK),
        )
        assertEquals(listOf(Keys.TV, Keys.GUIDE), a.list)
        assertEquals(listOf(Keys.BOOKMARK), a.previous)
        assertEquals(listOf(1000), a.blocked)
    }

    @Test
    fun `the live tv button opens the list out of the box`() {
        assertEquals(ButtonRoles.Role.CHANNEL_LIST, ButtonRoles.roleOf(Keys.TV, ButtonRoles.DEFAULT_LIST, emptyList()))
        assertEquals(ButtonRoles.Role.CHANNEL_LIST, ButtonRoles.roleOf(Keys.GUIDE, ButtonRoles.DEFAULT_LIST, emptyList()))
        assertEquals(ButtonRoles.Role.PREVIOUS_CHANNEL, ButtonRoles.roleOf(174, emptyList(), listOf(174)))
        assertEquals(ButtonRoles.Role.CHANNEL_LIST, ButtonRoles.roleOf(Keys.FEATURED_APP_1, ButtonRoles.DEFAULT_LIST, emptyList()), "the Kogan remote's Live TV button")
        assertNull(ButtonRoles.roleOf(Keys.INFO, ButtonRoles.DEFAULT_LIST, emptyList()))
    }

    @Test
    fun `a spare button can be Menu - list first then previous then menu - one job each`() {
        val a = ButtonRoles.sanitize(
            list = listOf(Keys.TV),
            previous = listOf(Keys.BOOKMARK),
            blocked = listOf(Keys.PROG_BLUE, 1000),
            menu = listOf(Keys.TV, Keys.BOOKMARK, Keys.PROG_BLUE, Keys.MENU, Keys.DPAD_CENTER),
        )
        assertEquals(listOf(Keys.TV), a.list)
        assertEquals(listOf(Keys.BOOKMARK), a.previous)
        assertEquals(listOf(Keys.PROG_BLUE), a.menu)
        assertEquals(listOf(1000), a.blocked)
    }

    @Test
    fun `a Menu button has the MENU role`() {
        assertEquals(ButtonRoles.Role.MENU, ButtonRoles.roleOf(Keys.PROG_BLUE, emptyList(), emptyList(), listOf(Keys.PROG_BLUE)))
        assertNull(ButtonRoles.roleOf(Keys.PROG_BLUE, emptyList(), emptyList(), emptyList()))
    }
}
