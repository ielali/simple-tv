package com.ielali.simpletv.tv

import com.ielali.simpletv.data.TvMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShellControllerTest {

    private fun shell() = ShellController()
    private fun ShellController.press(vararg keys: RemoteKey, rtl: Boolean = false): ShellResult =
        keys.map { onKey(it, rtl) }.last()

    @Test
    fun `Full mode opens on Live TV with the tab row focused`() {
        val s = shell().state.value
        assertEquals(Tab.LIVE, s.tab)
        assertEquals(ShellFocus.TABS, s.focus)
        assertNull(s.modeDialog)
    }

    @Test
    fun `right and left move along the tabs and stop at the ends`() {
        val c = shell()
        c.press(RemoteKey.LEFT)
        assertEquals(Tab.LIVE, c.state.value.tab)
        c.press(RemoteKey.RIGHT, RemoteKey.RIGHT)
        assertEquals(Tab.FILMS, c.state.value.tab)
        repeat(10) { c.press(RemoteKey.RIGHT) }
        assertEquals(Tab.SETTINGS, c.state.value.tab)
    }

    @Test
    fun `right to left the arrows mirror`() {
        val c = shell()
        c.press(RemoteKey.LEFT, rtl = true)
        assertEquals(Tab.GUIDE, c.state.value.tab)
        c.press(RemoteKey.RIGHT, rtl = true)
        assertEquals(Tab.LIVE, c.state.value.tab)
    }

    @Test
    fun `BACK on another tab goes to Live TV and on Live TV leaves Telly`() {
        val c = shell()
        c.press(RemoteKey.RIGHT, RemoteKey.RIGHT)
        assertEquals(ShellResult(true), c.press(RemoteKey.BACK))
        assertEquals(Tab.LIVE, c.state.value.tab)
        assertEquals(ShellResult(true, ShellAction.EXIT), c.press(RemoteKey.BACK))
    }

    @Test
    fun `tabs with nothing to focus yet keep focus on the tab row`() {
        val c = shell()
        c.press(RemoteKey.RIGHT) // Guide: arrives in M6
        c.press(RemoteKey.DOWN)
        assertEquals(ShellFocus.TABS, c.state.value.focus)
    }

    @Test
    fun `down into Settings and up or BACK back to the tab row`() {
        val c = shell()
        repeat(5) { c.press(RemoteKey.RIGHT) }
        c.press(RemoteKey.DOWN)
        assertEquals(ShellFocus.CONTENT, c.state.value.focus)
        assertEquals(SettingsItem.TV_MODE, c.state.value.settingsItem)
        c.press(RemoteKey.UP)
        assertEquals(ShellFocus.TABS, c.state.value.focus)
        c.press(RemoteKey.OK)
        assertEquals(ShellFocus.CONTENT, c.state.value.focus)
        c.press(RemoteKey.BACK)
        assertEquals(ShellFocus.TABS, c.state.value.focus)
        assertEquals(Tab.SETTINGS, c.state.value.tab)
    }

    @Test
    fun `TV mode opens on the current mode and choosing it again just closes`() {
        val c = shell()
        repeat(5) { c.press(RemoteKey.RIGHT) }
        c.press(RemoteKey.DOWN, RemoteKey.OK)
        assertEquals(ModeDialog(focused = TvMode.FULL), c.state.value.modeDialog)
        assertEquals(ShellResult(true), c.press(RemoteKey.OK))
        assertNull(c.state.value.modeDialog)
        assertEquals(ShellFocus.CONTENT, c.state.value.focus)
    }

    @Test
    fun `Simple needs a second OK and then switches`() {
        val c = shell()
        repeat(5) { c.press(RemoteKey.RIGHT) }
        c.press(RemoteKey.DOWN, RemoteKey.OK, RemoteKey.RIGHT)
        assertEquals(ModeDialog(focused = TvMode.SIMPLE), c.state.value.modeDialog)
        assertEquals(ShellResult(true), c.press(RemoteKey.OK))
        assertEquals(ModeDialog(focused = TvMode.SIMPLE, confirming = true), c.state.value.modeDialog)
        assertEquals(ShellResult(true, ShellAction.SWITCH_TO_SIMPLE), c.press(RemoteKey.OK))
        assertNull(c.state.value.modeDialog)
    }

    @Test
    fun `BACK in the dialog steps back one level at a time`() {
        val c = shell()
        repeat(5) { c.press(RemoteKey.RIGHT) }
        c.press(RemoteKey.DOWN, RemoteKey.OK, RemoteKey.RIGHT, RemoteKey.OK)
        c.press(RemoteKey.BACK)
        assertEquals(ModeDialog(focused = TvMode.SIMPLE), c.state.value.modeDialog)
        c.press(RemoteKey.BACK)
        assertNull(c.state.value.modeDialog)
        assertEquals(ShellFocus.CONTENT, c.state.value.focus)
    }

    @Test
    fun `moving off Simple cancels the confirmation`() {
        val c = shell()
        repeat(5) { c.press(RemoteKey.RIGHT) }
        c.press(RemoteKey.DOWN, RemoteKey.OK, RemoteKey.RIGHT, RemoteKey.OK, RemoteKey.LEFT)
        assertEquals(ModeDialog(focused = TvMode.FULL), c.state.value.modeDialog)
    }

    @Test
    fun `the dialog keeps every remote key while it is open`() {
        val c = shell()
        repeat(5) { c.press(RemoteKey.RIGHT) }
        c.press(RemoteKey.DOWN, RemoteKey.OK)
        assertTrue(c.onKey(RemoteKey.CHANNEL_UP, rtl = false).handled)
        assertTrue(c.onKey(RemoteKey.digit(3), rtl = false).handled)
        assertEquals(ModeDialog(focused = TvMode.FULL), c.state.value.modeDialog)
    }

    @Test
    fun `keys the shell has no use for go to the system`() {
        val c = shell()
        assertFalse(c.onKey(null, rtl = false).handled)
        assertFalse(c.onKey(RemoteKey.MENU, rtl = false).handled)
        assertFalse(c.onKey(RemoteKey.digit(4), rtl = false).handled)
    }

    private fun ShellController.openModeDialog() {
        repeat(5) { onKey(RemoteKey.RIGHT, rtl = false) }
        onKey(RemoteKey.DOWN, rtl = false); onKey(RemoteKey.OK, rtl = false)
    }

    @Test
    fun `holding OK on Simple does not pass the confirmation`() {
        val c = shell()
        c.openModeDialog()
        c.press(RemoteKey.RIGHT, RemoteKey.OK)
        repeat(5) { assertEquals(ShellResult(true), c.onKey(RemoteKey.OK, rtl = false, repeat = true)) }
        assertEquals(ModeDialog(focused = TvMode.SIMPLE, confirming = true), c.state.value.modeDialog)
    }

    @Test
    fun `holding BACK steps back once`() {
        val c = shell()
        repeat(5) { c.press(RemoteKey.RIGHT) }
        c.press(RemoteKey.DOWN, RemoteKey.BACK)
        repeat(5) { assertEquals(ShellResult(true), c.onKey(RemoteKey.BACK, rtl = false, repeat = true)) }
        assertEquals(Tab.SETTINGS, c.state.value.tab)
        assertEquals(ShellFocus.TABS, c.state.value.focus)
    }

    @Test
    fun `held arrows keep moving`() {
        val c = shell()
        repeat(3) { c.onKey(RemoteKey.RIGHT, rtl = false, repeat = true) }
        assertEquals(Tab.SERIES, c.state.value.tab)
    }

    @Test
    fun `in Arabic the dialog's arrows mirror`() {
        val c = shell()
        repeat(5) { c.press(RemoteKey.LEFT, rtl = true) }
        c.press(RemoteKey.DOWN, RemoteKey.OK, rtl = true)
        c.press(RemoteKey.LEFT, rtl = true)
        assertEquals(ModeDialog(focused = TvMode.SIMPLE), c.state.value.modeDialog)
        c.press(RemoteKey.RIGHT, rtl = true)
        assertEquals(ModeDialog(focused = TvMode.FULL), c.state.value.modeDialog)
    }

    @Test
    fun `reset lands on Live TV again`() {
        val c = shell()
        c.openModeDialog()
        c.reset()
        assertEquals(ShellState(), c.state.value)
    }

    @Test
    fun `a switch that did not save brings the dialog back saying so`() {
        val c = shell()
        c.openModeDialog()
        c.press(RemoteKey.RIGHT, RemoteKey.OK, RemoteKey.OK)
        c.switchFailed()
        assertEquals(ModeDialog(focused = TvMode.SIMPLE, failed = true), c.state.value.modeDialog)
        // Moving off clears the message.
        c.press(RemoteKey.LEFT)
        assertEquals(ModeDialog(focused = TvMode.FULL), c.state.value.modeDialog)
    }

    @Test
    fun `touch actions open tabs and Settings and the modes as the remote does`() {
        val c = shell()
        c.selectTab(Tab.FILMS)
        assertEquals(Tab.FILMS, c.state.value.tab)
        c.openSettingsItem(SettingsItem.TV_MODE)
        assertEquals(Tab.SETTINGS, c.state.value.tab)
        assertEquals(ModeDialog(focused = TvMode.FULL), c.state.value.modeDialog)
        assertEquals(ShellResult(true), c.chooseMode(TvMode.SIMPLE))
        assertEquals(ModeDialog(focused = TvMode.SIMPLE, confirming = true), c.state.value.modeDialog)
        assertEquals(ShellResult(true, ShellAction.SWITCH_TO_SIMPLE), c.chooseMode(TvMode.SIMPLE))
        c.openSettingsItem(SettingsItem.TV_MODE)
        assertEquals(ShellResult(true), c.chooseMode(TvMode.FULL))
        assertNull(c.state.value.modeDialog)
    }

    @Test
    fun `volume and mute and power reach the system from Settings and from the dialog`() {
        val c = shell()
        repeat(5) { c.press(RemoteKey.RIGHT) }
        c.press(RemoteKey.DOWN)
        assertFalse(c.onKey(null, rtl = false).handled)
        c.press(RemoteKey.OK)
        assertFalse(c.onKey(null, rtl = false).handled)
        assertFalse(c.onKey(null, rtl = false, repeat = true).handled)
    }

    @Test
    fun `pressing toward Simple again keeps its confirmation`() {
        val c = shell()
        c.openModeDialog()
        c.press(RemoteKey.RIGHT, RemoteKey.OK, RemoteKey.RIGHT)
        assertEquals(ModeDialog(focused = TvMode.SIMPLE, confirming = true), c.state.value.modeDialog)
    }
}
