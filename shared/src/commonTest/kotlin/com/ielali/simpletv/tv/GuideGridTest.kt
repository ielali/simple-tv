package com.ielali.simpletv.tv

import com.ielali.simpletv.data.NowNext
import com.ielali.simpletv.data.Programme
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GuideGridTest {
    private val utc = TimeZone.UTC
    private val min = 60_000L
    private fun at(h: Int, m: Int, tz: TimeZone = utc, day: Int = 7, month: Int = 12) =
        LocalDateTime(2026, month, day, h, m).toInstant(tz).toEpochMilliseconds()
    private fun p(h1: Int, m1: Int, h2: Int, m2: Int, title: String) = Programme(at(h1, m1), at(h2, m2), title)

    @Test
    fun `the window starts at the half hour before the one now falls in`() {
        assertEquals(at(20, 0), GuideGrid.liveStart(at(20, 41), utc))
        assertEquals(at(19, 30), GuideGrid.liveStart(at(20, 15), utc))
        assertEquals(at(20, 0), GuideGrid.liveStart(at(20, 30), utc))
        assertEquals(at(20, 0) + GuideGrid.LENGTH, GuideGrid.end(at(20, 0)))
        assertEquals(150 * min, GuideGrid.LENGTH)
    }

    @Test
    fun `half hours are the TV's own - also where the offset is not whole hours`() {
        val kathmandu = TimeZone.of("Asia/Kathmandu") // +05:45
        assertEquals(at(20, 0, kathmandu), GuideGrid.liveStart(at(20, 41, kathmandu), kathmandu))
    }

    @Test
    fun `the window survives the clocks going forward`() {
        // Europe/London, 29 March 2026: 01:00 GMT becomes 02:00 BST. At 02:10 BST the slot began at
        // 02:00 BST and the window starts half an hour before it, at 00:30 GMT.
        val london = TimeZone.of("Europe/London")
        val now = at(2, 10, london, day = 29, month = 3)
        assertEquals(at(0, 30, utc, day = 29, month = 3), GuideGrid.liveStart(now, london))
    }

    @Test
    fun `paging moves an hour and never before the live start or past what is stored`() {
        val now = at(20, 41)
        val live = GuideGrid.liveStart(now, utc)
        assertEquals(live + 60 * min, GuideGrid.later(live, now, utc))
        assertEquals(live, GuideGrid.earlier(live + 60 * min, now, utc))
        assertEquals(live, GuideGrid.earlier(live, now, utc))
        // The guide is kept a day ahead: the last window ends by then.
        val last = GuideGrid.latest(now, utc)
        assertTrue(GuideGrid.end(last) <= now + 24 * 60 * min)
        assertTrue(GuideGrid.end(last) + 30 * min > now + 24 * 60 * min)
        assertEquals(last, GuideGrid.later(last, now, utc))
        assertEquals(last, GuideGrid.later(last - 10 * min, now, utc))
    }

    @Test
    fun `paging stops where the guide last read ends`() {
        // Read at 06:00: kept until 06:00 tomorrow. At 17:00 the last window ends by then, not at 17:00.
        val read = at(6, 0)
        val now = at(17, 0)
        val until = read + 24 * 60 * min
        val last = GuideGrid.latest(now, utc, until)
        assertTrue(GuideGrid.end(last) <= until)
        assertTrue(GuideGrid.end(last) + 30 * min > until)
        assertEquals(last, GuideGrid.later(last, now, utc, until))
        // Never before the live start, however old the guide.
        assertEquals(GuideGrid.liveStart(now, utc), GuideGrid.latest(now, utc, until = read))
    }

    @Test
    fun `cells are clipped to the window and gaps are cells without a programme`() {
        val from = at(20, 0)
        val cells = GuideGrid.cells(
            listOf(p(19, 0, 20, 30, "Before"), p(20, 45, 21, 30, "Middle"), p(22, 0, 23, 0, "After")),
            from,
        )
        assertEquals(
            listOf(
                Triple(at(20, 0), at(20, 30), "Before"),
                Triple(at(20, 30), at(20, 45), null),
                Triple(at(20, 45), at(21, 30), "Middle"),
                Triple(at(21, 30), at(22, 0), null),
                Triple(at(22, 0), at(22, 30), "After"),
            ),
            cells.map { Triple(it.start, it.stop, it.programme?.title) },
        )
        // Where the programme really starts and ends stays readable for the detail panel.
        assertEquals(at(19, 0), cells[0].programme?.start)
    }

    @Test
    fun `an empty row is one gap across the window`() {
        val cells = GuideGrid.cells(emptyList(), at(20, 0))
        assertEquals(1, cells.size)
        assertEquals(at(20, 0), cells[0].start)
        assertEquals(at(22, 30), cells[0].stop)
        assertNull(cells[0].programme)
    }

    @Test
    fun `programmes outside the window are left out`() {
        val cells = GuideGrid.cells(listOf(p(18, 0, 20, 0, "Ended"), p(22, 30, 23, 0, "Later")), at(20, 0))
        assertEquals(listOf<String?>(null), cells.map { it.programme?.title })
    }

    @Test
    fun `overlaps show what NowNext calls on at every moment`() {
        val long = p(20, 0, 22, 0, "Long")
        val short = p(20, 30, 21, 0, "Short")
        val tieA = p(21, 30, 22, 0, "Tie A")
        val tieB = p(21, 30, 22, 0, "Tie B")
        val list = listOf(long, short, tieA, tieB)
        val cells = GuideGrid.cells(list, at(20, 0))
        assertEquals(listOf("Long", "Short", "Long", "Tie B", null), cells.map { it.programme?.title })
        // At each minute of the window, the cell there holds NowNext's programme.
        var t = at(20, 0)
        while (t < at(22, 30)) {
            assertEquals(NowNext.of(list, t, null).now, cells[GuideGrid.cellAt(cells, t)].programme)
            t += 5 * min
        }
    }

    @Test
    fun `the now line is where now falls in the window or nowhere`() {
        assertEquals(41f / 150f, GuideGrid.nowLine(at(20, 0), at(20, 41)))
        assertNull(GuideGrid.nowLine(at(21, 0), at(20, 41)))
        assertNull(GuideGrid.nowLine(at(18, 0), at(20, 41)))
    }

    @Test
    fun `a time finds the cell covering it - else the nearest end`() {
        val cells = GuideGrid.cells(listOf(p(20, 0, 21, 0, "A"), p(21, 0, 22, 30, "B")), at(20, 0))
        assertEquals(0, GuideGrid.cellAt(cells, at(20, 59)))
        assertEquals(1, GuideGrid.cellAt(cells, at(21, 0)))
        assertEquals(0, GuideGrid.cellAt(cells, at(19, 0)))
        assertEquals(1, GuideGrid.cellAt(cells, at(23, 0)))
    }

    @Test
    fun `moving down keeps the focused time across rows of different shapes`() {
        val from = at(20, 0)
        val top = GuideGrid.cells(listOf(p(20, 0, 22, 30, "Film")), from)
        val middle = GuideGrid.cells(listOf(p(20, 0, 20, 30, "A"), p(20, 30, 21, 0, "B"), p(21, 0, 22, 30, "C")), from)
        val bottom = GuideGrid.cells(listOf(p(20, 0, 21, 30, "X"), p(21, 30, 22, 30, "Y")), from)
        // Landing on the programme airing now keeps now as the time: 20:41.
        var time = at(20, 41)
        assertEquals("Film", top[GuideGrid.cellAt(top, time)].programme?.title)
        assertEquals("B", middle[GuideGrid.cellAt(middle, time)].programme?.title)
        assertEquals("X", bottom[GuideGrid.cellAt(bottom, time)].programme?.title)
        // Moving across takes the cell's visible start as the time; up and down keep it.
        time = GuideGrid.anchor(middle[2], from)
        assertEquals(at(21, 0), time)
        assertEquals("X", bottom[GuideGrid.cellAt(bottom, time)].programme?.title)
        assertEquals("Film", top[GuideGrid.cellAt(top, time)].programme?.title)
        // A cell that began before the window anchors at the window's start.
        assertEquals(from, GuideGrid.anchor(GuideGrid.cells(listOf(p(19, 0, 21, 0, "Early")), from)[0], from))
    }
}
