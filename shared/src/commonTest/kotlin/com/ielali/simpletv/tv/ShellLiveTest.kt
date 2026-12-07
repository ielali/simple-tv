package com.ielali.simpletv.tv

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

/** The shell with Live TV's content in it (slice 4): focus moving between the tab row and Live TV. */
@OptIn(ExperimentalCoroutinesApi::class)
class ShellLiveTest {

    private object Data : LiveData {
        private val mine = (1..3).map { LiveChannel("m$it", "Mine $it", number = it, lineupId = "l$it") }
        private val sub = LiveSource("sub", SourceKind.SUBSCRIPTION, "Sub", 100, 1)
        override suspend fun mine() = mine
        override suspend fun sources() = listOf(LiveSource("mine", SourceKind.MINE, "My channels", 3), sub)
        override suspend fun categories(source: LiveSource) = listOf(LiveCategory("all", "All", 100))
        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int) =
            LivePage(100, offset, (offset until (offset + limit).coerceAtMost(100)).map { LiveChannel("c$it", "Ch $it") })
    }

    private class Rig(val shell: ShellController, val live: LiveController)

    private fun TestScope.rig(): Rig {
        val live = LiveController(backgroundScope, Data)
        live.refreshMine(); runCurrent()
        return Rig(ShellController(live), live)
    }

    private fun ShellController.press(vararg keys: RemoteKey, repeat: Boolean = false): ShellResult =
        keys.map { onKey(it, rtl = false, repeat = repeat) }.last()

    @Test fun `down from the Live TV tab lands on Home`() = runTest {
        val r = rig()
        r.live.startOn("l2")
        r.shell.press(RemoteKey.DOWN)
        assertEquals(ShellFocus.CONTENT, r.shell.state.value.focus)
        assertTrue(r.live.state.value.active)
        assertEquals(1, r.live.state.value.homeFocus)
    }

    @Test fun `up from Home returns to the tab row on Live TV`() = runTest {
        val r = rig()
        // Up from My channels reaches the hero's buttons (M4), then the tab row.
        r.shell.press(RemoteKey.DOWN, RemoteKey.UP, RemoteKey.UP)
        assertEquals(ShellFocus.TABS, r.shell.state.value.focus)
        assertEquals(Tab.LIVE, r.shell.state.value.tab)
        assertFalse(r.live.state.value.active)
    }

    @Test fun `BACK on Home goes to the tab row and then leaves Telly`() = runTest {
        val r = rig()
        r.shell.press(RemoteKey.DOWN)
        assertNull(r.shell.press(RemoteKey.BACK).action)
        assertEquals(ShellFocus.TABS, r.shell.state.value.focus)
        assertEquals(ShellAction.EXIT, r.shell.press(RemoteKey.BACK).action)
    }

    @Test fun `BACK steps back through Categories before reaching the tab row`() = runTest {
        val r = rig()
        r.shell.press(RemoteKey.DOWN, RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.OK)
        runCurrent()
        assertEquals(LiveScreen.CATEGORIES, r.live.state.value.screen)
        r.shell.press(RemoteKey.BACK)
        assertEquals(LiveScreen.HOME, r.live.state.value.screen)
        assertEquals(ShellFocus.CONTENT, r.shell.state.value.focus)
        r.shell.press(RemoteKey.BACK)
        assertEquals(ShellFocus.TABS, r.shell.state.value.focus)
    }

    @Test fun `held channel down pages Live TV's list`() = runTest {
        val r = rig()
        r.shell.press(RemoteKey.DOWN, RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.OK)
        runCurrent()
        r.shell.press(RemoteKey.RIGHT)
        r.shell.press(RemoteKey.CHANNEL_DOWN)
        assertTrue(r.shell.press(RemoteKey.CHANNEL_DOWN, repeat = true).handled)
        assertEquals(12, r.live.state.value.browse?.channel)
    }

    @Test fun `a held BACK on Home stops at the tab row`() = runTest {
        val r = rig()
        r.shell.press(RemoteKey.DOWN, RemoteKey.BACK)
        assertNull(r.shell.press(RemoteKey.BACK, repeat = true).action)
        assertEquals(ShellFocus.TABS, r.shell.state.value.focus)
    }

    @Test fun `reset puts Live TV back on Home`() = runTest {
        val r = rig()
        r.shell.press(RemoteKey.DOWN, RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.OK)
        runCurrent()
        r.shell.reset()
        assertEquals(LiveScreen.HOME, r.live.state.value.screen)
        assertEquals(ShellFocus.TABS, r.shell.state.value.focus)
    }

    @Test fun `a tap in Live TV's content focuses it`() = runTest {
        val r = rig()
        r.shell.selectTab(Tab.SETTINGS)
        r.shell.focusLive()
        assertEquals(Tab.LIVE, r.shell.state.value.tab)
        assertEquals(ShellFocus.CONTENT, r.shell.state.value.focus)
    }

    @Test fun `without Live TV the tab has nothing to focus`() {
        val shell = ShellController()
        shell.press(RemoteKey.DOWN)
        assertEquals(ShellFocus.TABS, shell.state.value.focus)
    }

    @Test fun `a number on another tab tunes My channels full screen`() = runTest {
        val r = rig()
        r.shell.press(RemoteKey.RIGHT, RemoteKey.RIGHT) // Films, on the tab row
        r.shell.press(RemoteKey.DIGIT_2)
        assertEquals(Tab.LIVE, r.shell.state.value.tab)
        assertEquals(ShellFocus.CONTENT, r.shell.state.value.focus)
        r.shell.press(RemoteKey.OK); runCurrent()
        assertEquals("m2", r.live.player.state.value?.channel?.key)
        r.shell.press(RemoteKey.UP); runCurrent()
        assertEquals("m3", r.live.player.state.value?.channel?.key, "up and down go to Live TV's player")
        r.shell.press(RemoteKey.BACK)
        assertNull(r.live.player.state.value)
        assertEquals(2, r.live.state.value.homeFocus)
    }

    @Test fun `a number closes the TV mode dialog and tunes`() = runTest {
        val r = rig()
        r.shell.openSettingsItem(SettingsItem.TV_MODE)
        r.shell.press(RemoteKey.DIGIT_2, RemoteKey.OK); runCurrent()
        assertNull(r.shell.state.value.modeDialog)
        assertEquals(Tab.LIVE, r.shell.state.value.tab)
        assertEquals("m2", r.live.player.state.value?.channel?.key)
    }

    @Test fun `a number typed before UP still closes with BACK and does not leave Telly`() = runTest {
        val r = rig()
        r.shell.press(RemoteKey.DOWN, RemoteKey.DIGIT_2, RemoteKey.UP, RemoteKey.UP)
        assertEquals(ShellFocus.TABS, r.shell.state.value.focus)
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertEquals("m2", r.live.player.state.value?.channel?.key)
        val back = r.shell.press(RemoteKey.BACK)
        assertNull(back.action, "BACK closes full screen")
        assertNull(r.live.player.state.value)
        assertEquals(ShellFocus.CONTENT, r.shell.state.value.focus)
        assertEquals(1, r.live.state.value.homeFocus)
    }
}
