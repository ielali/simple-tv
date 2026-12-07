package com.ielali.simpletv.tv

import com.ielali.simpletv.data.Programme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class GuideControllerTest {
    private val min = 60_000L
    private fun at(h: Int, m: Int) = LocalDateTime(2026, 12, 7, h, m).toInstant(TimeZone.UTC).toEpochMilliseconds()
    /** The tests start at 20:41. */
    private val start = at(20, 41)

    /** My channels of [count] channels; each reads guide channel "g|<key>". */
    private class Data(count: Int) : LiveData {
        var mine = (1..count).map { LiveChannel("m$it", "Mine $it", number = it, lineupId = "l$it") }
        var reads = 0
        var gate: CompletableDeferred<Unit>? = null
        var failNext = false
        override suspend fun mine() = mine
        override suspend fun sources() = listOf(LiveSource("mine", SourceKind.MINE, "My channels", mine.size))
        override suspend fun categories(source: LiveSource) = emptyList<LiveCategory>()
        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int): LivePage {
            reads++
            gate?.await()
            if (failNext) { failNext = false; error("read failed") }
            return LivePage(mine.size, offset, mine.drop(offset).take(limit))
        }
    }

    private inner class Guide : GuideData {
        val programmes = HashMap<String, List<Programme>>()
        val noGuide = HashSet<String>()
        var gate: CompletableDeferred<Unit>? = null
        val asked = mutableListOf<Pair<Long, Long>>()
        /** The rows each read asked for, by channel key. */
        val rowsAsked = mutableListOf<List<String>>()
        var until = start + 24 * 60 * min
        var failNext = false
        override suspend fun keys(rows: List<LiveChannel>): Map<String, List<String>> {
            rowsAsked += rows.map { it.key }
            return rows.associate { it.key to if (it.key in noGuide) emptyList() else listOf("g|${it.key}") }
        }
        override suspend fun programmes(keys: Collection<String>, from: Long, to: Long): Map<String, List<Programme>> {
            asked += from to to
            if (failNext) { failNext = false; error("read failed") }
            // Not cancellable: a read for a window left behind still lands, and must be dropped then.
            gate?.let { g -> withContext(NonCancellable) { g.await() } }
            return keys.associateWith { k -> programmes[k].orEmpty().filter { it.start < to && it.stop > from } }
        }
        override fun keptUntil() = until
    }

    private inner class Rig(val scope: TestScope, count: Int = 12) {
        val data = Data(count)
        val guide = Guide()
        val live = LiveController(scope.backgroundScope, data)
        val ctl = GuideController(scope.backgroundScope, live, data, guide, clock = { start + scope.testScheduler.currentTime }, zone = { TimeZone.UTC })

        init {
            // Every channel: half-hour programmes from 19:00, named "<key> HH:MM".
            for (ch in data.mine) {
                guide.programmes["g|${ch.key}"] = (0 until 12).map { i ->
                    val s = at(19, 0) + i * 30 * min
                    Programme(s, s + 30 * min, "${ch.key} ${19 + i / 2}:${if (i % 2 == 0) "00" else "30"}")
                }
            }
        }

        fun load() { live.refreshMine(); scope.runCurrent() }
        fun enter() { ctl.enter(); scope.runCurrent() }
        fun press(vararg keys: RemoteKey, rtl: Boolean = false, repeat: Boolean = false): GuideResult {
            val r = keys.map { ctl.onKey(it, rtl, repeat) }.last()
            scope.runCurrent()
            return r
        }
        val s get() = ctl.state.value
        val title get() = s.focusedCell?.programme?.title
    }

    @Test fun `it opens on My channels on the channel playing and the programme on now`() = runTest {
        val r = Rig(this); r.load()
        r.live.startOn("l4"); r.live.enter(); runCurrent()
        r.enter()
        assertEquals(CategoryKind.MINE, r.s.category?.kind)
        assertEquals(3, r.s.row)
        assertEquals(at(20, 0), r.s.from)
        assertEquals(start, r.s.time)
        assertEquals("m4 20:30", r.title)
        assertTrue(r.s.onNow)
        assertEquals(5, r.s.rows.size)
    }

    @Test fun `with nothing playing it opens on the first row`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        assertEquals(0, r.s.row)
        assertEquals("m1 20:30", r.title)
    }

    @Test fun `across moves a programme and down keeps the time`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        r.press(RemoteKey.RIGHT)
        assertEquals("m1 21:00", r.title)
        assertEquals(at(21, 0), r.s.time)
        assertFalse(r.s.onNow)
        r.press(RemoteKey.DOWN)
        assertEquals("m2 21:00", r.title)
        r.press(RemoteKey.LEFT, RemoteKey.LEFT)
        assertEquals("m2 20:00", r.title)
    }

    @Test fun `in Arabic the arrows mirror`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        r.press(RemoteKey.LEFT, rtl = true)
        assertEquals("m1 21:00", r.title)
    }

    @Test fun `past the window's end it moves an hour later and back no earlier than it started`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        // 20:30 -> 21:00 -> 21:30 -> 22:00 is the last cell; one more pages to 21:00 - 23:30.
        r.press(RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.RIGHT)
        assertEquals("m1 22:00", r.title)
        r.press(RemoteKey.RIGHT)
        assertEquals(at(21, 0), r.s.from)
        assertTrue(r.s.paged)
        assertEquals("m1 22:30", r.title)
        // Back to the first cell, then past it: the window an hour earlier, focus on the programme before.
        r.press(RemoteKey.LEFT, RemoteKey.LEFT, RemoteKey.LEFT)
        assertEquals("m1 21:00", r.title)
        r.press(RemoteKey.LEFT)
        assertEquals(at(20, 0), r.s.from)
        assertFalse(r.s.paged)
        assertEquals("m1 20:30", r.title)
        assertEquals(at(20, 30), r.s.time)
        r.press(RemoteKey.LEFT, RemoteKey.LEFT)
        assertEquals("m1 20:00", r.title)
        assertEquals(at(20, 0), r.s.from)
    }

    @Test fun `paging stops where the guide reaches`() = runTest {
        val r = Rig(this); r.load()
        r.guide.until = at(23, 0)
        r.enter()
        repeat(12) { r.press(RemoteKey.RIGHT) }
        assertEquals(at(20, 30), r.s.from)
    }

    @Test fun `up from the top row goes through the category pill to the tab row and down stops at the last`() = runTest {
        val r = Rig(this, count = 3); r.load(); r.enter()
        assertFalse(r.press(RemoteKey.UP).toTabs)
        assertTrue(r.s.pill)
        assertTrue(r.press(RemoteKey.UP).toTabs)
        assertFalse(r.s.active)
        r.enter()
        r.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.DOWN)
        assertEquals(2, r.s.row)
        assertFalse(r.press(RemoteKey.DOWN).toTabs)
    }

    @Test fun `held down speeds up and channel down moves a screenful`() = runTest {
        val r = Rig(this, count = 200); r.load(); r.enter()
        r.press(RemoteKey.DOWN)
        repeat(LiveController.ACCEL_AFTER - 1) { r.press(RemoteKey.DOWN, repeat = true) }
        assertEquals(LiveController.ACCEL_AFTER, r.s.row)
        r.press(RemoteKey.DOWN, repeat = true)
        assertEquals(LiveController.ACCEL_AFTER + 3, r.s.row)
        r.press(RemoteKey.CHANNEL_DOWN)
        assertEquals(LiveController.ACCEL_AFTER + 3 + GuideController.VISIBLE_ROWS, r.s.row)
        r.press(RemoteKey.CHANNEL_UP)
        assertEquals(LiveController.ACCEL_AFTER + 3, r.s.row)
    }

    @Test fun `rows are read 50 at a time and programmes only near the screen`() = runTest {
        val r = Rig(this, count = 200); r.load(); r.enter()
        assertEquals(1, r.data.reads)
        r.press(RemoteKey.CHANNEL_DOWN)
        repeat(10) { r.press(RemoteKey.CHANNEL_DOWN) }
        // Row 55: the second page.
        assertEquals(55, r.s.row)
        assertEquals("m56 20:30", r.title)
        assertEquals(2, r.data.reads)
        assertTrue(r.s.rows.all { it?.cells != null })
        // Each read asks only for rows near the screen, never a whole page of 50.
        assertTrue(r.guide.rowsAsked.all { it.size <= GuideController.VISIBLE_ROWS + 2 * GuideController.LOOKAHEAD })
    }

    @Test fun `cells far from the screen are let go and read again when needed`() = runTest {
        val r = Rig(this, count = 200); r.load(); r.enter()
        repeat(30) { r.press(RemoteKey.CHANNEL_DOWN) }
        repeat(30) { r.press(RemoteKey.CHANNEL_UP) }
        assertEquals(0, r.s.row)
        assertTrue(r.s.rows.all { it?.cells != null })
        // Row 1 was read when the Guide opened, and again on the way back: its cells had been let go.
        assertEquals(2, r.guide.rowsAsked.count { "m1" in it })
    }

    @Test fun `held across speeds up as up and down do`() = runTest {
        val r = Rig(this); r.load()
        // Five-minute programmes on the first row: thirty cells in the window.
        r.guide.programmes["g|m1"] = (0 until 60).map { i -> Programme(at(20, 0) + i * 5 * min, at(20, 0) + (i + 1) * 5 * min, "p$i") }
        r.enter()
        assertEquals("p8", r.title)
        r.press(RemoteKey.RIGHT)
        repeat(LiveController.ACCEL_AFTER - 1) { r.press(RemoteKey.RIGHT, repeat = true) }
        assertEquals("p${8 + LiveController.ACCEL_AFTER}", r.title)
        r.press(RemoteKey.RIGHT, repeat = true)
        assertEquals("p${8 + LiveController.ACCEL_AFTER + 3}", r.title)
    }

    @Test fun `paging on shows the first programme the new window reveals`() = runTest {
        val r = Rig(this); r.load()
        // A long programme past the window's end, overtaken at 22:30 by one that starts then.
        r.guide.programmes["g|m1"] = listOf(
            Programme(at(20, 0), at(21, 0), "Early"), Programme(at(21, 0), at(23, 15), "Long"),
            Programme(at(22, 30), at(23, 0), "New"), Programme(at(23, 15), at(23, 45), "After"),
        )
        r.enter()
        assertEquals("Early", r.title)
        r.press(RemoteKey.RIGHT)
        assertEquals("Long", r.title)
        r.press(RemoteKey.RIGHT)
        assertEquals(at(21, 0), r.s.from)
        assertEquals("New", r.title)
    }

    @Test fun `paging on past a programme that runs on focuses the next one`() = runTest {
        val r = Rig(this); r.load()
        r.guide.programmes["g|m1"] = listOf(Programme(at(20, 0), at(21, 0), "Early"), Programme(at(21, 0), at(23, 15), "Long"), Programme(at(23, 15), at(23, 45), "After"))
        r.enter()
        assertEquals("Early", r.title)
        r.press(RemoteKey.RIGHT)
        assertEquals("Long", r.title)
        r.press(RemoteKey.RIGHT)
        assertEquals(at(21, 0), r.s.from)
        assertEquals("After", r.title)
    }

    @Test fun `a late first page does not undo the viewer's moves`() = runTest {
        val r = Rig(this); r.load()
        val gate = CompletableDeferred<Unit>()
        r.data.gate = gate
        r.enter()
        r.press(RemoteKey.DOWN, RemoteKey.DOWN)
        assertEquals(2, r.s.row)
        gate.complete(Unit); runCurrent()
        assertEquals(2, r.s.row)
        assertEquals("m3 20:30", r.title)
    }

    @Test fun `a first read that fails is asked again`() = runTest {
        val r = Rig(this)
        // My channels not loaded on Live TV yet, and the Guide's first read fails.
        r.data.failNext = true
        r.enter()
        assertEquals(0, r.s.total)
        r.press(RemoteKey.DOWN)
        assertEquals(12, r.s.total)
        assertEquals("m1 20:30", r.title)
    }

    @Test fun `BACK finds the channel where My channels has moved it`() = runTest {
        val r = Rig(this, count = 3); r.load(); r.enter()
        r.press(RemoteKey.DOWN, RemoteKey.OK)
        assertEquals("m2", r.live.player.state.value?.channel?.key)
        // Moved to the top on the page while it plays.
        r.data.mine = listOf(r.data.mine[1], r.data.mine[0], r.data.mine[2])
        r.ctl.refresh(); runCurrent()
        val closed = assertNotNull(r.live.player.onKey(RemoteKey.BACK).closed)
        r.ctl.returnTo(closed); runCurrent()
        assertEquals(0, r.s.row)
        assertEquals("m2 20:30", r.title)
    }

    @Test fun `MENU drops a number typed over full screen from the Guide`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        r.press(RemoteKey.OK)
        r.live.player.onKey(RemoteKey.DIGIT_7)
        r.live.player.onKey(RemoteKey.MENU)
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertEquals("m1", r.live.player.state.value?.channel?.key)
        assertEquals(PlayOrigin.GUIDE, r.live.player.state.value?.origin)
    }

    @Test fun `a row without a guide is one gap OK still plays`() = runTest {
        val r = Rig(this); r.load()
        r.guide.noGuide += "m1"
        r.enter()
        val cells = assertNotNull(r.s.focusedRow?.cells)
        assertEquals(1, cells.size)
        assertNull(cells[0].programme)
        r.press(RemoteKey.OK)
        assertEquals("m1", r.live.player.state.value?.channel?.key)
    }

    @Test fun `OK plays from the Guide - up and down keep to its list - BACK returns on the channel now`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        r.press(RemoteKey.DOWN, RemoteKey.RIGHT, RemoteKey.RIGHT)
        // A later programme: OK watches the channel all the same (Q3).
        r.press(RemoteKey.OK)
        val p = assertNotNull(r.live.player.state.value)
        assertEquals("m2", p.channel.key)
        assertEquals(PlayOrigin.GUIDE, p.origin)
        assertEquals(1, p.place.index)
        assertFalse(r.s.active)
        r.live.player.onKey(RemoteKey.DOWN); runCurrent()
        assertEquals("m1", r.live.player.state.value?.channel?.key)
        assertEquals(PlayOrigin.GUIDE, r.live.player.state.value?.origin)
        val closed = assertNotNull(r.live.player.onKey(RemoteKey.BACK).closed)
        r.ctl.returnTo(closed); runCurrent()
        assertTrue(r.s.active)
        assertEquals(0, r.s.row)
        assertEquals("m1 20:30", r.title)
    }

    @Test fun `BACK after paging returns to the window that starts by itself`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        repeat(4) { r.press(RemoteKey.RIGHT) }
        assertTrue(r.s.paged)
        r.press(RemoteKey.OK)
        val closed = assertNotNull(r.live.player.onKey(RemoteKey.BACK).closed)
        r.ctl.returnTo(closed); runCurrent()
        assertEquals(at(20, 0), r.s.from)
        assertFalse(r.s.paged)
        assertTrue(r.s.onNow)
    }

    @Test fun `a number tuned during playback from the Guide drops its origin`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        r.press(RemoteKey.OK)
        r.live.player.onKey(RemoteKey.DIGIT_7); advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        val p = assertNotNull(r.live.player.state.value)
        assertEquals("m7", p.channel.key)
        assertNull(p.origin)
        assertTrue(p.place.mine)
    }

    @Test fun `MENU opens the channel's options and Watch plays from the Guide`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        r.press(RemoteKey.DOWN, RemoteKey.MENU)
        val o = assertNotNull(r.live.editor.state.value.options)
        assertEquals("m2", o.channel.key)
        // Options take the keys while open: up to Watch, OK.
        r.press(RemoteKey.UP, RemoteKey.OK)
        val p = assertNotNull(r.live.player.state.value)
        assertEquals(PlayOrigin.GUIDE, p.origin)
        assertEquals(1, p.place.index)
    }

    @Test fun `the window moves on by itself on the half hour unless paged`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        r.press(RemoteKey.RIGHT)
        val focused = r.s.time
        // 20:41 -> 21:01: the window starts at 20:30.
        advanceTimeBy(20 * min); runCurrent()
        assertEquals(at(20, 30), r.s.from)
        assertEquals(start + 20 * min, r.s.now)
        // A later programme focused stays focused.
        assertEquals(focused, r.s.time)
        // Paged, it stays where the viewer put it.
        repeat(4) { r.press(RemoteKey.RIGHT) }
        val paged = r.s.from
        advanceTimeBy(30 * min); runCurrent()
        assertEquals(paged, r.s.from)
    }

    @Test fun `the focused time comes along when the window moves past it`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        r.press(RemoteKey.LEFT)
        assertEquals(at(20, 0), r.s.time)
        advanceTimeBy(20 * min); runCurrent()
        assertEquals(at(20, 30), r.s.time)
    }

    @Test fun `a read for a window left behind is dropped`() = runTest {
        val r = Rig(this); r.load()
        val gate = CompletableDeferred<Unit>()
        r.guide.gate = gate
        r.enter()
        // The first window is still being read when the viewer pages on: half-hour steps meanwhile.
        repeat(3) { r.press(RemoteKey.RIGHT) }
        assertEquals(at(20, 0), r.s.from)
        assertEquals(at(22, 0), r.s.time)
        r.press(RemoteKey.RIGHT)
        assertEquals(at(21, 0), r.s.from)
        gate.complete(Unit); runCurrent()
        // Only the window shown is drawn.
        val cells = assertNotNull(r.s.focusedRow?.cells)
        assertTrue(cells.all { it.start >= at(21, 0) })
        assertEquals("m1 22:30", r.title)
    }

    @Test fun `My channels changed are read again where focus is`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        r.press(RemoteKey.DOWN, RemoteKey.DOWN)
        val before = r.data.reads
        r.ctl.refresh(); runCurrent()
        assertEquals(before + 1, r.data.reads)
        assertEquals(2, r.s.row)
    }

    @Test fun `held OK and BACK do not repeat`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        assertTrue(r.press(RemoteKey.OK, repeat = true).handled)
        assertNull(r.live.player.state.value)
        val back = r.press(RemoteKey.BACK, repeat = true)
        assertTrue(back.handled)
        assertFalse(back.toTabs)
        assertTrue(r.s.active)
    }

    @Test fun `a tap on a cell focuses it and watches its channel`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        r.ctl.chooseCell(2, 2)
        assertEquals(2, r.s.row)
        assertEquals(at(21, 0), r.s.time)
        assertEquals("m3", r.live.player.state.value?.channel?.key)
    }

    @Test fun `a new guide is read again for the rows on screen and the old titles stay until it lands`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        assertEquals("m1 20:30", r.title)
        r.guide.programmes["g|m1"] = listOf(Programme(at(20, 0), at(22, 0), "News special"))
        val gate = CompletableDeferred<Unit>().also { r.guide.gate = it }
        r.ctl.guideChanged(); runCurrent()
        // Nothing blanks while the new guide is read.
        assertEquals("m1 20:30", r.title)
        gate.complete(Unit); r.guide.gate = null; runCurrent()
        assertEquals("News special", r.title)
    }

    @Test fun `a new guide before the Guide was opened reads nothing`() = runTest {
        val r = Rig(this); r.load()
        r.ctl.guideChanged(); runCurrent()
        assertTrue(r.guide.asked.isEmpty())
        assertNull(r.s.category)
    }

    @Test fun `a second new guide while the first is read keeps the titles on screen`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        r.guide.programmes["g|m1"] = listOf(Programme(at(20, 0), at(22, 0), "News special"))
        val gate = CompletableDeferred<Unit>().also { r.guide.gate = it }
        r.ctl.guideChanged(); runCurrent()
        r.ctl.guideChanged(); runCurrent()
        assertEquals("m1 20:30", r.title)
        gate.complete(Unit); r.guide.gate = null; runCurrent()
        assertEquals("News special", r.title)
    }

    @Test fun `a programme read that failed is asked again on the next minute`() = runTest {
        val r = Rig(this); r.load(); r.enter()
        r.guide.programmes["g|m1"] = listOf(Programme(at(20, 0), at(22, 0), "News special"))
        r.guide.failNext = true
        r.ctl.guideChanged(); runCurrent()
        // The old titles stay while the read has failed.
        assertEquals("m1 20:30", r.title)
        advanceTimeBy(GuideController.TICK_MS); runCurrent()
        assertEquals("News special", r.title)
    }

    @Test fun `the Guide opened from the tab row draws My channels without taking focus`() = runTest {
        val r = Rig(this); r.load()
        r.ctl.open(); runCurrent()
        assertFalse(r.s.active)
        assertEquals(CategoryKind.MINE, r.s.category?.kind)
        assertEquals(at(20, 0), r.s.from)
        assertEquals("m1 20:30", r.s.rows.first()?.cells?.let { c -> c[GuideGrid.cellAt(c, r.s.time)].programme?.title })
        r.enter()
        assertTrue(r.s.active)
        assertEquals("m1 20:30", r.title)
    }
}
