package com.ielali.simpletv.tv

import com.ielali.simpletv.data.Programme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Guide's categories (M6 slice 4): the switcher, hiding (F4) and "Open in guide" (Q7). */
@OptIn(ExperimentalCoroutinesApi::class)
class GuideCategoriesTest {
    private val min = 60_000L
    private fun at(h: Int, m: Int) = LocalDateTime(2026, 12, 7, h, m).toInstant(TimeZone.UTC).toEpochMilliseconds()
    private val start = at(20, 41)

    private val sub = LiveSource("s1", SourceKind.SUBSCRIPTION, "Harbour", 0)
    private val youtube = LiveSource("yt", SourceKind.YOUTUBE, "YouTube", 1)

    /** My channels (3), and a subscription with News (60 channels), Sport (3), Empty (0) and Adult. */
    private inner class Data : LiveData {
        val mine = (1..3).map { LiveChannel("m$it", "Mine $it", number = it, lineupId = "l$it") }
        val groups = linkedMapOf(
            "News" to (1..60).map { LiveChannel("item:s1:n$it", "News $it", providerId = "s1", itemId = "n$it") },
            "Sport" to (1..3).map { LiveChannel("item:s1:s$it", "Sport $it", providerId = "s1", itemId = "s$it") },
            "Empty" to emptyList(),
            "Adult" to (1..2).map { LiveChannel("item:s1:a$it", "Adult $it", providerId = "s1", itemId = "a$it") },
        )
        val hidden = mutableSetOf("Adult")
        var gate: CompletableDeferred<Unit>? = null
        /** Holds the category lists' reads (the visibility checks) until completed. */
        var catGate: CompletableDeferred<Unit>? = null
        var reads = 0
        override suspend fun mine() = mine
        override suspend fun sources() = listOf(LiveSource(Place.MINE_ID, SourceKind.MINE, "My channels", mine.size), sub, youtube)
        override suspend fun shown(channel: LiveChannel) =
            channel.lineupId != null || groups.none { (k, v) -> k in hidden && v.any { it.key == channel.key } }
        override suspend fun categories(source: LiveSource): List<LiveCategory> {
            catGate?.await()
            return cats(source)
        }
        private fun cats(source: LiveSource) = when (source.kind) {
            SourceKind.MINE -> listOf(LiveCategory(Place.MINE_ID, "", mine.size, CategoryKind.MINE))
            SourceKind.YOUTUBE -> listOf(LiveCategory("youtube", "", 1, CategoryKind.YOUTUBE))
            SourceKind.SUBSCRIPTION -> listOf(LiveCategory(Place.MINE_ID, "", mine.size, CategoryKind.MINE)) +
                groups.filterKeys { it !in hidden }.map { (k, v) -> LiveCategory(k, k, v.size) }
        }
        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int): LivePage {
            reads++
            val list = if (category.kind == CategoryKind.MINE) mine else groups[category.id].orEmpty()
            // Read now, answered later: a read on its way when the category hides still holds its names.
            val shown = category.id !in hidden
            gate?.let { g -> withContext(NonCancellable) { g.await() } }
            if (!shown) return LivePage(0, offset, emptyList())
            val words = filter.lowercase().split(' ').filter { it.isNotEmpty() }
            val hits = list.filter { ch -> words.all { ch.name.lowercase().contains(it) } }
            return LivePage(hits.size, offset, hits.drop(offset).take(limit))
        }
    }

    private inner class Guide : GuideData {
        var limited = setOf<String>()
        override suspend fun keys(rows: List<LiveChannel>) = rows.associate { it.key to listOf("g|${it.key}") }
        override suspend fun programmes(keys: Collection<String>, from: Long, to: Long) =
            keys.associateWith { k -> listOf(Programme(at(20, 0), at(21, 0), "$k on")) }
        override fun keptUntil() = start + 24 * 60 * min
        override fun limited(source: LiveSource) = source.id in limited
    }

    private inner class Rig(val scope: TestScope) {
        val data = Data()
        val guide = Guide()
        val live = LiveController(scope.backgroundScope, data)
        val ctl = GuideController(scope.backgroundScope, live, data, guide, clock = { start + scope.testScheduler.currentTime }, zone = { TimeZone.UTC })
        val shell = ShellController(live, guide = ctl)

        init { live.refreshMine(); scope.runCurrent() }

        fun enter() { ctl.enter(); scope.runCurrent() }
        fun press(vararg keys: RemoteKey, rtl: Boolean = false): GuideResult {
            val r = keys.map { ctl.onKey(it, rtl) }.last()
            scope.runCurrent()
            return r
        }
        val s get() = ctl.state.value
        val names get() = s.rows.map { it?.channel?.name }
        /** Opens the switcher and chooses [name] ("My channels" for My channels). */
        fun choose(name: String) {
            press(RemoteKey.UP)
            while (s.row > 0) press(RemoteKey.UP)
            if (!s.pill) press(RemoteKey.UP)
            press(RemoteKey.OK)
            val items = assertNotNull(s.switcher).items
            val i = items.indexOfFirst { (if (it.category.kind == CategoryKind.MINE) "My channels" else it.category.name) == name }
            assertTrue(i >= 0, "no $name in ${items.map { it.category.name }}")
            while (assertNotNull(s.switcher).focus < i) press(RemoteKey.DOWN)
            while (assertNotNull(s.switcher).focus > i) press(RemoteKey.UP)
            press(RemoteKey.OK)
        }
    }

    // The switcher (Q2)

    @Test fun `UP from the top row reaches the category pill and UP again the tab row`() = runTest {
        val r = Rig(this); r.enter()
        assertEquals(GuideResult(true), r.press(RemoteKey.UP))
        assertTrue(r.s.pill)
        assertTrue(r.s.active)
        // DOWN goes back to the grid, on the row it left.
        r.press(RemoteKey.DOWN)
        assertFalse(r.s.pill)
        assertEquals(0, r.s.row)
        r.press(RemoteKey.UP)
        assertEquals(GuideResult(true, toTabs = true), r.press(RemoteKey.UP))
        assertFalse(r.s.active)
        assertFalse(r.s.pill)
    }

    @Test fun `OK on the pill lists My channels then the subscription's categories without hidden ones or YouTube`() = runTest {
        val r = Rig(this); r.enter()
        r.press(RemoteKey.UP, RemoteKey.OK)
        val sw = assertNotNull(r.s.switcher)
        assertEquals(listOf(CategoryKind.MINE, CategoryKind.GROUP, CategoryKind.GROUP, CategoryKind.GROUP), sw.items.map { it.category.kind })
        assertEquals(listOf("", "News", "Sport", "Empty"), sw.items.map { it.category.name })
        assertEquals(listOf(Place.MINE_ID, "s1", "s1", "s1"), sw.items.map { it.source.id })
        // Focus starts on the category shown.
        assertEquals(0, sw.focus)
    }

    @Test fun `choosing a category shows it from its first row on what is on now`() = runTest {
        val r = Rig(this); r.enter()
        r.choose("Sport")
        assertNull(r.s.switcher)
        assertFalse(r.s.pill)
        assertEquals("Sport", r.s.category?.id)
        assertEquals("s1", r.s.source?.id)
        assertEquals(0, r.s.row)
        assertEquals(listOf("Sport 1", "Sport 2", "Sport 3"), r.names)
        assertEquals("g|item:s1:s1 on", r.s.focusedCell?.programme?.title)
        assertEquals(at(20, 0), r.s.from)
    }

    @Test fun `the category chosen is kept for the session and Full mode opening again forgets it`() = runTest {
        val r = Rig(this); r.enter()
        r.choose("Sport")
        r.ctl.leave(); r.ctl.hide(); runCurrent()
        r.enter()
        assertEquals("Sport", r.s.category?.id)
        r.ctl.reset(); r.enter()
        assertEquals(CategoryKind.MINE, r.s.category?.kind)
    }

    @Test fun `an empty category still reaches the switcher`() = runTest {
        val r = Rig(this); r.enter()
        r.choose("Empty")
        assertEquals(0, r.s.total)
        r.press(RemoteKey.UP)
        assertTrue(r.s.pill)
        r.choose("My channels")
        assertEquals(listOf("Mine 1", "Mine 2", "Mine 3"), r.names)
    }

    @Test fun `BACK closes the switcher and leaves focus on the pill`() = runTest {
        val r = Rig(this); r.enter()
        r.press(RemoteKey.UP, RemoteKey.OK)
        assertNotNull(r.s.switcher)
        assertEquals(GuideResult(true), r.press(RemoteKey.BACK))
        assertNull(r.s.switcher)
        assertTrue(r.s.pill)
        assertTrue(r.s.active)
    }

    @Test fun `the pill takes no options and no playback`() = runTest {
        val r = Rig(this); r.enter()
        r.press(RemoteKey.UP)
        assertFalse(r.ctl.openOptions())
        r.press(RemoteKey.MENU)
        assertNull(r.live.editor.state.value.options)
        assertNull(r.live.player.state.value)
    }

    @Test fun `a guide kept for My channels only is noted on a subscription's category`() = runTest {
        val r = Rig(this)
        r.guide.limited = setOf("s1")
        r.enter()
        assertFalse(r.s.limited)
        r.choose("News")
        assertTrue(r.s.limited)
        r.choose("My channels")
        assertFalse(r.s.limited)
    }

    // Hiding (F4)

    @Test fun `a category hidden while shown goes back to My channels and its names leave at once`() = runTest {
        val r = Rig(this); r.enter()
        r.choose("Sport")
        r.data.hidden += "Sport"
        r.ctl.visibilityChanged()
        // At once: no name from the category is left on screen while the check answers.
        assertTrue(r.names.all { it == null })
        runCurrent()
        assertEquals(CategoryKind.MINE, r.s.category?.kind)
        assertEquals(listOf("Mine 1", "Mine 2", "Mine 3"), r.names)
    }

    @Test fun `a read on its way when the category hides never brings its names back`() = runTest {
        val r = Rig(this); r.enter()
        r.choose("Sport")
        val gate = CompletableDeferred<Unit>().also { r.data.gate = it }
        // A refresh re-reads the rows; the reveal ends while that read is out.
        r.ctl.refresh(); runCurrent()
        r.data.hidden += "Sport"
        r.ctl.visibilityChanged(); runCurrent()
        gate.complete(Unit); r.data.gate = null; runCurrent()
        assertTrue(r.names.none { it?.startsWith("Sport") == true })
        assertEquals(CategoryKind.MINE, r.s.category?.kind)
    }

    @Test fun `the switcher open when visibility changes closes`() = runTest {
        val r = Rig(this); r.enter()
        r.press(RemoteKey.UP, RemoteKey.OK)
        assertNotNull(r.s.switcher)
        r.data.hidden += "News"
        r.ctl.visibilityChanged(); runCurrent()
        assertNull(r.s.switcher)
        r.press(RemoteKey.OK)
        assertEquals(listOf("", "Sport", "Empty"), assertNotNull(r.s.switcher).items.map { it.category.name })
    }

    @Test fun `a category still shown is read again in place`() = runTest {
        val r = Rig(this); r.enter()
        r.choose("News")
        r.press(RemoteKey.DOWN, RemoteKey.DOWN)
        r.data.groups["News"] = r.data.groups.getValue("News").filterNot { it.name == "News 2" }
        r.ctl.visibilityChanged(); runCurrent()
        assertEquals("News", r.s.category?.id)
        assertEquals(2, r.s.row)
        assertEquals("News 4", r.s.focusedRow?.channel?.name)
    }

    @Test fun `My channels carry on when visibility changes`() = runTest {
        val r = Rig(this); r.enter()
        r.press(RemoteKey.DOWN)
        val reads = r.data.reads
        r.ctl.visibilityChanged(); runCurrent()
        assertEquals(reads, r.data.reads)
        assertEquals(listOf("Mine 1", "Mine 2", "Mine 3"), r.names)
        assertEquals(1, r.s.row)
    }

    // Open in guide (Q7)

    @Test fun `open in guide lands on the category it came from on that channel`() = runTest {
        val r = Rig(this)
        val news = LiveCategory("News", "News", 60)
        val ch = r.data.groups.getValue("News")[41]
        r.ctl.openAt(Place(sub, news, "", 41, 60), ch); runCurrent()
        assertTrue(r.s.active)
        assertEquals("News", r.s.category?.id)
        assertEquals(41, r.s.row)
        assertEquals("News 42", r.s.focusedRow?.channel?.name)
        assertEquals("g|item:s1:n42 on", r.s.focusedCell?.programme?.title)
    }

    @Test fun `open in guide from a filtered list finds the channel in the whole category`() = runTest {
        val r = Rig(this)
        val news = LiveCategory("News", "News", 60)
        val ch = r.data.groups.getValue("News")[54]
        // "55" filtered: the channel is the first of one, but the 55th of the category.
        r.ctl.openAt(Place(sub, news, "55", 0, 1), ch); runCurrent()
        assertEquals(54, r.s.row)
        assertEquals("News 55", r.s.focusedRow?.channel?.name)
    }

    @Test fun `open in guide from YouTube opens My channels`() = runTest {
        val r = Rig(this)
        val ch = r.data.mine[2]
        r.ctl.openAt(Place(youtube, LiveCategory("youtube", "", 1, CategoryKind.YOUTUBE), "", 0, 1), ch); runCurrent()
        assertEquals(CategoryKind.MINE, r.s.category?.kind)
        assertEquals(2, r.s.row)
    }

    @Test fun `open in guide from Live TV's options takes the shell to the Guide`() = runTest {
        val r = Rig(this)
        r.shell.onKey(RemoteKey.DOWN, rtl = false); runCurrent()
        assertEquals(Tab.LIVE, r.shell.state.value.tab)
        // Home's first card: Mine 1, its options with Open in guide.
        r.shell.onKey(RemoteKey.MENU, rtl = false); runCurrent()
        val o = assertNotNull(r.live.editor.state.value.options)
        assertTrue(ChannelOption.GUIDE in o.items)
        r.live.editor.chooseAt(o.items.indexOf(ChannelOption.GUIDE)); runCurrent()
        assertEquals(Tab.GUIDE, r.shell.state.value.tab)
        assertEquals(ShellFocus.CONTENT, r.shell.state.value.focus)
        assertEquals(CategoryKind.MINE, r.s.category?.kind)
        assertEquals("Mine 1", r.s.focusedRow?.channel?.name)
        // The Guide's own options have no Open in guide.
        r.shell.onKey(RemoteKey.MENU, rtl = false); runCurrent()
        assertFalse(ChannelOption.GUIDE in assertNotNull(r.live.editor.state.value.options).items)
    }
    // Review of slice 4: what may be shown, at every end (F4)

    @Test fun `the limited note follows the subscription shown and a guide swapped in`() = runTest {
        val r = Rig(this); r.enter()
        r.guide.limited = setOf("other")
        r.choose("News")
        assertFalse(r.s.limited)
        r.guide.limited = setOf("s1")
        r.ctl.guideChanged(); runCurrent()
        assertTrue(r.s.limited)
    }

    @Test fun `Watch in options opened before the category hid plays nothing`() = runTest {
        val r = Rig(this); r.enter()
        r.choose("Sport")
        r.press(RemoteKey.MENU)
        val o = assertNotNull(r.live.editor.state.value.options)
        assertEquals("Sport 1", o.channel.name)
        // Hidden on the page; nothing has told the TV yet when Watch is chosen.
        r.data.hidden += "Sport"
        r.live.editor.chooseAt(o.items.indexOf(ChannelOption.WATCH)); runCurrent()
        assertNull(r.live.player.state.value)
    }

    @Test fun `a catalog move into a hidden category closes the Guide's options on that channel`() = runTest {
        val r = Rig(this); r.enter()
        r.choose("Sport")
        r.press(RemoteKey.MENU)
        assertNotNull(r.live.editor.state.value.options)
        r.data.hidden += "Sport"
        // What ShellViewModel does when a catalog lands.
        r.live.refreshCategories(); r.ctl.visibilityChanged(); runCurrent()
        assertNull(r.live.editor.state.value.options)
        assertEquals(CategoryKind.MINE, r.s.category?.kind)
    }

    @Test fun `the PIN's reveal ending stops a hidden channel played from the Guide`() = runTest {
        val r = Rig(this); r.enter()
        r.live.hiddenShown()
        r.data.hidden -= "Adult"
        r.choose("Adult")
        r.press(RemoteKey.OK)
        assertEquals("Adult 1", r.live.player.state.value?.channel?.name)
        r.data.hidden += "Adult"
        r.live.hiddenHid(); r.live.refreshCategories(); r.ctl.visibilityChanged(); runCurrent()
        assertNull(r.live.player.state.value)
        assertEquals(CategoryKind.MINE, r.s.category?.kind)
        assertTrue(r.names.none { it?.startsWith("Adult") == true })
    }

    @Test fun `open in guide on a category hidden meanwhile opens My channels and never names it`() = runTest {
        val r = Rig(this)
        val sport = LiveCategory("Sport", "Sport", 3)
        r.data.hidden += "Sport"
        val seen = mutableListOf<String?>()
        val watcher = backgroundScope.launch { r.ctl.state.collect { seen += it.category?.id } }
        r.ctl.openAt(Place(sub, sport, "", 1, 3), r.data.groups.getValue("Sport")[1]); runCurrent()
        assertEquals(CategoryKind.MINE, r.s.category?.kind)
        assertTrue(r.s.active)
        assertFalse("Sport" in seen)
        watcher.cancel()
    }

    @Test fun `the pill is blank until the check answers and a refresh meanwhile does not cancel it`() = runTest {
        val r = Rig(this); r.enter()
        r.choose("Sport")
        val gate = CompletableDeferred<Unit>().also { r.data.catGate = it }
        r.data.hidden += "Sport"
        r.ctl.visibilityChanged(); runCurrent()
        assertTrue(r.s.checking)
        assertTrue(r.names.all { it == null })
        // My channels changed meanwhile: the rows are not read under the old rules.
        val reads = r.data.reads
        r.ctl.refresh(); r.ctl.guideChanged(); runCurrent()
        assertEquals(reads, r.data.reads)
        assertFalse(r.ctl.openOptions())
        gate.complete(Unit); r.data.catGate = null; runCurrent()
        assertFalse(r.s.checking)
        assertEquals(CategoryKind.MINE, r.s.category?.kind)
        assertEquals(listOf("Mine 1", "Mine 2", "Mine 3"), r.names)
    }

    @Test fun `a category still shown after the check is read again and named`() = runTest {
        val r = Rig(this); r.enter()
        r.choose("Sport")
        val gate = CompletableDeferred<Unit>().also { r.data.catGate = it }
        r.ctl.visibilityChanged(); runCurrent()
        assertTrue(r.s.checking)
        gate.complete(Unit); r.data.catGate = null; runCurrent()
        assertFalse(r.s.checking)
        assertEquals("Sport", r.s.category?.id)
        assertEquals(listOf("Sport 1", "Sport 2", "Sport 3"), r.names)
    }

    // Touch and TalkBack

    @Test fun `a tap on the pill opens the list and a tap on a category shows it`() = runTest {
        val r = Rig(this)
        r.ctl.open(); runCurrent()
        r.ctl.tapPill(); runCurrent()
        val sw = assertNotNull(r.s.switcher)
        assertTrue(r.s.active)
        r.ctl.chooseCategoryAt(sw.items.indexOfFirst { it.category.id == "Sport" }); runCurrent()
        assertEquals("Sport", r.s.category?.id)
        assertNull(r.s.switcher)
        r.ctl.tapPill(); runCurrent()
        assertNotNull(r.s.switcher)
        r.ctl.closeSwitcher()
        assertNull(r.s.switcher)
        assertEquals("Sport", r.s.category?.id)
    }
}
