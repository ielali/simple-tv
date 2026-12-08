package com.ielali.simpletv.tv

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Full mode's Settings screen (M7 slice 4, board Settings) as the shell routes the remote to it. */
class ShellSettingsTest {

    private class Rig(val shell: ShellController, val pad: PinPad, val settings: SettingsController) {
        var language = ""
        var pageOn = true
    }

    private fun TestScope.rig(): Rig {
        lateinit var r: Rig
        val pad = PinPad(
            backgroundScope, clock = { 0L }, pinSet = { true }, lockedUntil = { 0L },
            verify = { PinVerdict.Ok }, onUnlock = {}, change = { _, _ -> PinChange.Done },
        )
        val settings = SettingsController(
            backgroundScope, language = { r.language }, setLanguage = { r.language = it },
            pageOn = { r.pageOn }, setPage = { r.pageOn = it; null },
        )
        val form = TvForm(backgroundScope, newToken = { "t" }, submit = { _, _ -> null })
        r = Rig(ShellController(pad = pad, reveal = HiddenReveal(), form = form, settings = settings), pad, settings)
        return r
    }

    private fun ShellController.press(vararg keys: RemoteKey, rtl: Boolean = false) = keys.map { onKey(it, rtl) }.last()

    /** The tab row to Settings, then down to [item]. */
    private fun Rig.to(item: SettingsItem) {
        repeat(Tab.entries.size) { shell.press(RemoteKey.RIGHT) }
        shell.press(RemoteKey.DOWN)
        while (shell.state.value.settingsItem != item) shell.press(RemoteKey.DOWN)
    }

    @Test fun `the board's sections in order and focus lands on the first`() = runTest {
        val r = rig()
        assertEquals(
            listOf(
                SettingsItem.SUBSCRIPTIONS, SettingsItem.LANGUAGE, SettingsItem.TV_MODE, SettingsItem.PIN,
                SettingsItem.SETUP_PAGE, SettingsItem.HIDDEN_CATEGORIES, SettingsItem.ABOUT,
            ),
            r.shell.settingsItems,
        )
        repeat(Tab.entries.size) { r.shell.press(RemoteKey.RIGHT) }
        r.shell.press(RemoteKey.DOWN)
        assertEquals(SettingsItem.SUBSCRIPTIONS, r.shell.state.value.settingsItem)
        // Down stops at About.
        repeat(10) { r.shell.press(RemoteKey.DOWN) }
        assertEquals(SettingsItem.ABOUT, r.shell.state.value.settingsItem)
        assertTrue(r.shell.press(RemoteKey.OK).handled)
    }

    @Test fun `the arrow toward the end side goes into Language's list and BACK comes out`() = runTest {
        val r = rig()
        r.to(SettingsItem.LANGUAGE)
        r.shell.press(RemoteKey.RIGHT)
        assertEquals(SettingsItem.LANGUAGE, r.settings.state.value.list)
        r.shell.press(RemoteKey.DOWN, RemoteKey.OK)
        assertEquals("en", r.language)
        r.shell.press(RemoteKey.BACK)
        assertNull(r.settings.state.value.list)
        assertEquals(ShellFocus.CONTENT, r.shell.state.value.focus)
        r.shell.press(RemoteKey.BACK)
        assertEquals(ShellFocus.TABS, r.shell.state.value.focus)
    }

    @Test fun `right to left the end side is the left arrow`() = runTest {
        val r = rig()
        repeat(Tab.entries.size) { r.shell.press(RemoteKey.LEFT, rtl = true) }
        r.shell.press(RemoteKey.DOWN, RemoteKey.DOWN, rtl = true)
        assertEquals(SettingsItem.LANGUAGE, r.shell.state.value.settingsItem)
        r.shell.press(RemoteKey.RIGHT, rtl = true)
        assertNull(r.settings.state.value.list)
        r.shell.press(RemoteKey.LEFT, rtl = true)
        assertEquals(SettingsItem.LANGUAGE, r.settings.state.value.list)
    }

    @Test fun `OK on PIN opens the pad to change it`() = runTest {
        val r = rig()
        r.to(SettingsItem.PIN)
        r.shell.press(RemoteKey.OK)
        assertEquals(PinStep.CURRENT, r.pad.state.value!!.step)
        // The pad has the keys: a number types, and BACK closes it to the same section.
        r.shell.press(RemoteKey.BACK)
        assertFalse(r.pad.isOpen)
        assertEquals(SettingsItem.PIN, r.shell.state.value.settingsItem)
    }

    @Test fun `Hidden categories still opens the pad to show them`() = runTest {
        val r = rig()
        r.to(SettingsItem.HIDDEN_CATEGORIES)
        r.shell.press(RemoteKey.OK)
        assertEquals(PinStep.UNLOCK, r.pad.state.value!!.step)
    }

    @Test fun `the setup page goes off after its confirmation and on with one OK`() = runTest {
        val r = rig()
        r.to(SettingsItem.SETUP_PAGE)
        r.shell.press(RemoteKey.OK)
        assertTrue(r.settings.state.value.confirmOff)
        // The confirmation has the keys: down does not move the sections.
        r.shell.press(RemoteKey.DOWN)
        assertEquals(SettingsItem.SETUP_PAGE, r.shell.state.value.settingsItem)
        r.shell.press(RemoteKey.RIGHT, RemoteKey.OK)
        runCurrent()
        assertFalse(r.pageOn)
        r.shell.press(RemoteKey.OK)
        runCurrent()
        assertTrue(r.pageOn)
    }

    @Test fun `TV mode opens the same dialog as before`() = runTest {
        val r = rig()
        r.to(SettingsItem.TV_MODE)
        r.shell.press(RemoteKey.OK)
        assertEquals(ModeDialog(focused = com.ielali.simpletv.data.TvMode.FULL), r.shell.state.value.modeDialog)
    }

    @Test fun `a tap on a section acts as OK on it`() = runTest {
        val r = rig()
        r.shell.openSettingsItem(SettingsItem.SETUP_PAGE)
        assertTrue(r.settings.state.value.confirmOff)
        r.settings.tapConfirm(SettingsState.KEEP_ON)
        r.shell.openSettingsItem(SettingsItem.PIN)
        assertTrue(r.pad.isOpen)
    }

    @Test fun `BACK to the tab row drops the confirmation and its message`() = runTest {
        val r = rig()
        r.to(SettingsItem.SETUP_PAGE)
        r.shell.press(RemoteKey.OK)
        assertTrue(r.settings.state.value.confirmOff)
        // BACK from the confirmation keeps the page on; BACK again leaves for the tab row.
        r.shell.press(RemoteKey.BACK)
        assertFalse(r.settings.isOpen)
        r.settings.enter(SettingsItem.LANGUAGE)
        r.shell.press(RemoteKey.BACK, RemoteKey.BACK)
        assertEquals(ShellFocus.TABS, r.shell.state.value.focus)
        assertFalse(r.settings.isOpen)
    }

    @Test fun `Settings opens again on its first section with nothing left open`() = runTest {
        val r = rig()
        r.to(SettingsItem.SETUP_PAGE)
        r.shell.press(RemoteKey.OK)
        r.shell.selectTab(Tab.LIVE)
        assertFalse(r.settings.isOpen)
        r.shell.selectTab(Tab.SETTINGS)
        assertEquals(SettingsItem.SUBSCRIPTIONS, r.shell.state.value.settingsItem)
        r.shell.press(RemoteKey.DOWN)
        assertEquals(SettingsItem.SUBSCRIPTIONS, r.shell.state.value.settingsItem)
        assertFalse(r.settings.isOpen)
    }

    @Test fun `a held key in a list is the list's on every repeat`() = runTest {
        val r = rig()
        r.to(SettingsItem.LANGUAGE)
        r.shell.press(RemoteKey.RIGHT)
        assertTrue(r.shell.onKey(RemoteKey.MENU, rtl = false).handled)
        assertTrue(r.shell.onKey(RemoteKey.MENU, rtl = false, repeat = true).handled)
        assertTrue(r.shell.onKey(RemoteKey.CHANNEL_UP, rtl = false, repeat = true).handled)
    }

    @Test fun `State-expired's Subscriptions opens Settings in Subscriptions' list`() = runTest {
        val pad = PinPad(
            backgroundScope, clock = { 0L }, pinSet = { true }, lockedUntil = { 0L },
            verify = { PinVerdict.Ok }, onUnlock = {}, change = { _, _ -> PinChange.Done },
        )
        val settings = SettingsController(backgroundScope, language = { "" }, setLanguage = {}, pageOn = { true }, setPage = { null })
        val form = TvForm(backgroundScope, newToken = { "t" }, submit = { _, _ -> null })
        val none = object : LibraryData {
            override suspend fun sources(type: com.ielali.simpletv.data.CatalogType) = emptyList<LibrarySource>()
            override suspend fun rows(source: LibrarySource, type: com.ielali.simpletv.data.CatalogType) = LibraryRows(emptyList(), false)
            override suspend fun page(source: LibrarySource, type: com.ielali.simpletv.data.CatalogType, row: LibraryRow, offset: Int, limit: Int) =
                LibraryPage(0, offset, emptyList())
        }
        val films = LibraryController(backgroundScope, none, com.ielali.simpletv.data.CatalogType.FILM)
        val shell = ShellController(pad = pad, reveal = HiddenReveal(), films = films, form = form, settings = settings)
        films.openSubscriptions()
        assertEquals(Tab.SETTINGS, shell.state.value.tab)
        assertEquals(SettingsItem.SUBSCRIPTIONS, shell.state.value.settingsItem)
        assertEquals(SettingsItem.SUBSCRIPTIONS, settings.state.value.list)
    }
}
