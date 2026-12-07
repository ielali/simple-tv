package com.ielali.simpletv.tv

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Full mode's long OK press (ADR-039): a channel's options on remotes without MENU, like the Kogan's. */
class ShellOkHoldTest {

    private class Data : LiveData {
        private val mine = (1..3).map { LiveChannel("m$it", "Mine $it", number = it, lineupId = "l$it") }
        override suspend fun mine() = mine
        override suspend fun sources() = listOf(LiveSource("mine", SourceKind.MINE, "My channels", 3))
        override suspend fun categories(source: LiveSource) = listOf(LiveCategory("mine", "", 3, CategoryKind.MINE))
        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int) =
            LivePage(3, offset, mine.drop(offset).take(limit))
    }

    private class Rig(val shell: ShellController, val live: LiveController)

    /** Full mode with focus on My channels' first card. */
    private fun TestScope.rig(): Rig {
        val live = LiveController(backgroundScope, Data())
        live.refreshMine(); runCurrent()
        val shell = ShellController(live)
        shell.onKey(RemoteKey.DOWN, rtl = false)
        assertEquals(ShellFocus.CONTENT, shell.state.value.focus)
        return Rig(shell, live)
    }

    @Test fun `a long OK on a My channels card opens its options and letting go does nothing more`() = runTest {
        val r = rig()
        r.shell.onOkDown()
        assertNull(r.live.editor.state.value.options, "nothing happens on the press itself")
        assertTrue(r.shell.onOkHeld(rtl = false).handled)
        assertEquals("m1", assertNotNull(r.live.editor.state.value.options).channel.key)
        assertTrue(r.shell.onOkHeld(rtl = false).handled, "further repeats are swallowed")
        assertTrue(r.shell.onOkUp(rtl = false).handled)
        assertNotNull(r.live.editor.state.value.options, "the release does not pick an option")
        assertNull(r.live.player.state.value)
    }

    @Test fun `a short OK acts on release as OK always did`() = runTest {
        val r = rig()
        r.shell.onOkDown()
        assertNull(r.live.player.state.value)
        assertTrue(r.shell.onOkUp(rtl = false).handled)
        runCurrent()
        assertEquals("m1", assertNotNull(r.live.player.state.value).channel.key)
    }

    @Test fun `a long OK where there are no options is plain OK - once`() = runTest {
        val live = LiveController(backgroundScope, Data())
        live.refreshMine(); runCurrent()
        val shell = ShellController(live)
        // On the tab row: OK goes down into Live TV's content.
        shell.onOkDown()
        shell.onOkHeld(rtl = false)
        assertEquals(ShellFocus.CONTENT, shell.state.value.focus)
        assertNull(live.editor.state.value.options)
        shell.onOkHeld(rtl = false); shell.onOkUp(rtl = false)
        runCurrent()
        assertNull(live.player.state.value, "the repeats and the release did not press OK again")
    }

    @Test fun `a release without its press is not the shell's`() {
        assertFalse(ShellController().onOkUp(rtl = false).handled)
    }

    @Test fun `another key during OK drops that OK - its release acts on nothing`() = runTest {
        val r = rig()
        r.shell.onOkDown()
        r.shell.onKey(RemoteKey.RIGHT, rtl = false)
        assertTrue(r.shell.onOkUp(rtl = false).handled)
        runCurrent()
        assertNull(r.live.player.state.value)
        assertNull(r.live.editor.state.value.options)
    }

    @Test fun `a cancelled press does nothing on release`() = runTest {
        val r = rig()
        r.shell.onOkDown()
        r.shell.onOkCancel()
        assertFalse(r.shell.onOkUp(rtl = false).handled)
        runCurrent()
        assertNull(r.live.player.state.value)
    }
}
