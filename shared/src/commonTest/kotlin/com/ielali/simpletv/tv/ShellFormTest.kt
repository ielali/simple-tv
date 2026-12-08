package com.ielali.simpletv.tv

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Add subscription typed on the TV (M7 slice 3), from Settings' Subscriptions (slice 4). */
class ShellFormTest {

    private fun TestScope.rig(): Pair<ShellController, TvForm> {
        val form = TvForm(backgroundScope, newToken = { "t" }, submit = { _, _ -> null })
        val settings = SettingsController(backgroundScope, language = { "" }, setLanguage = {}, pageOn = { true }, setPage = { null })
        return ShellController(form = form, settings = settings) to form
    }

    /** The tab row to Settings, down into Subscriptions, OK into its list: Add subscription. */
    private fun ShellController.toAddSubscription() {
        repeat(Tab.entries.size) { onKey(RemoteKey.RIGHT, rtl = false) }
        onKey(RemoteKey.DOWN, rtl = false)
        assertEquals(SettingsItem.SUBSCRIPTIONS, state.value.settingsItem)
        onKey(RemoteKey.OK, rtl = false)
        assertEquals(SettingsItem.SUBSCRIPTIONS, settings!!.state.value.list)
    }

    @Test fun `Settings has Subscriptions only with a form`() = runTest {
        val settings = SettingsController(backgroundScope, language = { "" }, setLanguage = {}, pageOn = { true }, setPage = { null })
        assertFalse(SettingsItem.SUBSCRIPTIONS in ShellController(settings = settings).settingsItems)
        assertEquals(SettingsItem.SUBSCRIPTIONS, rig().first.settingsItems.first())
    }

    @Test fun `OK on Add subscription opens the form and it takes the keys`() = runTest {
        val (shell, form) = rig()
        shell.toAddSubscription()
        shell.onKey(RemoteKey.OK, rtl = false)
        assertEquals(FormKind.ADD_SUBSCRIPTION, form.state.value?.kind)
        shell.onKey(RemoteKey.DOWN, rtl = false)
        assertEquals(1, form.state.value!!.focus)
        assertEquals(SettingsItem.SUBSCRIPTIONS, shell.state.value.settingsItem)
        // A number tunes nothing while the form is open.
        assertTrue(shell.onKey(RemoteKey.DIGIT_4, rtl = false).handled)
        assertEquals(Tab.SETTINGS, shell.state.value.tab)
        // Volume and the rest go on to the system (A1).
        assertFalse(shell.onKey(null, rtl = false).handled)
    }

    @Test fun `BACK closes the form and Subscriptions' list is as it was`() = runTest {
        val (shell, form) = rig()
        shell.toAddSubscription()
        shell.onKey(RemoteKey.OK, rtl = false)
        shell.onKey(RemoteKey.BACK, rtl = false)
        assertNull(form.state.value)
        assertEquals(ShellFocus.CONTENT, shell.state.value.focus)
        assertEquals(SettingsItem.SUBSCRIPTIONS, shell.settings!!.state.value.list)
        // BACK again leaves the list for the sections.
        shell.onKey(RemoteKey.BACK, rtl = false)
        assertNull(shell.settings!!.state.value.list)
        assertEquals(ShellFocus.CONTENT, shell.state.value.focus)
    }

    @Test fun `while a field is typed OK is the keyboard's`() = runTest {
        val (shell, form) = rig()
        shell.toAddSubscription()
        shell.onKey(RemoteKey.OK, rtl = false)
        assertTrue(shell.onOkDown())
        shell.onOkUp(rtl = false)
        assertTrue(form.state.value!!.editing)
        assertFalse(shell.onOkDown())
    }

    @Test fun `reset closes an open form and the list`() = runTest {
        val (shell, form) = rig()
        shell.toAddSubscription()
        shell.onKey(RemoteKey.OK, rtl = false)
        shell.reset()
        assertNull(form.state.value)
        assertNull(shell.settings!!.state.value.list)
        assertEquals(SettingsItem.SUBSCRIPTIONS, shell.state.value.settingsItem)
    }

    @Test fun `a tap on Add subscription opens the form`() = runTest {
        val (shell, form) = rig()
        shell.tapSettingsList(SettingsItem.SUBSCRIPTIONS, 0)
        assertEquals(FormKind.ADD_SUBSCRIPTION, form.state.value?.kind)
        assertEquals(Tab.SETTINGS, shell.state.value.tab)
    }
}
