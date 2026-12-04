package com.ielali.simpletv.tv

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Settings' Hidden categories row and the PIN pad over the shell (M4). */
class ShellPinTest {

    private object Data : LiveData {
        private val mine = (1..3).map { LiveChannel("m$it", "Mine $it", number = it, lineupId = "l$it") }
        override suspend fun mine() = mine
        override suspend fun sources() = listOf(LiveSource("mine", SourceKind.MINE, "My channels", 3))
        override suspend fun categories(source: LiveSource) = listOf(LiveCategory("mine", "", 3, CategoryKind.MINE))
        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int) =
            LivePage(3, offset, mine.drop(offset).take(limit))
    }

    private class Rig(val shell: ShellController, val live: LiveController, val pad: PinPad, val reveal: HiddenReveal)

    private fun TestScope.rig(pin: String? = "2468"): Rig {
        val live = LiveController(backgroundScope, Data)
        live.refreshMine(); runCurrent()
        val reveal = HiddenReveal()
        val pad = PinPad(
            backgroundScope, clock = { testScheduler.currentTime }, pinSet = { pin != null }, lockedUntil = { 0L },
            verify = { if (it == pin) PinVerdict.Ok else PinVerdict.Wrong(4) }, onUnlock = reveal::show,
        )
        return Rig(ShellController(live, pad, reveal), live, pad, reveal)
    }

    private fun ShellController.press(vararg keys: RemoteKey): ShellResult = keys.map { onKey(it, rtl = false) }.last()

    /** The tab row to Settings, down into its list, down to Hidden categories. */
    private fun Rig.toHiddenRow() {
        repeat(Tab.entries.size) { shell.press(RemoteKey.RIGHT) }
        shell.press(RemoteKey.DOWN, RemoteKey.DOWN)
        assertEquals(SettingsItem.HIDDEN_CATEGORIES, shell.state.value.settingsItem)
    }

    @Test fun `OK on Hidden categories opens the pad - and the right PIN shows them`() = runTest {
        val r = rig()
        r.toHiddenRow()
        r.shell.press(RemoteKey.OK)
        assertTrue(r.pad.isOpen)
        "2468".forEach { r.shell.press(RemoteKey.DIGITS[it - '0']) }
        // OK is right of 0, under 9: from 5, down twice and right.
        r.shell.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT, RemoteKey.OK); runCurrent()
        assertTrue(r.reveal.shown.value)
        assertFalse(r.pad.isOpen)
    }

    @Test fun `number keys type into the pad and tune nothing`() = runTest {
        val r = rig()
        r.toHiddenRow()
        r.shell.press(RemoteKey.OK)
        r.shell.press(RemoteKey.DIGIT_2)
        assertEquals(1, r.pad.state.value!!.digits)
        // Past the tuner's wait: still nothing tuned.
        testScheduler.advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS * 2); runCurrent()
        assertEquals(Tab.SETTINGS, r.shell.state.value.tab)
        assertNull(r.live.player.state.value)
        assertTrue(r.pad.isOpen)
    }

    @Test fun `a number typed just before the pad opens never tunes over it`() = runTest {
        val r = rig()
        repeat(Tab.entries.size) { r.shell.press(RemoteKey.RIGHT) }
        r.shell.press(RemoteKey.DOWN)
        r.live.player.digit(2)
        r.shell.press(RemoteKey.DOWN, RemoteKey.OK)
        assertTrue(r.pad.isOpen)
        testScheduler.advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS * 2); runCurrent()
        assertNull(r.live.player.state.value)
        assertTrue(r.pad.isOpen)
    }

    @Test fun `the right PIN shows the hidden category in Live TV - and hiding takes it away`() = runTest {
        val reveal = HiddenReveal()
        val data = object : LiveData {
            override suspend fun mine() = emptyList<LiveChannel>()
            override suspend fun sources() = listOf(LiveSource("p", SourceKind.SUBSCRIPTION, "Night", 6, 2, hidden = !reveal.shown.value))
            override suspend fun categories(source: LiveSource) =
                listOf(LiveCategory("Family", "Family", 3)) + if (reveal.shown.value) listOf(LiveCategory("Adults only", "Adults only", 3)) else emptyList()
            override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int) =
                LivePage(3, offset, (1..3).map { LiveChannel("${category.id}$it", "${category.id} $it", providerId = "p", itemId = "${category.id}$it") })
        }
        val live = LiveController(backgroundScope, data)
        live.refreshMine(); runCurrent()
        val pad = PinPad(
            backgroundScope, clock = { testScheduler.currentTime }, pinSet = { true }, lockedUntil = { 0L },
            verify = { if (it == "2468") PinVerdict.Ok else PinVerdict.Wrong(4) }, onUnlock = reveal::show,
        )
        val shell = ShellController(live, pad, reveal)
        // Into Live TV: the Browse card at the end of the empty My channels opens the lone source's categories.
        shell.press(RemoteKey.DOWN, RemoteKey.OK); runCurrent()
        assertEquals(listOf("Family"), live.state.value.browse!!.categories.map { it.id })
        shell.openSettingsItem(SettingsItem.HIDDEN_CATEGORIES)
        "2468".forEach { shell.press(RemoteKey.DIGITS[it - '0']) }
        pad.press(PinPad.OK); runCurrent()
        // As the app does on each change of the reveal (ShellViewModel).
        live.refreshCategories(); runCurrent()
        assertEquals(listOf("Family", "Adults only"), live.state.value.browse!!.categories.map { it.id })
        reveal.pinChanged()
        live.refreshCategories(); runCurrent()
        assertEquals(listOf("Family"), live.state.value.browse!!.categories.map { it.id })
    }

    @Test fun `BACK closes the pad and leaves Settings where it was`() = runTest {
        val r = rig()
        r.toHiddenRow()
        r.shell.press(RemoteKey.OK, RemoteKey.BACK)
        assertFalse(r.pad.isOpen)
        assertEquals(ShellFocus.CONTENT, r.shell.state.value.focus)
        assertEquals(SettingsItem.HIDDEN_CATEGORIES, r.shell.state.value.settingsItem)
        assertFalse(r.reveal.shown.value)
    }

    @Test fun `once shown - OK hides them again without the PIN`() = runTest {
        val r = rig()
        r.reveal.show()
        r.toHiddenRow()
        r.shell.press(RemoteKey.OK)
        assertFalse(r.pad.isOpen)
        assertFalse(r.reveal.shown.value)
    }

    @Test fun `up through Settings' rows reaches the tab row`() = runTest {
        val r = rig()
        r.toHiddenRow()
        r.shell.press(RemoteKey.UP)
        assertEquals(SettingsItem.TV_MODE, r.shell.state.value.settingsItem)
        r.shell.press(RemoteKey.UP)
        assertEquals(ShellFocus.TABS, r.shell.state.value.focus)
    }

    @Test fun `a tap on the row opens the pad`() = runTest {
        val r = rig()
        r.shell.openSettingsItem(SettingsItem.HIDDEN_CATEGORIES)
        assertTrue(r.pad.isOpen)
        assertEquals(Tab.SETTINGS, r.shell.state.value.tab)
    }

    @Test fun `Full mode opening again closes the pad`() = runTest {
        val r = rig()
        r.toHiddenRow()
        r.shell.press(RemoteKey.OK)
        r.shell.reset()
        assertFalse(r.pad.isOpen)
    }

    @Test fun `without a pad Settings has only the TV mode`() = runTest {
        val s = ShellController()
        assertEquals(listOf(SettingsItem.TV_MODE), s.settingsItems)
    }
}
