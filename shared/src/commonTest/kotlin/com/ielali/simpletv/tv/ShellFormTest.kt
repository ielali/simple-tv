package com.ielali.simpletv.tv

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Add subscription typed on the TV (M7 slice 3), as the shell routes the remote to it. */
class ShellFormTest {

    private fun TestScope.rig(): Pair<ShellController, TvForm> {
        val form = TvForm(backgroundScope, newToken = { "t" }, submit = { _, _ -> null })
        return ShellController(form = form) to form
    }

    private fun ShellController.toAddSubscription() {
        repeat(Tab.entries.size) { onKey(RemoteKey.RIGHT, rtl = false) }
        onKey(RemoteKey.DOWN, rtl = false)
        while (state.value.settingsItem != SettingsItem.ADD_SUBSCRIPTION) onKey(RemoteKey.DOWN, rtl = false)
    }

    @Test fun `Settings has Add subscription only with a form`() = runTest {
        assertEquals(listOf(SettingsItem.TV_MODE), ShellController().settingsItems)
        assertEquals(listOf(SettingsItem.TV_MODE, SettingsItem.ADD_SUBSCRIPTION), rig().first.settingsItems)
    }

    @Test fun `OK on Add subscription opens the form and it takes the keys`() = runTest {
        val (shell, form) = rig()
        shell.toAddSubscription()
        shell.onKey(RemoteKey.OK, rtl = false)
        assertEquals(FormKind.ADD_SUBSCRIPTION, form.state.value?.kind)
        shell.onKey(RemoteKey.DOWN, rtl = false)
        assertEquals(1, form.state.value!!.focus)
        assertEquals(SettingsItem.ADD_SUBSCRIPTION, shell.state.value.settingsItem)
        // A number tunes nothing while the form is open.
        assertTrue(shell.onKey(RemoteKey.DIGIT_4, rtl = false).handled)
        assertEquals(Tab.SETTINGS, shell.state.value.tab)
        // Volume and the rest go on to the system (A1).
        assertFalse(shell.onKey(null, rtl = false).handled)
    }

    @Test fun `BACK closes the form and Settings is as it was`() = runTest {
        val (shell, form) = rig()
        shell.toAddSubscription()
        shell.onKey(RemoteKey.OK, rtl = false)
        shell.onKey(RemoteKey.BACK, rtl = false)
        assertNull(form.state.value)
        assertEquals(ShellFocus.CONTENT, shell.state.value.focus)
        assertEquals(SettingsItem.ADD_SUBSCRIPTION, shell.state.value.settingsItem)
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

    @Test fun `reset closes an open form`() = runTest {
        val (shell, form) = rig()
        shell.toAddSubscription()
        shell.onKey(RemoteKey.OK, rtl = false)
        shell.reset()
        assertNull(form.state.value)
    }
}
