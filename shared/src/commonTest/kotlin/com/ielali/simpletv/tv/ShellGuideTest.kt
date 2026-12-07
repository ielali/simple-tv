package com.ielali.simpletv.tv

import com.ielali.simpletv.data.Programme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The shell with the Guide in it (M6 slice 2): tabs, playback from the Guide, numbers, OK held. */
@OptIn(ExperimentalCoroutinesApi::class)
class ShellGuideTest {
    private object Data : LiveData {
        private val mine = (1..9).map { LiveChannel("m$it", "Mine $it", number = it, lineupId = "l$it") }
        override suspend fun mine() = mine
        override suspend fun sources() = listOf(LiveSource("mine", SourceKind.MINE, "My channels", mine.size))
        override suspend fun categories(source: LiveSource) = emptyList<LiveCategory>()
        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int) =
            LivePage(mine.size, offset, mine.drop(offset).take(limit))
    }

    private object NoProgrammes : GuideData {
        override suspend fun keys(rows: List<LiveChannel>) = rows.associate { it.key to emptyList<String>() }
        override suspend fun programmes(keys: Collection<String>, from: Long, to: Long) = emptyMap<String, List<Programme>>()
        override fun keptUntil() = Long.MAX_VALUE
    }

    private class Rig(val shell: ShellController, val live: LiveController, val guide: GuideController)

    private fun TestScope.rig(): Rig {
        val live = LiveController(backgroundScope, Data)
        live.refreshMine(); runCurrent()
        val guide = GuideController(backgroundScope, live, Data, NoProgrammes, clock = { 1_000_000_000_000L + testScheduler.currentTime }, zone = { TimeZone.UTC })
        return Rig(ShellController(live, guide = guide), live, guide)
    }

    private fun TestScope.press(r: Rig, vararg keys: RemoteKey, repeat: Boolean = false): ShellResult {
        val res = keys.map { r.shell.onKey(it, rtl = false, repeat = repeat) }.last()
        runCurrent()
        return res
    }

    /** The Guide's tab, focus in its content. */
    private fun TestScope.inGuide(r: Rig) {
        press(r, RemoteKey.RIGHT)
        assertEquals(Tab.GUIDE, r.shell.state.value.tab)
        press(r, RemoteKey.DOWN)
        assertEquals(ShellFocus.CONTENT, r.shell.state.value.focus)
        assertTrue(r.guide.state.value.active)
    }

    @Test fun `down from the Guide's tab enters the Guide and BACK returns to the tab row then Live TV`() = runTest {
        val r = rig()
        inGuide(r)
        press(r, RemoteKey.BACK)
        assertEquals(ShellFocus.TABS, r.shell.state.value.focus)
        assertFalse(r.guide.state.value.active)
        press(r, RemoteKey.BACK)
        assertEquals(Tab.LIVE, r.shell.state.value.tab)
    }

    @Test fun `OK plays full screen and BACK returns to the Guide on the channel playing`() = runTest {
        val r = rig()
        inGuide(r)
        press(r, RemoteKey.DOWN, RemoteKey.OK)
        assertEquals("m2", r.live.player.state.value?.channel?.key)
        // Up and down go to the player, through the Guide's list.
        press(r, RemoteKey.UP)
        assertEquals("m3", r.live.player.state.value?.channel?.key)
        assertEquals(Tab.GUIDE, r.shell.state.value.tab)
        press(r, RemoteKey.BACK)
        assertNull(r.live.player.state.value)
        assertEquals(Tab.GUIDE, r.shell.state.value.tab)
        assertEquals(ShellFocus.CONTENT, r.shell.state.value.focus)
        assertTrue(r.guide.state.value.active)
        assertEquals(2, r.guide.state.value.row)
    }

    @Test fun `a number in the Guide goes to Live TV as from any tab`() = runTest {
        val r = rig()
        inGuide(r)
        press(r, RemoteKey.DIGIT_5)
        assertEquals(Tab.LIVE, r.shell.state.value.tab)
        assertFalse(r.guide.state.value.active)
        // OK confirms the number at once, there.
        press(r, RemoteKey.OK)
        assertEquals("m5", r.live.player.state.value?.channel?.key)
        press(r, RemoteKey.BACK)
        assertEquals(Tab.LIVE, r.shell.state.value.tab)
    }

    @Test fun `BACK drops a number typed in the Guide`() = runTest {
        val r = rig()
        inGuide(r)
        press(r, RemoteKey.DIGIT_5, RemoteKey.BACK)
        assertEquals("", r.live.player.digits.value)
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertNull(r.live.player.state.value)
    }

    @Test fun `MENU drops a number typed in the Guide`() = runTest {
        val r = rig()
        inGuide(r)
        press(r, RemoteKey.DIGIT_5, RemoteKey.MENU)
        assertEquals("", r.live.player.digits.value)
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertNull(r.live.player.state.value)
    }

    @Test fun `a number during playback from the Guide hands full screen to Live TV`() = runTest {
        val r = rig()
        inGuide(r)
        press(r, RemoteKey.OK, RemoteKey.DIGIT_7)
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertEquals("m7", r.live.player.state.value?.channel?.key)
        // The next key finds Live TV in charge: BACK lands on Live TV's Home, not the Guide.
        press(r, RemoteKey.BACK)
        assertNull(r.live.player.state.value)
        assertEquals(Tab.LIVE, r.shell.state.value.tab)
    }

    @Test fun `OK held in the Guide opens the channel's options`() = runTest {
        val r = rig()
        inGuide(r)
        press(r, RemoteKey.DOWN)
        assertTrue(r.shell.onOkDown())
        assertTrue(r.shell.onOkHeld(rtl = false).handled)
        assertTrue(r.shell.onOkUp(rtl = false).handled)
        val o = assertNotNull(r.live.editor.state.value.options)
        assertEquals("m2", o.channel.key)
        assertNull(r.live.player.state.value)
        // A short OK plays instead.
        press(r, RemoteKey.BACK)
        assertNull(r.live.editor.state.value.options)
        assertTrue(r.shell.onOkDown())
        assertTrue(r.shell.onOkUp(rtl = false).handled)
        runCurrent()
        assertEquals("m2", r.live.player.state.value?.channel?.key)
    }

    @Test fun `a number with the Guide's options open closes them and tunes`() = runTest {
        val r = rig()
        inGuide(r)
        press(r, RemoteKey.MENU)
        assertNotNull(r.live.editor.state.value.options)
        press(r, RemoteKey.DIGIT_3)
        assertNull(r.live.editor.state.value.options)
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertEquals("m3", r.live.player.state.value?.channel?.key)
    }

    @Test fun `leaving the Guide's tab leaves the Guide`() = runTest {
        val r = rig()
        inGuide(r)
        // UP from the top row reaches the category pill first (slice 4), then the tab row.
        press(r, RemoteKey.UP, RemoteKey.UP)
        assertEquals(ShellFocus.TABS, r.shell.state.value.focus)
        press(r, RemoteKey.RIGHT)
        assertEquals(Tab.FILMS, r.shell.state.value.tab)
        assertFalse(r.guide.state.value.active)
    }

    @Test fun `moving onto the Guide's tab draws it before focus comes in`() = runTest {
        val r = rig()
        press(r, RemoteKey.UP)
        press(r, RemoteKey.RIGHT)
        assertEquals(Tab.GUIDE, r.shell.state.value.tab)
        assertEquals(ShellFocus.TABS, r.shell.state.value.focus)
        assertFalse(r.guide.state.value.active)
        assertEquals(9, r.guide.state.value.total)
        assertEquals("m1", r.guide.state.value.rows.first()?.channel?.key)
        assertTrue(r.guide.state.value.from > 0)
    }

    @Test fun `a tab touched draws the Guide too`() = runTest {
        val r = rig()
        r.shell.selectTab(Tab.GUIDE); runCurrent()
        assertEquals("m1", r.guide.state.value.rows.first()?.channel?.key)
    }
}
