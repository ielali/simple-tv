package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Films and Series (M5 slice 1, board Films): rows of posters, read a page at a time. */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryControllerTest {

    /** Subscriptions whose categories hold "<category> n" titles, and [recent] dated ones. */
    private class FakeLibrary(
        var subs: List<String> = listOf("harbour"),
        var sizes: Map<String, Int> = linkedMapOf("Drama" to 120, "Comedy" to 30, "Kids" to 3),
        var recent: Int = 50,
        /** Categories the TV hides (F4). */
        var hiddenGroups: Set<String> = emptySet(),
        /** Subscriptions whose catalog has not come yet. */
        var unloaded: Set<String> = emptySet(),
        /** Titles stopped part way (slice 3): Continue watching, first. */
        var going: Int = 0,
    ) : LibraryData {
        /** Each page read: the subscription, the row's id ("recent" for Added recently) and the offset. */
        val requests = mutableListOf<Triple<String, String, Int>>()
        /** How many titles each page read asked for. */
        val limits = mutableListOf<Int>()
        /** How often the subscriptions were read. */
        var reads = 0
        var hold = false
        /** The reads waiting; each goes on when the test resumes it. */
        val held = mutableListOf<Continuation<Unit>>()
        var fail = false
        /** Only the pages of posters cannot be read. */
        var failPages = false
        /** Ends each title's name: tells a page asked for earlier from one asked for now. */
        var tag = ""

        private suspend fun wait() {
            // Not cancellable, as a database read is not: an answer to a read the controller has given
            // up on still comes back, into a cancelled job, and it is the controller that must drop it.
            if (hold) suspendCoroutine<Unit> { held += it }
            if (fail) error("unreachable")
        }

        private fun shown() = sizes.filterKeys { it !in hiddenGroups }

        override suspend fun sources(type: CatalogType): List<LibrarySource> = wait().let {
            reads++
            subs.map { LibrarySource(it, it, if (it in unloaded) 0 else shown().values.sum(), loaded = it !in unloaded, hidden = hiddenGroups.isNotEmpty()) }
        }

        override suspend fun rows(source: LibrarySource, type: CatalogType): LibraryRows = wait().let {
            val recentRow = if (recent > 0 && shown().isNotEmpty()) listOf(LibraryRow(LibraryRowKind.RECENT, "", recent)) else emptyList()
            val continueRow = if (going > 0) listOf(LibraryRow(LibraryRowKind.CONTINUE, "", going)) else emptyList()
            LibraryRows(continueRow + recentRow + shown().map { (k, v) -> LibraryRow(LibraryRowKind.CATEGORY, k, v) }, hidden = hiddenGroups.isNotEmpty())
        }

        override suspend fun page(source: LibrarySource, type: CatalogType, row: LibraryRow, offset: Int, limit: Int): LibraryPage {
            val name = when (row.kind) { LibraryRowKind.RECENT -> "recent"; LibraryRowKind.CONTINUE -> "going"; else -> row.id }
            requests += Triple(source.id, name, offset)
            limits += limit
            // What a page holds is settled when it is asked for, as a database read's is.
            val stamp = tag
            val total = when (row.kind) { LibraryRowKind.RECENT -> recent; LibraryRowKind.CONTINUE -> going; else -> shown()[row.id] ?: 0 }
            wait()
            if (failPages) error("unreachable")
            val items = (offset until (offset + limit).coerceAtMost(total)).map {
                LibraryItem("${source.id}:$name:$it", type, source.id, "$name-$it", "$name $it$stamp")
            }
            return LibraryPage(total, offset, items)
        }
    }

    private fun TestScope.library(data: FakeLibrary = FakeLibrary(), type: CatalogType = CatalogType.FILM): LibraryController {
        val c = LibraryController(backgroundScope, data, type)
        c.open()
        runCurrent()
        return c
    }

    private fun LibraryController.press(vararg keys: RemoteKey, rtl: Boolean = false) = keys.map { onKey(it, rtl) }.last()
    private val LibraryController.s get() = state.value
    private val LibraryController.top get() = state.value.shown.first()

    @Test fun `opening shows added recently then each category in the providers order`() = runTest {
        val c = library()
        assertEquals(LibraryStatus.READY, c.s.status)
        assertEquals(listOf(LibraryRowKind.RECENT, LibraryRowKind.CATEGORY, LibraryRowKind.CATEGORY, LibraryRowKind.CATEGORY), c.s.rows.map { it.kind })
        assertEquals(listOf("", "Drama", "Comedy", "Kids"), c.s.rows.map { it.id })
        assertEquals(LibraryController.VISIBLE_ROWS, c.s.shown.size)
        assertFalse(c.s.active)
    }

    @Test fun `focus lands on the first poster of the first row`() = runTest {
        val c = library()
        assertTrue(c.enter())
        assertTrue(c.s.active)
        assertEquals(LibraryArea.ROWS, c.s.area)
        assertEquals(0, c.s.row)
        assertEquals(0, c.top.focus)
        assertEquals("recent 0", c.s.hero?.name)
    }

    @Test fun `right and left move along the row and stop at its ends`() = runTest {
        val c = library(FakeLibrary(recent = 3))
        c.enter()
        c.press(RemoteKey.LEFT)
        assertEquals(0, c.top.focus)
        c.press(RemoteKey.RIGHT, RemoteKey.RIGHT)
        assertEquals(2, c.top.focus)
        assertEquals("recent 2", c.s.hero?.name)
        c.press(RemoteKey.RIGHT)
        assertEquals(2, c.top.focus)
    }

    @Test fun `the arrows mirror when the TV reads right to left`() = runTest {
        val c = library()
        c.enter()
        c.press(RemoteKey.LEFT, RemoteKey.LEFT, rtl = true)
        assertEquals(2, c.top.focus)
        c.press(RemoteKey.RIGHT, rtl = true)
        assertEquals(1, c.top.focus)
    }

    @Test fun `down and up change row and each row keeps its place`() = runTest {
        val c = library()
        c.enter()
        c.press(RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.DOWN)
        runCurrent()
        assertEquals(1, c.s.row)
        assertEquals("Drama", c.top.row.id)
        assertEquals(0, c.top.focus)
        c.press(RemoteKey.RIGHT, RemoteKey.UP)
        assertEquals(0, c.s.row)
        assertEquals(3, c.top.focus)
        c.press(RemoteKey.DOWN)
        assertEquals(1, c.top.focus)
        assertEquals("Drama 1", c.s.hero?.name)
    }

    @Test fun `the row below shows under the one in focus`() = runTest {
        val c = library()
        c.enter()
        assertEquals(listOf("", "Drama"), c.s.shown.map { it.row.id })
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.DOWN)
        runCurrent()
        // The last row has nothing under it.
        assertEquals(listOf("Kids"), c.s.shown.map { it.row.id })
        c.press(RemoteKey.DOWN)
        assertEquals(3, c.s.row)
    }

    @Test fun `up from the first row and BACK go to the tab row`() = runTest {
        val c = library()
        c.enter()
        assertTrue(c.press(RemoteKey.UP).toTabs)
        assertFalse(c.s.active)
        c.enter()
        c.press(RemoteKey.DOWN)
        val r = c.press(RemoteKey.BACK)
        assertTrue(r.handled && r.toTabs)
        assertFalse(c.s.active)
        // Back in, focus is where it was left.
        c.enter()
        assertEquals(1, c.s.row)
    }

    @Test fun `a held arrow speeds up`() = runTest {
        val c = library(FakeLibrary(sizes = mapOf("Drama" to 1000), recent = 0))
        c.enter()
        c.onKey(RemoteKey.RIGHT, false)
        repeat(LiveController.ACCEL_AFTER - 1) { c.onKey(RemoteKey.RIGHT, false, repeat = true) }
        assertEquals(LiveController.ACCEL_AFTER, c.top.focus)
        c.onKey(RemoteKey.RIGHT, false, repeat = true)
        assertEquals(LiveController.ACCEL_AFTER + 3, c.top.focus)
        val before = c.top.focus
        repeat(LiveController.FAST_AFTER) { c.onKey(RemoteKey.RIGHT, false, repeat = true) }
        val fast = c.top.focus
        c.onKey(RemoteKey.RIGHT, false, repeat = true)
        assertTrue(fast > before)
        assertEquals(fast + 10, c.top.focus)
    }

    @Test fun `the window keeps the poster in focus on screen`() = runTest {
        val c = library()
        c.enter()
        repeat(LibraryController.VISIBLE_ITEMS) { c.press(RemoteKey.RIGHT) }
        assertEquals(LibraryController.VISIBLE_ITEMS, c.top.focus)
        assertEquals(1, c.top.first)
        // One more poster than fits is drawn, peeking in at the screen's edge.
        assertEquals(LibraryController.VISIBLE_ITEMS + 1, c.top.items.size)
        assertEquals("recent 1", c.top.items.first()?.name)
    }

    @Test fun `posters are read fifty at a time and only for the rows on screen`() = runTest {
        val data = FakeLibrary()
        val c = library(data)
        assertEquals(setOf(Triple("harbour", "recent", 0), Triple("harbour", "Drama", 0)), data.requests.toSet())
        c.enter()
        c.press(RemoteKey.DOWN)
        runCurrent()
        assertTrue(Triple("harbour", "Comedy", 0) in data.requests)
        assertFalse(data.requests.any { it.second == "Kids" })
        // Near the end of a page the next one is read early.
        data.requests.clear()
        repeat(LibraryController.PAGE - LibraryController.PREFETCH) { c.press(RemoteKey.RIGHT) }
        runCurrent()
        assertEquals(listOf(Triple("harbour", "Drama", 50)), data.requests)
        // Never more than a page at a time (ADR-036).
        assertTrue(data.limits.isNotEmpty() && data.limits.all { it == LibraryController.PAGE })
    }

    @Test fun `only a few pages are kept`() = runTest {
        val data = FakeLibrary(sizes = mapOf("Drama" to 1000), recent = 0)
        val c = library(data)
        c.enter()
        repeat(900) { c.press(RemoteKey.RIGHT); runCurrent() }
        assertEquals(900, c.top.focus)
        assertEquals("Drama 900", c.s.hero?.name)
        data.requests.clear()
        repeat(900) { c.press(RemoteKey.LEFT); runCurrent() }
        // The first page was dropped on the way and is read again.
        assertTrue(Triple("harbour", "Drama", 0) in data.requests)
        assertEquals("Drama 0", c.s.hero?.name)
    }

    @Test fun `channel down and up move a screenful of rows`() = runTest {
        val c = library(FakeLibrary(sizes = (1..9).associate { "Cat $it" to 5 }))
        c.enter()
        c.press(RemoteKey.CHANNEL_DOWN)
        assertEquals(LibraryController.VISIBLE_ROWS, c.s.row)
        c.press(RemoteKey.PAGE_DOWN)
        assertEquals(LibraryController.VISIBLE_ROWS * 2, c.s.row)
        c.press(RemoteKey.CHANNEL_UP, RemoteKey.PAGE_UP)
        assertEquals(0, c.s.row)
        // At the top a page up stays in the rows.
        assertFalse(c.press(RemoteKey.CHANNEL_UP).toTabs)
        assertTrue(c.s.active)
    }

    @Test fun `hidden categories are left out and the screen says some are hidden`() = runTest {
        val data = FakeLibrary(hiddenGroups = setOf("Kids"))
        val c = library(data)
        assertEquals(listOf("", "Drama", "Comedy"), c.s.rows.map { it.id })
        assertTrue(c.s.hidden)
        // The PIN shows them for the session: the rows follow in place.
        data.hiddenGroups = emptySet()
        c.refresh()
        runCurrent()
        assertEquals(listOf("", "Drama", "Comedy", "Kids"), c.s.rows.map { it.id })
        assertFalse(c.s.hidden)
    }

    @Test fun `the screen says some are hidden only once the last row is on it`() = runTest {
        val c = library(FakeLibrary(hiddenGroups = setOf("Kids")))
        c.enter()
        assertTrue(c.s.hidden)
        assertFalse(c.s.hiddenNote)
        c.press(RemoteKey.DOWN)
        // Drama and Comedy, the last row: the note follows it.
        assertEquals(listOf("Drama", "Comedy"), c.s.shown.map { it.row.id })
        assertTrue(c.s.hiddenNote)
        c.press(RemoteKey.DOWN)
        assertTrue(c.s.hiddenNote)
        // Nothing hidden, nothing said.
        val all = library()
        all.enter()
        all.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.DOWN)
        assertFalse(all.s.hiddenNote)
    }

    @Test fun `titles leave the screen at once when what may be shown changes`() = runTest {
        val data = FakeLibrary()
        val c = library(data)
        c.enter()
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT, RemoteKey.RIGHT)
        runCurrent()
        assertEquals("Comedy 2", c.s.hero?.name)
        // The PIN's reveal ends, or the page hides a category, and the new rows are still on their way.
        data.hiddenGroups = setOf("Drama")
        data.hold = true
        c.visibilityChanged()
        runCurrent()
        assertEquals(LibraryStatus.LOADING, c.s.status)
        assertTrue(c.s.rows.isEmpty())
        assertTrue(c.s.shown.isEmpty())
        assertNull(c.s.hero)
        // Focus stays in the tab and comes back on the same row and poster.
        assertTrue(c.s.active)
        data.hold = false
        data.held.forEach { it.resume(Unit) }
        runCurrent()
        assertEquals(LibraryStatus.READY, c.s.status)
        assertEquals(listOf("", "Comedy", "Kids"), c.s.rows.map { it.id })
        assertEquals("Comedy", c.top.row.id)
        assertEquals(2, c.top.focus)
        assertEquals("Comedy 2", c.s.hero?.name)
        assertTrue(c.s.active)
    }

    @Test fun `a page asked for before the change is dropped when it lands`() = runTest {
        val data = FakeLibrary()
        val c = library(data)
        c.enter()
        data.hold = true
        c.press(RemoteKey.DOWN)
        runCurrent()
        val late = data.held.toList()
        assertTrue(late.isNotEmpty())
        data.held.clear()
        data.hold = false
        data.tag = " new"
        c.visibilityChanged()
        runCurrent()
        late.forEach { it.resume(Unit) }
        runCurrent()
        assertEquals(LibraryStatus.READY, c.s.status)
        val names = c.s.shown.flatMap { it.items.filterNotNull() }.map { it.name }
        assertTrue(names.isNotEmpty())
        assertTrue(names.all { it.endsWith(" new") })
    }

    @Test fun `while the rows are read again only up and BACK act`() = runTest {
        val data = FakeLibrary()
        val c = library(data)
        c.enter()
        data.hold = true
        c.visibilityChanged()
        runCurrent()
        assertTrue(c.press(RemoteKey.RIGHT, RemoteKey.DOWN, RemoteKey.OK).handled)
        assertEquals(LibraryStatus.LOADING, c.s.status)
        assertFalse(c.s.later)
        assertTrue(c.press(RemoteKey.BACK).toTabs)
        assertFalse(c.s.active)
        data.hold = false
        data.held.forEach { it.resume(Unit) }
        runCurrent()
        assertEquals(LibraryStatus.READY, c.s.status)
        assertEquals(0, c.top.focus)
        assertFalse(c.s.active)
    }

    @Test fun `a change that leaves nothing to show gives focus back to the tab row`() = runTest {
        val data = FakeLibrary()
        val c = library(data)
        var lost = 0
        c.lost = { lost++ }
        c.enter()
        data.hiddenGroups = data.sizes.keys
        c.visibilityChanged()
        runCurrent()
        assertEquals(LibraryStatus.EMPTY, c.s.status)
        assertTrue(c.s.hidden)
        assertFalse(c.s.active)
        assertEquals(1, lost)
        // Shown again, the rows come back.
        data.hiddenGroups = emptySet()
        c.visibilityChanged()
        runCurrent()
        assertEquals(LibraryStatus.READY, c.s.status)
        assertEquals("recent 0", c.s.hero?.name)
    }

    @Test fun `a change before the tab was opened reads nothing`() = runTest {
        val data = FakeLibrary()
        val c = LibraryController(backgroundScope, data, CatalogType.FILM)
        c.visibilityChanged()
        runCurrent()
        assertEquals(0, data.reads)
        assertEquals(LibraryStatus.LOADING, c.s.status)
    }

    @Test fun `a refresh keeps the row and the poster in focus`() = runTest {
        val data = FakeLibrary()
        val c = library(data)
        c.enter()
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT, RemoteKey.RIGHT)
        runCurrent()
        assertEquals("Comedy", c.top.row.id)
        data.hiddenGroups = setOf("Drama")
        c.refresh()
        runCurrent()
        assertEquals("Comedy", c.top.row.id)
        assertEquals(1, c.s.row)
        assertEquals(2, c.top.focus)
        assertEquals("Comedy 2", c.s.hero?.name)
        assertTrue(c.s.active)
    }

    @Test fun `a refresh that hides the row in focus lands on the row that took its place`() = runTest {
        val data = FakeLibrary()
        val c = library(data)
        c.enter()
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.DOWN)
        runCurrent()
        assertEquals("Kids", c.top.row.id)
        data.hiddenGroups = setOf("Kids")
        c.refresh()
        runCurrent()
        assertEquals("Comedy", c.top.row.id)
        assertNotNull(c.s.hero)
    }

    @Test fun `a refresh reads the posters again`() = runTest {
        val data = FakeLibrary()
        val c = library(data)
        data.requests.clear()
        c.refresh()
        runCurrent()
        assertTrue(Triple("harbour", "recent", 0) in data.requests)
    }

    @Test fun `one subscription shows no chips`() = runTest {
        val c = library()
        assertFalse(c.s.chips)
        c.enter()
        assertTrue(c.press(RemoteKey.UP).toTabs)
    }

    @Test fun `two subscriptions show chips above the rows`() = runTest {
        val data = FakeLibrary(subs = listOf("harbour", "coast"))
        val c = library(data)
        assertTrue(c.s.chips)
        assertEquals(0, c.s.source)
        c.enter()
        // Focus still lands on the first poster; up reaches the chips, on the one in use.
        assertEquals(LibraryArea.ROWS, c.s.area)
        assertFalse(c.press(RemoteKey.UP).toTabs)
        assertEquals(LibraryArea.SOURCES, c.s.area)
        assertEquals(0, c.s.sourceFocus)
        c.press(RemoteKey.RIGHT)
        assertEquals(1, c.s.sourceFocus)
        // Nothing changes until OK.
        assertEquals(0, c.s.source)
        data.requests.clear()
        c.press(RemoteKey.OK)
        runCurrent()
        assertEquals(1, c.s.source)
        assertEquals(LibraryArea.ROWS, c.s.area)
        assertTrue(Triple("coast", "recent", 0) in data.requests)
        assertEquals("coast:recent:0", c.s.hero?.key)
    }

    @Test fun `the chips mirror and lead up to the tab row`() = runTest {
        val c = library(FakeLibrary(subs = listOf("harbour", "coast", "bay")))
        c.enter()
        c.press(RemoteKey.UP)
        c.press(RemoteKey.LEFT, rtl = true)
        assertEquals(1, c.s.sourceFocus)
        c.press(RemoteKey.DOWN)
        assertEquals(LibraryArea.ROWS, c.s.area)
        c.press(RemoteKey.UP)
        // Back on the chips, focus is on the subscription in use, not where it was left.
        assertEquals(0, c.s.sourceFocus)
        assertTrue(c.press(RemoteKey.UP).toTabs)
    }

    @Test fun `only a few chips are drawn and the one in focus is among them`() = runTest {
        val c = library(FakeLibrary(subs = (1..6).map { "sub$it" }))
        assertEquals(0 until LibraryController.VISIBLE_SOURCES, c.s.shownSources)
        c.enter()
        c.press(RemoteKey.UP)
        repeat(4) { c.press(RemoteKey.RIGHT) }
        assertEquals(4, c.s.sourceFocus)
        assertTrue(4 in c.s.shownSources)
        assertEquals(LibraryController.VISIBLE_SOURCES, c.s.shownSources.count())
        // Left without choosing: the chips show the subscription in use again.
        c.press(RemoteKey.DOWN)
        assertEquals(0, c.s.source)
        assertTrue(0 in c.s.shownSources)
        c.press(RemoteKey.UP)
        repeat(5) { c.press(RemoteKey.RIGHT) }
        c.press(RemoteKey.OK)
        runCurrent()
        assertEquals(5, c.s.source)
        assertTrue(5 in c.s.shownSources)
        // On the tab row the chip in use still shows.
        c.press(RemoteKey.UP, RemoteKey.LEFT, RemoteKey.LEFT, RemoteKey.LEFT, RemoteKey.LEFT, RemoteKey.BACK)
        assertFalse(c.s.active)
        assertTrue(5 in c.s.shownSources)
    }

    @Test fun `a subscription being chosen is still chosen when a catalog lands meanwhile`() = runTest {
        val data = FakeLibrary(subs = listOf("harbour", "coast"))
        val c = library(data)
        c.enter()
        c.press(RemoteKey.UP, RemoteKey.RIGHT)
        data.hold = true
        c.press(RemoteKey.OK)
        runCurrent()
        // Its rows are still being read when everything is read again.
        c.refresh()
        runCurrent()
        data.hold = false
        data.held.forEach { it.resume(Unit) }
        runCurrent()
        assertEquals("coast", c.s.sources[c.s.source].id)
        assertEquals(LibraryArea.ROWS, c.s.area)
        assertEquals("coast:recent:0", c.s.hero?.key)
    }

    @Test fun `the subscription chosen last opens at the next start`() = runTest {
        var kept: String? = null
        val data = FakeLibrary(subs = listOf("harbour", "coast"))
        val first = LibraryController(backgroundScope, data, CatalogType.FILM, remembered = { kept }, remember = { kept = it })
        first.open()
        runCurrent()
        // Nothing chosen, nothing kept.
        assertNull(kept)
        first.enter()
        first.press(RemoteKey.UP, RemoteKey.RIGHT, RemoteKey.OK)
        runCurrent()
        assertEquals("coast", kept)
        val next = LibraryController(backgroundScope, data, CatalogType.FILM, remembered = { kept }, remember = { kept = it })
        next.open()
        runCurrent()
        assertEquals("coast", next.s.sources[next.s.source].id)
        assertEquals(LibraryArea.ROWS, next.s.area)
        // Full mode opening again keeps it too.
        next.reset()
        next.open()
        runCurrent()
        assertEquals("coast", next.s.sources[next.s.source].id)
    }

    @Test fun `a remembered subscription that has gone opens the first one`() = runTest {
        val c = LibraryController(backgroundScope, FakeLibrary(subs = listOf("harbour", "coast")), CatalogType.FILM, remembered = { "bay" })
        c.open()
        runCurrent()
        assertEquals("harbour", c.s.sources[c.s.source].id)
    }

    @Test fun `the subscription used last is the one opened next time`() = runTest {
        val data = FakeLibrary(subs = listOf("harbour", "coast"))
        val c = library(data)
        c.enter()
        c.press(RemoteKey.UP, RemoteKey.RIGHT, RemoteKey.OK)
        runCurrent()
        c.press(RemoteKey.BACK)
        c.open()
        runCurrent()
        assertEquals("coast", c.s.sources[c.s.source].id)
        // Each subscription keeps its own places.
        c.enter()
        c.press(RemoteKey.RIGHT, RemoteKey.RIGHT)
        c.press(RemoteKey.UP, RemoteKey.LEFT, RemoteKey.OK)
        runCurrent()
        assertEquals("harbour", c.s.sources[c.s.source].id)
        assertEquals(0, c.top.focus)
    }

    @Test fun `subscriptions without titles are not offered`() = runTest {
        val data = FakeLibrary(subs = listOf("harbour", "coast"), unloaded = setOf("coast"))
        val c = library(data)
        assertEquals(listOf("harbour"), c.s.sources.map { it.id })
        assertFalse(c.s.chips)
        assertEquals(LibraryStatus.READY, c.s.status)
    }

    @Test fun `a subscription that has not loaded yet waits and takes no focus`() = runTest {
        val c = library(FakeLibrary(unloaded = setOf("harbour")))
        assertEquals(LibraryStatus.WAITING, c.s.status)
        assertFalse(c.enter())
        assertFalse(c.s.active)
    }

    @Test fun `no titles anywhere is empty and takes no focus`() = runTest {
        val c = library(FakeLibrary(sizes = emptyMap(), recent = 0))
        assertEquals(LibraryStatus.EMPTY, c.s.status)
        assertFalse(c.enter())
        val none = library(FakeLibrary(subs = emptyList()))
        assertEquals(LibraryStatus.EMPTY, none.s.status)
    }

    @Test fun `opening again reads what has come since`() = runTest {
        val data = FakeLibrary(unloaded = setOf("harbour"))
        val c = library(data)
        data.unloaded = emptySet()
        c.open()
        runCurrent()
        assertEquals(LibraryStatus.READY, c.s.status)
        assertEquals("recent 0", c.s.hero?.name)
    }

    @Test fun `a list that cannot be read offers to try again`() = runTest {
        val data = FakeLibrary().apply { fail = true }
        val c = library(data)
        assertEquals(LibraryStatus.FAILED, c.s.status)
        assertTrue(c.enter())
        data.fail = false
        c.press(RemoteKey.OK)
        runCurrent()
        assertEquals(LibraryStatus.READY, c.s.status)
        assertEquals("recent 0", c.s.hero?.name)
        assertTrue(c.s.active)
    }

    @Test fun `BACK and up leave a list that cannot be read`() = runTest {
        val c = library(FakeLibrary().apply { fail = true })
        c.enter()
        assertTrue(c.press(RemoteKey.BACK).toTabs)
        c.enter()
        assertTrue(c.press(RemoteKey.UP).toTabs)
    }

    @Test fun `it says loading until the first read lands`() = runTest {
        val data = FakeLibrary().apply { hold = true }
        val c = LibraryController(backgroundScope, data, CatalogType.FILM)
        c.open()
        runCurrent()
        assertEquals(LibraryStatus.LOADING, c.s.status)
        assertFalse(c.enter())
        data.hold = false
        data.held.forEach { it.resume(Unit) }
        runCurrent()
        assertEquals(LibraryStatus.READY, c.s.status)
    }

    @Test fun `keys pressed while posters load are kept`() = runTest {
        val data = FakeLibrary()
        val c = library(data)
        c.enter()
        c.press(RemoteKey.DOWN, RemoteKey.DOWN)
        data.hold = true
        c.press(RemoteKey.UP)
        runCurrent()
        // Drama's size is known from its row, so focus moves before its posters come.
        c.press(RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.RIGHT)
        assertEquals(3, c.top.focus)
        data.hold = false
        data.held.forEach { it.resume(Unit) }
        runCurrent()
        assertEquals(3, c.top.focus)
        assertEquals("Drama 3", c.s.hero?.name)
    }

    @Test fun `posters not read yet show as empty places`() = runTest {
        val data = FakeLibrary().apply { hold = true }
        val c = LibraryController(backgroundScope, data, CatalogType.FILM)
        c.open()
        runCurrent()
        // Sources, then rows, each held once.
        repeat(2) { data.held.last().resume(Unit); runCurrent() }
        assertEquals(LibraryStatus.READY, c.s.status)
        assertEquals(LibraryController.VISIBLE_ITEMS + 1, c.top.items.size)
        assertTrue(c.top.items.all { it == null })
        assertNull(c.s.hero)
    }

    @Test fun `a page that could not be read is asked for again on the next move`() = runTest {
        val data = FakeLibrary()
        val c = library(data)
        c.enter()
        data.fail = true
        c.press(RemoteKey.DOWN, RemoteKey.DOWN)
        runCurrent()
        assertNull(c.s.hero)
        data.fail = false
        data.requests.clear()
        c.press(RemoteKey.RIGHT)
        runCurrent()
        assertTrue(Triple("harbour", "Comedy", 0) in data.requests)
        assertEquals("Comedy 1", c.s.hero?.name)
    }

    @Test fun `a page that could not be read is asked for again by itself and less often each time`() = runTest {
        // One film: no other poster to move to.
        val data = FakeLibrary(sizes = mapOf("Solo" to 1), recent = 0).apply { failPages = true }
        val c = library(data)
        c.enter()
        assertNull(c.s.hero)
        assertEquals(1, data.requests.size)
        advanceTimeBy(LibraryController.RETRY_MS + 1)
        runCurrent()
        assertEquals(2, data.requests.size)
        // The second wait is twice as long.
        advanceTimeBy(LibraryController.RETRY_MS + 1)
        runCurrent()
        assertEquals(2, data.requests.size)
        advanceTimeBy(LibraryController.RETRY_MS)
        runCurrent()
        assertEquals(3, data.requests.size)
        data.failPages = false
        advanceTimeBy(LibraryController.RETRY_MS * 4 + 1)
        runCurrent()
        assertEquals("Solo 0", c.s.hero?.name)
        // Read: nothing more is asked for.
        val asked = data.requests.size
        advanceTimeBy(LibraryController.RETRY_MS * 40)
        runCurrent()
        assertEquals(asked, data.requests.size)
    }

    @Test fun `OK on a poster that has not come asks for it again`() = runTest {
        val data = FakeLibrary(sizes = mapOf("Solo" to 1), recent = 0).apply { failPages = true }
        val c = library(data)
        c.enter()
        data.failPages = false
        data.requests.clear()
        assertTrue(c.press(RemoteKey.OK).handled)
        runCurrent()
        assertEquals(listOf(Triple("harbour", "Solo", 0)), data.requests)
        assertEquals("Solo 0", c.s.hero?.name)
        // It opened nothing.
        assertFalse(c.s.later)
    }

    @Test fun `choosing the subscription on screen again drops a choice still on its way`() = runTest {
        val data = FakeLibrary(subs = listOf("harbour", "coast"))
        val kept = mutableListOf<String>()
        val c = LibraryController(backgroundScope, data, CatalogType.FILM, remember = { kept += it })
        c.open()
        runCurrent()
        c.enter()
        // Coast is chosen and its rows are slow to come.
        data.hold = true
        c.press(RemoteKey.UP, RemoteKey.RIGHT, RemoteKey.OK)
        runCurrent()
        // Back on Harbour's chip, and OK: the household stays with Harbour.
        c.press(RemoteKey.LEFT, RemoteKey.OK)
        assertEquals(LibraryArea.ROWS, c.s.area)
        runCurrent()
        data.hold = false
        data.held.toList().forEach { it.resume(Unit) }
        runCurrent()
        assertEquals("harbour", c.s.sources[c.s.source].id)
        assertEquals(0, c.s.sourceFocus)
        assertEquals(LibraryArea.ROWS, c.s.area)
        assertEquals("recent 0", c.s.hero?.name)
        // Nothing was chosen in the end, so nothing is kept for the next start.
        assertTrue(kept.isEmpty())
    }

    @Test fun `a catalog that changes under the rows takes its titles off the screen until they are read again`() = runTest {
        val data = FakeLibrary()
        val c = library(data)
        c.enter()
        c.press(RemoteKey.DOWN, RemoteKey.RIGHT)
        runCurrent()
        assertEquals("Drama 1", c.s.hero?.name)
        // A refresh may have moved a title on screen into a category the TV hides (F4).
        data.hold = true
        c.catalogChanged(setOf("harbour"))
        runCurrent()
        assertEquals(LibraryStatus.LOADING, c.s.status)
        assertTrue(c.s.shown.isEmpty())
        assertNull(c.s.hero)
        assertTrue(c.s.active)
        data.hold = false
        data.held.toList().forEach { it.resume(Unit) }
        runCurrent()
        assertEquals(LibraryStatus.READY, c.s.status)
        assertEquals("Drama", c.top.row.id)
        assertEquals("Drama 1", c.s.hero?.name)
    }

    @Test fun `another subscriptions catalog changing leaves the rows on screen`() = runTest {
        val data = FakeLibrary(subs = listOf("harbour", "coast"))
        val c = library(data)
        c.enter()
        c.press(RemoteKey.DOWN, RemoteKey.RIGHT)
        runCurrent()
        val before = data.reads
        data.hold = true
        c.catalogChanged(setOf("coast"))
        runCurrent()
        assertEquals(LibraryStatus.READY, c.s.status)
        assertEquals("Drama 1", c.s.hero?.name)
        data.hold = false
        data.held.toList().forEach { it.resume(Unit) }
        runCurrent()
        // Read again all the same: Coast's count on its chip may have changed.
        assertTrue(data.reads > before)
        assertEquals("harbour", c.s.sources[c.s.source].id)
        assertEquals("Drama 1", c.s.hero?.name)
    }

    @Test fun `a catalog changing before the tab was opened reads nothing`() = runTest {
        val data = FakeLibrary()
        val c = LibraryController(backgroundScope, data, CatalogType.FILM)
        c.catalogChanged(setOf("harbour"))
        runCurrent()
        assertEquals(0, data.reads)
        assertEquals(LibraryStatus.LOADING, c.s.status)
    }

    @Test fun `the catalogs that changed are the ones that came went or loaded again`() {
        val before = mapOf("harbour" to 10L, "coast" to 20L, "ocean" to 30L)
        val after = mapOf("harbour" to 10L, "coast" to 25L, "reef" to 40L)
        assertEquals(setOf("coast", "ocean", "reef"), LibraryController.changed(before, after))
        assertTrue(LibraryController.changed(before, before).isEmpty())
    }

    @Test fun `a page read for an earlier subscription is dropped when it lands`() = runTest {
        val data = FakeLibrary(subs = listOf("harbour", "coast")).apply { hold = true }
        val c = LibraryController(backgroundScope, data, CatalogType.FILM)
        c.open()
        runCurrent()
        // Harbour's subscriptions and rows land; the pages of its first two rows stay on their way.
        repeat(2) { data.held.last().resume(Unit); runCurrent() }
        val late = data.held.drop(2)
        assertEquals(2, late.size)
        data.held.clear()
        data.hold = false
        c.enter()
        c.press(RemoteKey.UP, RemoteKey.RIGHT, RemoteKey.OK)
        runCurrent()
        // Coast shows the same two rows, so Harbour's late pages would fit their places exactly.
        late.forEach { it.resume(Unit) }
        runCurrent()
        assertEquals("coast", c.s.sources[c.s.source].id)
        val drawn = c.s.shown.flatMap { it.items.filterNotNull() }
        assertTrue(drawn.isNotEmpty())
        assertTrue(drawn.all { it.providerId == "coast" })
    }

    @Test fun `OK on a poster says it opens in a later update for a while`() = runTest {
        val c = library()
        c.enter()
        assertTrue(c.press(RemoteKey.OK).handled)
        assertTrue(c.s.later)
        advanceTimeBy(LibraryController.LATER_MS + 1)
        assertFalse(c.s.later)
    }

    @Test fun `a tap on a poster puts focus there and opens it`() = runTest {
        val c = library()
        c.choose(1, 4)
        assertTrue(c.s.active)
        assertEquals(1, c.s.row)
        assertEquals(4, c.top.focus)
        assertTrue(c.s.later)
    }

    @Test fun `a tap on a chip chooses that subscription`() = runTest {
        val c = library(FakeLibrary(subs = listOf("harbour", "coast")))
        c.chooseSource(1)
        runCurrent()
        assertEquals(1, c.s.source)
        assertEquals("coast:recent:0", c.s.hero?.key)
    }

    @Test fun `when nothing is left to focus the tab row gets focus back`() = runTest {
        val data = FakeLibrary()
        val c = library(data)
        var lost = 0
        c.lost = { lost++ }
        c.enter()
        data.hiddenGroups = data.sizes.keys
        c.refresh()
        runCurrent()
        assertEquals(LibraryStatus.EMPTY, c.s.status)
        assertTrue(c.s.hidden)
        assertFalse(c.s.active)
        assertEquals(1, lost)
    }

    @Test fun `held OK and BACK are swallowed and other keys are left to the TV`() = runTest {
        val c = library()
        c.enter()
        assertTrue(c.onKey(RemoteKey.OK, false, repeat = true).handled)
        assertFalse(c.s.later)
        val r = c.onKey(RemoteKey.BACK, false, repeat = true)
        assertTrue(r.handled)
        assertFalse(r.toTabs)
        assertFalse(c.onKey(null, false).handled)
        assertFalse(c.onKey(RemoteKey.INFO, false).handled)
        assertTrue(c.onKey(RemoteKey.MENU, false).handled)
    }

    @Test fun `reset forgets places and reads everything again when next opened`() = runTest {
        val data = FakeLibrary(subs = listOf("harbour", "coast"))
        val c = library(data)
        c.enter()
        c.press(RemoteKey.UP, RemoteKey.RIGHT, RemoteKey.OK)
        runCurrent()
        c.press(RemoteKey.DOWN, RemoteKey.RIGHT)
        c.reset()
        assertFalse(c.s.active)
        assertEquals(LibraryStatus.LOADING, c.s.status)
        c.open()
        runCurrent()
        assertEquals("harbour", c.s.sources[c.s.source].id)
        assertEquals(0, c.s.row)
        assertEquals(0, c.top.focus)
    }

    @Test fun `series read their own rows`() = runTest {
        val c = library(type = CatalogType.SERIES)
        assertEquals(CatalogType.SERIES, c.s.type)
        assertEquals(CatalogType.SERIES, c.s.hero?.type)
    }

    // Continue watching (slice 3).

    @Test fun `focus lands on the film watched last`() = runTest {
        val c = library(FakeLibrary(going = 3))
        assertTrue(c.enter())
        assertEquals(LibraryRowKind.CONTINUE, c.s.rows[c.s.row].kind)
        assertEquals("going 0", c.s.hero?.name)
    }

    @Test fun `after a film plays continue watching is read again with focus on its first poster`() = runTest {
        val data = FakeLibrary(going = 3)
        val c = library(data)
        c.enter()
        c.press(RemoteKey.RIGHT, RemoteKey.RIGHT)
        assertEquals(2, c.top.focus)
        // Another row keeps its place.
        c.press(RemoteKey.DOWN, RemoteKey.RIGHT, RemoteKey.UP)
        c.watchedChanged(); runCurrent()
        assertEquals(LibraryRowKind.CONTINUE, c.s.rows[c.s.row].kind)
        assertEquals(0, c.top.focus)
        c.press(RemoteKey.DOWN)
        assertEquals(1, c.top.focus)
    }

    @Test fun `the first film stopped brings the row and focus stays on its poster`() = runTest {
        val data = FakeLibrary()
        val c = library(data)
        c.enter()
        c.press(RemoteKey.DOWN, RemoteKey.RIGHT)
        data.going = 1
        c.watchedChanged(); runCurrent()
        assertEquals(LibraryRowKind.CONTINUE, c.s.rows.first().kind)
        assertEquals("Drama", c.s.rows[c.s.row].id)
        assertEquals(1, c.top.focus)
    }

    @Test fun `the last film watched to its end takes the row away`() = runTest {
        val data = FakeLibrary(going = 1)
        val c = library(data)
        c.enter()
        data.going = 0
        c.watchedChanged(); runCurrent()
        assertEquals(LibraryRowKind.RECENT, c.s.rows[c.s.row].kind)
        assertEquals(LibraryStatus.READY, c.s.status)
    }

    @Test fun `with continue watching on screen any catalog changing takes the titles off until read again`() = runTest {
        val data = FakeLibrary(subs = listOf("harbour", "coast"), going = 2)
        val c = library(data)
        c.enter()
        data.hold = true
        // Coast's catalog: Continue watching may hold one of its films, now hidden (F4).
        c.catalogChanged(setOf("coast"))
        runCurrent()
        assertEquals(LibraryStatus.LOADING, c.s.status)
        assertTrue(c.s.rows.isEmpty())
        assertEquals(null, c.s.hero)
        data.hold = false
        data.held.toList().forEach { it.resume(Unit) }
        runCurrent()
        assertEquals(LibraryStatus.READY, c.s.status)
        assertEquals(LibraryRowKind.CONTINUE, c.s.rows[c.s.row].kind)
        assertEquals("harbour", c.s.sources[c.s.source].id)
    }
}
