package com.ielali.simpletv.tv

import com.ielali.simpletv.data.Programme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The provider's short guide for a subscription's rows the XMLTV guides leave empty (M6 slice 5, Q5). */
@OptIn(ExperimentalCoroutinesApi::class)
class GuideShortTest {
    private fun at(h: Int, m: Int) = LocalDateTime(2026, 12, 7, h, m).toInstant(TimeZone.UTC).toEpochMilliseconds()
    private val start = at(20, 41)
    private val sub = LiveSource("s1", SourceKind.SUBSCRIPTION, "Harbour", 0)
    private val news = LiveCategory("News", "News", 20)

    /** News: 20 channels; n1 and n2 have XMLTV listings, n3 is also in My channels, the rest have none. */
    private class Data : LiveData {
        val mine = listOf(LiveChannel("m1", "Mine 1", number = 1, lineupId = "l1"))
        val news = (1..20).map { i ->
            if (i == 3) LiveChannel("lineup:l3", "News 3", providerId = "s1", itemId = "n3", lineupId = "l3")
            else LiveChannel("item:s1:n$i", "News $i", providerId = "s1", itemId = "n$i")
        }
        val sport = (1..2).map { LiveChannel("item:s1:s$it", "Sport $it", providerId = "s1", itemId = "s$it") }
        override suspend fun mine() = mine
        override suspend fun sources() = listOf(LiveSource(Place.MINE_ID, SourceKind.MINE, "My channels", 1))
        override suspend fun categories(source: LiveSource) =
            listOf(LiveCategory("News", "News", news.size), LiveCategory("Sport", "Sport", sport.size))
        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int): LivePage {
            val list = when (category.id) { "News" -> news; "Sport" -> sport; else -> mine }
            return LivePage(list.size, offset, list.drop(offset).take(limit))
        }
    }

    private inner class Guide : GuideData {
        val asked = mutableListOf<String>()
        /** Rows whose short guide has come. */
        val fetched = mutableSetOf<String>()
        /** Rows whose short guide the provider has. */
        val provider = mutableSetOf<String>()
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun keys(rows: List<LiveChannel>) = rows.associate { r ->
            r.key to listOfNotNull("x|${r.key}", "short|${r.key}".takeIf { r.key in fetched })
        }
        override suspend fun programmes(keys: Collection<String>, from: Long, to: Long) = keys.associateWith { k ->
            val xmltv = k == "x|item:s1:n1" || k == "x|item:s1:n2"
            if (xmltv || k.startsWith("short|")) listOf(Programme(at(20, 0), at(21, 0), "$k on")) else emptyList()
        }
        override fun keptUntil() = start + 86_400_000L
        override suspend fun shortGuide(channel: LiveChannel): Boolean {
            asked += channel.key
            gate?.await()
            if (channel.key !in provider) return false
            fetched += channel.key
            return true
        }
    }

    private inner class Rig(val scope: TestScope) {
        val data = Data()
        val guide = Guide().apply { provider += data.news.map { it.key } + data.sport.map { it.key } }
        val live = LiveController(scope.backgroundScope, data)
        val ctl = GuideController(scope.backgroundScope, live, data, guide, clock = { start + scope.testScheduler.currentTime }, zone = { TimeZone.UTC })
        init { live.refreshMine(); scope.runCurrent() }
        fun openNews(row: Int = 0) { ctl.openAt(Place(sub, news, "", row, 20), data.news[row]); scope.runCurrent() }
        fun title(row: Int) = ctl.state.value.rows[row - ctl.state.value.first]?.cells?.firstOrNull { it.programme != null }?.programme?.title
    }

    @Test fun `once focus rests 0_7 s the empty subscription rows on screen are asked one at a time`() = runTest {
        val r = Rig(this); r.openNews()
        assertEquals(emptyList(), r.guide.asked)
        advanceTimeBy(699); runCurrent()
        assertEquals(emptyList(), r.guide.asked)
        advanceTimeBy(2); runCurrent()
        // Rows 0 to 4: n1 and n2 have XMLTV listings and n3 is My channels' entry; n4 and n5 are asked.
        assertEquals(listOf("item:s1:n4", "item:s1:n5"), r.guide.asked)
        assertEquals("short|item:s1:n4 on", r.title(3))
        assertEquals("x|item:s1:n1 on", r.title(0))
    }

    @Test fun `one request at a time and none for rows scrolled past before the rest`() = runTest {
        val r = Rig(this); r.openNews()
        val gate = CompletableDeferred<Unit>().also { r.guide.gate = it }
        advanceTimeBy(701); runCurrent()
        assertEquals(listOf("item:s1:n4"), r.guide.asked)
        // Scrolled on while the first is out: its answer is dropped and the old rows are not asked again.
        repeat(10) { r.ctl.onKey(RemoteKey.DOWN, rtl = false) }; runCurrent()
        gate.complete(Unit); r.guide.gate = null; runCurrent()
        assertEquals(listOf("item:s1:n4"), r.guide.asked)
        advanceTimeBy(701); runCurrent()
        val first = r.ctl.state.value.first
        assertEquals((first until first + 5).map { "item:s1:n${it + 1}" }, r.guide.asked.drop(1))
    }

    @Test fun `a row with no answer is asked once per rest and again at the next`() = runTest {
        val r = Rig(this)
        r.guide.provider -= "item:s1:n4"
        r.openNews()
        advanceTimeBy(60_000); runCurrent()
        assertEquals(1, r.guide.asked.count { it == "item:s1:n4" })
        // Focus moves and rests again: asked again (the service holds a failed stream back).
        r.ctl.onKey(RemoteKey.DOWN, rtl = false); runCurrent()
        advanceTimeBy(60_000); runCurrent()
        assertEquals(2, r.guide.asked.count { it == "item:s1:n4" })
    }

    @Test fun `a move before 0_7 s starts the wait over`() = runTest {
        val r = Rig(this); r.openNews()
        advanceTimeBy(650); runCurrent()
        // Down a row: the screen does not scroll, but focus has moved.
        r.ctl.onKey(RemoteKey.DOWN, rtl = false); runCurrent()
        // 0.7 s after opening, but only 50 ms after the move: nothing yet.
        advanceTimeBy(50); runCurrent()
        assertEquals(emptyList(), r.guide.asked)
        advanceTimeBy(649); runCurrent()
        assertEquals(emptyList(), r.guide.asked)
        advanceTimeBy(2); runCurrent()
        assertEquals("item:s1:n4", r.guide.asked.first())
    }

    @Test fun `an answer after a move within the screen is dropped`() = runTest {
        val r = Rig(this); r.openNews()
        val gate = CompletableDeferred<Unit>().also { r.guide.gate = it }
        advanceTimeBy(701); runCurrent()
        assertEquals(listOf("item:s1:n4"), r.guide.asked)
        r.ctl.onKey(RemoteKey.DOWN, rtl = false); runCurrent()
        gate.complete(Unit); r.guide.gate = null; runCurrent()
        // Not drawn from the dropped answer: the row is read again only at the next rest.
        assertEquals(null, r.title(3))
        advanceTimeBy(701); runCurrent()
        assertEquals("short|item:s1:n4 on", r.title(3))
    }

    @Test fun `nothing is asked once focus leaves the grid or before it comes in`() = runTest {
        val r = Rig(this); r.openNews()
        advanceTimeBy(300); runCurrent()
        // Full screen, or the tab row: focus is no longer on the grid.
        r.ctl.leave()
        advanceTimeBy(60_000); runCurrent()
        assertEquals(emptyList(), r.guide.asked)
        // The tab drawn with focus on the tab row asks nothing either.
        r.ctl.open(); runCurrent()
        advanceTimeBy(60_000); runCurrent()
        assertEquals(emptyList(), r.guide.asked)
        r.ctl.enter(); runCurrent()
        advanceTimeBy(701); runCurrent()
        assertEquals(listOf("item:s1:n4", "item:s1:n5"), r.guide.asked)
    }

    @Test fun `an answer after the list changed is dropped`() = runTest {
        val r = Rig(this); r.openNews()
        val gate = CompletableDeferred<Unit>().also { r.guide.gate = it }
        advanceTimeBy(701); runCurrent()
        r.ctl.openAt(Place(sub, LiveCategory("Sport", "Sport", 2), "", 0, 2), r.data.sport[0]); runCurrent()
        gate.complete(Unit); r.guide.gate = null; runCurrent()
        assertEquals("Sport", r.ctl.state.value.category?.id)
        assertTrue(r.ctl.state.value.rows.none { it?.channel?.key == "item:s1:n4" })
        // Sport's own rows are asked once they rest.
        advanceTimeBy(701); runCurrent()
        assertEquals(listOf("item:s1:n4", "item:s1:s1", "item:s1:s2"), r.guide.asked)
    }

    @Test fun `My channels never ask`() = runTest {
        val r = Rig(this)
        r.ctl.enter(); runCurrent()
        advanceTimeBy(60_000); runCurrent()
        assertEquals(emptyList(), r.guide.asked)
    }
}
