package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SearchControllerTest {

    /** Results by name across types; [hidden] names are what a hidden category holds, left out unless [revealed]. */
    private class Data(val items: List<SearchHit>) : SearchData {
        val asked = mutableListOf<Triple<String, CatalogType?, Int>>()
        var hidden: Set<String> = emptySet()
        var revealed = false
        var failing = false
        /** Pages from [gateFrom] on wait here for the database, and can be called off while they wait. */
        var gate: CompletableDeferred<Unit>? = null
        var gateFrom = 0

        private fun matches(q: String) = items.filter { h ->
            q.lowercase().split(' ').filter { it.isNotEmpty() }.all { it in h.name.lowercase() } && (revealed || h.name !in hidden)
        }

        override suspend fun counts(query: String): Map<CatalogType, Int> {
            if (failing) error("db")
            return matches(query).groupingBy { it.type }.eachCount()
        }

        override suspend fun find(query: String, type: CatalogType?, offset: Int, limit: Int): SearchPage {
            if (failing) error("db")
            asked += Triple(query, type, offset)
            if (offset >= gateFrom) gate?.await()
            val all = matches(query).filter { type == null || it.type == type }
            return SearchPage(all.size, all.drop(offset).take(limit))
        }
    }

    private fun hit(name: String, type: CatalogType = CatalogType.LIVE, i: Int = 0) =
        SearchHit("item:p:${type.name}$name$i", type, name, providerId = "p", itemId = "${type.name}$name$i")

    private val items = listOf(
        hit("Landmark Docs"), hit("Lantern Hill", CatalogType.SERIES), hit("The Lantern Road", CatalogType.FILM),
        hit("Lane Seven", CatalogType.FILM), hit("Lanka Travel"), hit("Adult Lane"), hit("Moon"),
    ) + (1..120).map { hit("Orbit $it", i = it) }

    private fun TestScope.rig(data: Data = Data(items)) = SearchController(backgroundScope, data) to data

    private fun SearchController.keys(vararg keys: RemoteKey, rtl: Boolean = false) = keys.map { onKey(it, rtl) }.last()

    /** Moves focus to the first key of the grid that [pick] accepts, with the arrows. */
    private fun SearchController.focusOn(pick: (SearchKey) -> Boolean) {
        val rows = state.value.rows
        val r = rows.indexOfFirst { row -> row.any(pick) }
        val k = rows[r].indexOfFirst(pick)
        var guard = 0
        while (state.value.row != r || state.value.key != k) {
            check(guard++ < 50) { "cannot reach the key" }
            when {
                state.value.row > r -> onKey(RemoteKey.UP, false)
                state.value.row < r -> onKey(RemoteKey.DOWN, false)
                state.value.key > k -> onKey(RemoteKey.LEFT, false)
                else -> onKey(RemoteKey.RIGHT, false)
            }
        }
    }

    /** Types [text] with the grid: OK on each letter's key. */
    private fun SearchController.typeOnGrid(text: String) {
        for (c in text) { focusOn { it.text == c.toString() }; onKey(RemoteKey.OK, false) }
    }

    /** Right along the row until focus leaves the keys for the results side. */
    private fun SearchController.toResults() {
        var guard = 0
        while (state.value.area == SearchArea.KEYS) { check(guard++ < 10); onKey(RemoteKey.RIGHT, false) }
    }

    @Test fun `focus lands on the first key - the grid in the TV's language`() = runTest {
        val (s, _) = rig()
        s.enter(rtl = false)
        assertEquals(KeyLayout.LATIN, s.state.value.layout)
        assertEquals(SearchKey(KeyKind.CHAR, "a"), s.state.value.focusedKey)
        s.enter(rtl = true)
        assertEquals(KeyLayout.ARABIC, s.state.value.layout)
        assertEquals(SearchKey(KeyKind.CHAR, "ا"), s.state.value.focusedKey)
    }

    @Test fun `the grid moves by columns through wide keys and keeps the column`() = runTest {
        val (s, _) = rig()
        s.enter(rtl = false)
        s.keys(RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.RIGHT) // d, column 3
        repeat(4) { s.onKey(RemoteKey.DOWN, false) }
        assertEquals(KeyKind.SPACE, s.state.value.focusedKey!!.kind)
        s.onKey(RemoteKey.DOWN, false)
        assertEquals(KeyKind.SPACE, s.state.value.focusedKey!!.kind) // the bottom row stays
        s.onKey(RemoteKey.UP, false)
        assertEquals(SearchKey(KeyKind.CHAR, "y"), s.state.value.focusedKey) // column 3 again
        repeat(3) { s.onKey(RemoteKey.UP, false) }
        assertEquals(SearchKey(KeyKind.CHAR, "d"), s.state.value.focusedKey)
        // Up from the top row is the tab row's.
        assertTrue(s.onKey(RemoteKey.UP, false).toTabs)
    }

    @Test fun `the row's start stops - and the arrows mirror right to left`() = runTest {
        val (s, _) = rig()
        s.enter(rtl = true)
        s.onKey(RemoteKey.RIGHT, rtl = true) // towards the start: nothing before ا
        assertEquals(0, s.state.value.key)
        s.onKey(RemoteKey.LEFT, rtl = true)
        assertEquals(SearchKey(KeyKind.CHAR, "ب"), s.state.value.focusedKey)
    }

    @Test fun `both grids hold the other alphabet - 123 - space and delete`() {
        for (layout in listOf(KeyLayout.LATIN, KeyLayout.ARABIC)) {
            val kinds = SearchKeys.rows(layout).flatten().map { it.kind }.toSet()
            assertTrue(kinds.containsAll(listOf(KeyKind.DIGITS, KeyKind.SPACE, KeyKind.DELETE)), "$layout")
            assertTrue((if (layout == KeyLayout.LATIN) KeyKind.ARABIC else KeyKind.LATIN) in kinds)
            SearchKeys.rows(layout).forEach { row -> assertTrue(row.sumOf { it.span } <= SearchKeys.COLUMNS) }
        }
        assertEquals(26, SearchKeys.rows(KeyLayout.LATIN).flatten().count { it.kind == KeyKind.CHAR })
        assertEquals(28, SearchKeys.rows(KeyLayout.ARABIC).flatten().count { it.kind == KeyKind.CHAR })
    }

    @Test fun `ع and EN switch the letters - 123 and back return to them`() = runTest {
        val (s, _) = rig()
        s.enter(rtl = false)
        s.typeOnGrid("la")
        // To ع: the end of the fourth row.
        repeat(3) { s.onKey(RemoteKey.DOWN, false) }
        repeat(6) { s.onKey(RemoteKey.RIGHT, false) }
        assertEquals(KeyKind.ARABIC, s.state.value.focusedKey!!.kind)
        s.onKey(RemoteKey.OK, false)
        assertEquals(KeyLayout.ARABIC, s.state.value.layout)
        assertEquals(KeyKind.LATIN, s.state.value.focusedKey!!.kind)
        s.onKey(RemoteKey.OK, false)
        assertEquals(KeyLayout.LATIN, s.state.value.layout)
        s.onKey(RemoteKey.DOWN, false); s.onKey(RemoteKey.LEFT, false)
        assertEquals(KeyKind.DIGITS, s.state.value.focusedKey!!.kind)
        s.onKey(RemoteKey.OK, false)
        assertEquals(KeyLayout.DIGITS, s.state.value.layout)
        s.onKey(RemoteKey.OK, false) // focus is on its letters key
        assertEquals(KeyLayout.LATIN, s.state.value.layout)
        assertEquals("la", s.state.value.query)
    }

    @Test fun `number keys type digits and space and delete edit`() = runTest {
        val (s, _) = rig()
        s.enter(rtl = false)
        s.onKey(RemoteKey.DIGIT_4, false)
        assertEquals("4", s.state.value.query)
        s.typeOnGrid("b")
        val rows = s.state.value.rows
        // Space, twice: one space only.
        while (s.state.value.row < rows.lastIndex) s.onKey(RemoteKey.DOWN, false)
        assertEquals(KeyKind.SPACE, s.state.value.focusedKey!!.kind)
        s.onKey(RemoteKey.OK, false); s.onKey(RemoteKey.OK, false)
        assertEquals("4b ", s.state.value.query)
        s.focusOn { it.kind == KeyKind.DELETE }
        s.onKey(RemoteKey.OK, false); s.onKey(RemoteKey.OK, false)
        assertEquals("4", s.state.value.query)
    }

    @Test fun `it searches after the pause - from two letters - and only once for quick typing`() = runTest {
        val (s, d) = rig()
        s.enter(rtl = false)
        s.typeOnGrid("l")
        advanceTimeBy(SearchController.PAUSE_MS * 2); runCurrent()
        assertEquals(SearchPhase.SHORT, s.state.value.phase)
        assertTrue(d.asked.isEmpty())
        s.typeOnGrid("an")
        assertEquals(SearchPhase.SEARCHING, s.state.value.phase)
        advanceTimeBy(SearchController.PAUSE_MS - 1); runCurrent()
        assertTrue(d.asked.isEmpty())
        advanceTimeBy(2); runCurrent()
        assertEquals(listOf(Triple("lan", null as CatalogType?, 0)), d.asked)
        val st = s.state.value
        assertEquals(SearchPhase.DONE, st.phase)
        assertEquals(mapOf(CatalogType.LIVE to 3, CatalogType.FILM to 2, CatalogType.SERIES to 1), st.counts)
        assertEquals(6, st.total)
        // Back under two letters: the results go.
        s.focusOn { it.kind == KeyKind.DELETE }
        s.onKey(RemoteKey.OK, false); s.onKey(RemoteKey.OK, false)
        assertEquals(SearchPhase.SHORT, s.state.value.phase)
        assertTrue(s.state.value.results.isEmpty())
    }

    private fun TestScope.searched(q: String, data: Data = Data(items)): Pair<SearchController, Data> {
        val (s, d) = rig(data)
        s.enter(rtl = false)
        q.forEach { c -> if (c.isDigit()) s.onKey(RemoteKey.DIGITS[c - '0'], false) else s.typeOnGrid(c.toString()) }
        advanceTimeBy(SearchController.PAUSE_MS + 1); runCurrent()
        return s to d
    }

    @Test fun `the filters show one type - with counts - and the results page by 50`() = runTest {
        val (s, d) = searched("orbit")
        assertEquals(120, s.state.value.total)
        assertEquals(50, s.state.value.results.size)
        // Right from the row's end goes to the results.
        s.toResults()
        assertEquals(SearchArea.RESULTS, s.state.value.area)
        repeat(45) { s.onKey(RemoteKey.DOWN, false) }
        runCurrent()
        assertEquals(100, s.state.value.results.size)
        assertEquals(listOf(0, 50), d.asked.map { it.third })
        assertEquals(SearchController.VISIBLE, s.state.value.result - s.state.value.firstResult + 1)
        // Up to the top: the filters; Films there.
        repeat(45) { s.onKey(RemoteKey.UP, false) }
        s.onKey(RemoteKey.UP, false)
        assertEquals(SearchArea.FILTERS, s.state.value.area)
        s.keys(RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.OK); runCurrent()
        assertEquals(CatalogType.FILM, SearchController.FILTERS[s.state.value.filter])
        assertEquals(0, s.state.value.total)
        assertEquals(CatalogType.FILM, d.asked.last().second)
    }

    @Test fun `OK on a live result plays it - up and down then move through the live results`() = runTest {
        val (s, _) = searched("lan")
        s.toResults()
        // Results by the fake's order: Landmark Docs (live), Lantern Hill, The Lantern Road, Lane Seven, Lanka Travel (live).
        repeat(4) { s.onKey(RemoteKey.DOWN, false) }
        val r = s.onKey(RemoteKey.OK, false)
        val (ch, place) = assertNotNull(r.play)
        assertEquals("Lanka Travel", ch.name)
        assertEquals(CategoryKind.SEARCH, place.category.kind)
        assertEquals("lan", place.filter)
        assertEquals(1, place.index) // the second live result
        assertEquals(3, place.total)
    }

    @Test fun `back from full screen focuses the channel stepped to - when its row is loaded`() = runTest {
        val (s, _) = searched("orbit")
        s.toResults()
        s.onKey(RemoteKey.DOWN, false)
        assertNotNull(s.onKey(RemoteKey.OK, false).play)
        val stepped = s.state.value.results[20]
        s.returnTo(stepped.key)
        assertEquals(20, s.state.value.result)
        assertEquals(SearchArea.RESULTS, s.state.value.area)
        assertEquals(SearchController.VISIBLE, s.state.value.result - s.state.value.firstResult + 1)
        s.returnTo(s.state.value.results[18].key)
        assertEquals(18, s.state.value.result)
        assertEquals(20 - SearchController.VISIBLE + 1, s.state.value.firstResult) // still in the window: it does not move
        s.returnTo("item:p:not-loaded"); runCurrent()
        assertEquals(18, s.state.value.result)
    }

    @Test fun `back reads on to a channel past the pages read`() = runTest {
        val (s, d) = searched("orbit")
        assertEquals(50, s.state.value.results.size)
        // Up full screen from the first result wraps to the last of 120.
        s.returnTo(items.last().key); runCurrent()
        assertEquals(119, s.state.value.result)
        assertEquals(SearchArea.RESULTS, s.state.value.area)
        assertEquals(listOf(0, 50, 100), d.asked.map { it.third })
    }

    @Test fun `a refresh takes the rows off at once - a category just hidden shows nothing meanwhile`() = runTest {
        val data = Data(items)
        val (s, _) = searched("lane", data)
        s.toResults()
        assertEquals(setOf("Lane Seven", "Adult Lane"), s.state.value.results.map { it.name }.toSet())
        data.hidden = setOf("Adult Lane")
        s.refresh()
        // Before the new read lands, no row is drawn and OK plays nothing.
        assertTrue(s.state.value.results.isEmpty())
        assertNull(s.onKey(RemoteKey.OK, false).play)
        runCurrent()
        assertEquals(listOf("Lane Seven"), s.state.value.results.map { it.name })
    }

    @Test fun `results read again keep focus on the result it was on`() = runTest {
        val (s, _) = searched("orbit")
        s.toResults()
        repeat(7) { s.onKey(RemoteKey.DOWN, false) }
        val on = s.state.value.results[7]
        val row = s.state.value.result - s.state.value.firstResult
        // A film's details are open over this result when a catalog comes: the results are read again.
        s.refresh()
        assertTrue(s.state.value.results.isEmpty())
        runCurrent()
        assertEquals(SearchArea.RESULTS, s.state.value.area)
        assertEquals(on, s.state.value.results[s.state.value.result])
        assertEquals(row, s.state.value.result - s.state.value.firstResult)
    }

    @Test fun `results read again read on to a result past the first page`() = runTest {
        val (s, _) = searched("orbit")
        s.returnTo(items.last().key); runCurrent()
        assertEquals(119, s.state.value.result)
        s.refresh(); runCurrent()
        assertEquals(SearchArea.RESULTS, s.state.value.area)
        assertEquals(items.last().key, s.state.value.results[s.state.value.result].key)
        assertEquals(120, s.state.value.results.size)
    }

    @Test fun `a result that is gone when the results are read again leaves focus on the filters`() = runTest {
        val data = Data(items)
        val (s, _) = searched("lane", data)
        s.toResults()
        s.onKey(RemoteKey.DOWN, false)
        assertEquals("Adult Lane", s.state.value.results[s.state.value.result].name)
        data.hidden = setOf("Adult Lane")
        s.refresh(); runCurrent()
        assertEquals(listOf("Lane Seven"), s.state.value.results.map { it.name })
        assertEquals(SearchArea.FILTERS, s.state.value.area)
        assertEquals(0, s.state.value.result)
    }

    @Test fun `a key pressed while the results are read again gives up the old place`() = runTest {
        val (s, _) = searched("orbit")
        s.toResults()
        repeat(3) { s.onKey(RemoteKey.DOWN, false) }
        s.refresh()
        // Focus is on the filters meanwhile; the viewer moves on.
        s.onKey(RemoteKey.RIGHT, false)
        runCurrent()
        assertEquals(SearchArea.FILTERS, s.state.value.area)
        assertEquals(0, s.state.value.result)
        assertEquals(50, s.state.value.results.size)
    }

    @Test fun `a read on that is called off shows nothing of what it had read`() = runTest {
        val data = Data(items)
        val (s, _) = searched("orbit", data)
        s.returnTo(items.last().key); runCurrent()
        // The results are read again, and the read on to the focused result waits on the database.
        data.gate = CompletableDeferred(); data.gateFrom = 50
        s.refresh(); runCurrent()
        assertEquals(50, data.asked.last().third)
        // Hidden categories hide again meanwhile, every Orbit with them: that read is called off,
        // and the new one waits on the database in its turn.
        data.hidden = items.map { it.name }.filter { it.startsWith("Orbit") }.toSet()
        data.gateFrom = 0
        s.refresh(); runCurrent()
        // The first page the old read had in hand is of rows now hidden (F4).
        assertTrue(s.state.value.results.isEmpty())
        assertEquals(SearchPhase.SEARCHING, s.state.value.phase)
        data.gate!!.complete(Unit); runCurrent()
        assertTrue(s.state.value.results.isEmpty())
        assertEquals(0, s.state.value.total)
    }

    @Test fun `focus returns to the film and not to a channel with the same id`() = runTest {
        // One subscription numbers a channel and a film alike: their keys are the same.
        val twins = listOf(
            SearchHit("item:p:9", CatalogType.LIVE, "Twin Peak", providerId = "p", itemId = "9"),
            SearchHit("item:p:9", CatalogType.FILM, "Twin Peak", providerId = "p", itemId = "9"),
        )
        val (s, _) = searched("twin", Data(twins))
        s.toResults()
        s.onKey(RemoteKey.DOWN, false)
        assertEquals(CatalogType.FILM, s.state.value.results[s.state.value.result].type)
        s.refresh(); runCurrent()
        assertEquals(SearchArea.RESULTS, s.state.value.area)
        assertEquals(1, s.state.value.result)
        assertEquals(CatalogType.FILM, s.state.value.results[s.state.value.result].type)
    }

    @Test fun `back from full screen returns to the channel and not to a film with the same id`() = runTest {
        // The film is listed first: a look by key alone would land on it.
        val twins = listOf(
            SearchHit("item:p:9", CatalogType.FILM, "Twin Peak", providerId = "p", itemId = "9"),
            SearchHit("item:p:8", CatalogType.LIVE, "Twin Lakes", providerId = "p", itemId = "8"),
            SearchHit("item:p:9", CatalogType.LIVE, "Twin Peak", providerId = "p", itemId = "9"),
        )
        val (s, _) = searched("twin", Data(twins))
        s.returnTo("item:p:9")
        assertEquals(SearchArea.RESULTS, s.state.value.area)
        assertEquals(2, s.state.value.result)
        assertEquals(CatalogType.LIVE, s.state.value.results[s.state.value.result].type)
    }

    @Test fun `back reads on to the channel past a film with the same id`() = runTest {
        val twins = listOf(SearchHit("item:p:9", CatalogType.FILM, "Twin Peak", providerId = "p", itemId = "9")) +
            (1..60).map { hit("Twin $it", i = it) } +
            SearchHit("item:p:9", CatalogType.LIVE, "Twin Peak", providerId = "p", itemId = "9")
        val (s, _) = searched("twin", Data(twins))
        assertEquals(50, s.state.value.results.size)
        s.returnTo("item:p:9"); runCurrent()
        assertEquals(61, s.state.value.result)
        assertEquals(CatalogType.LIVE, s.state.value.results[s.state.value.result].type)
    }

    @Test fun `a touch on a key while the results are read again gives up the old place`() = runTest {
        val data = Data(items)
        val (s, _) = searched("orbit", data)
        s.toResults()
        repeat(3) { s.onKey(RemoteKey.DOWN, false) }
        data.gate = CompletableDeferred()
        s.refresh(); runCurrent()
        // TalkBack activates the key to the digits: it types nothing, and the viewer is on the keys now.
        val rows = s.state.value.rows
        val r = rows.indexOfFirst { row -> row.any { it.kind == KeyKind.DIGITS } }
        s.tapKey(r, rows[r].indexOfFirst { it.kind == KeyKind.DIGITS })
        data.gate!!.complete(Unit); runCurrent()
        assertEquals(SearchArea.KEYS, s.state.value.area)
        assertEquals(0, s.state.value.result)
        assertEquals(50, s.state.value.results.size)
    }

    @Test fun `a film result carries the catalogs length and score to its details`() {
        val h = SearchHit("item:p:7", CatalogType.FILM, "The Lantern Road", year = "2024", logo = "poster", providerId = "p", itemId = "7", minutes = 112, score = 7.4)
        val t = h.toTitle()
        assertEquals(LibraryItem("item:p:7", CatalogType.FILM, "p", "7", "The Lantern Road", poster = "poster", year = 2024, minutes = 112, score = 7.4), t)
    }

    @Test fun `no page is read while new words wait for the pause`() = runTest {
        val (s, d) = searched("orbit")
        s.toResults()
        repeat(40) { s.onKey(RemoteKey.DOWN, false) }
        // A number typed, then down at once into the reach of the next page.
        s.onKey(RemoteKey.DIGITS[7], false)
        repeat(8) { s.onKey(RemoteKey.DOWN, false) }
        runCurrent()
        assertEquals(listOf(0), d.asked.map { it.third })
        advanceTimeBy(SearchController.PAUSE_MS + 1); runCurrent()
        assertTrue(s.state.value.results.all { "orbit7" in it.name.lowercase().replace(" ", "") })
        assertEquals(listOf("orbit", "orbit7"), d.asked.map { it.first }.distinct())
    }

    @Test fun `the digits grid reads left to right on an Arabic TV - the results lie past its start`() = runTest {
        val (s, _) = rig()
        s.enter(rtl = true)
        assertEquals(KeyLayout.ARABIC, s.state.value.layout)
        repeat(4) { s.onKey(RemoteKey.DOWN, true) }
        assertEquals(KeyKind.DIGITS, s.state.value.focusedKey?.kind)
        s.onKey(RemoteKey.OK, true)
        assertEquals(KeyLayout.DIGITS, s.state.value.layout)
        s.onKey(RemoteKey.UP, true); s.onKey(RemoteKey.UP, true)
        val before = s.state.value.key
        s.onKey(RemoteKey.RIGHT, true)
        assertEquals(before + 1, s.state.value.key) // as drawn, not mirrored
        s.onKey(RemoteKey.LEFT, true)
        // Type 1 and 2 with the number keys, then left past the row's start goes to the results.
        s.onKey(RemoteKey.DIGITS[1], true); s.onKey(RemoteKey.DIGITS[2], true)
        advanceTimeBy(SearchController.PAUSE_MS + 1); runCurrent()
        while (s.state.value.key > 0) s.onKey(RemoteKey.LEFT, true)
        s.onKey(RemoteKey.LEFT, true)
        assertEquals(SearchArea.RESULTS, s.state.value.area)
    }

    @Test fun `touch types a key - picks a filter and opens a result`() = runTest {
        val (s, d) = rig()
        s.enter(rtl = false)
        val rows = s.state.value.rows
        fun at(c: String) = rows.indices.firstNotNullOf { r -> rows[r].indexOfFirst { it.text == c }.takeIf { it >= 0 }?.let { r to it } }
        "lan".forEach { c -> val (r, k) = at(c.toString()); s.tapKey(r, k) }
        assertEquals("lan", s.state.value.query)
        advanceTimeBy(SearchController.PAUSE_MS + 1); runCurrent()
        s.tapFilter(1); runCurrent()
        assertEquals(CatalogType.LIVE, d.asked.last().second)
        assertEquals(SearchArea.FILTERS, s.state.value.area)
        val r = s.tapResult(1)
        assertEquals("Lanka Travel", assertNotNull(r.play).first.name)
        assertEquals(1, s.state.value.result)
    }

    @Test fun `a film or series says it opens later and plays nothing`() = runTest {
        val (s, _) = searched("lan")
        s.toResults()
        s.onKey(RemoteKey.DOWN, false)
        val r = s.onKey(RemoteKey.OK, false)
        assertNull(r.play)
        assertTrue(s.state.value.later)
        advanceTimeBy(SearchController.LATER_MS + 1); runCurrent()
        assertFalse(s.state.value.later)
    }

    @Test fun `hidden categories stay out until the PIN shows them`() = runTest {
        val data = Data(items).apply { hidden = setOf("Adult Lane") }
        val (s, _) = searched("lane", data)
        assertEquals(listOf("Lane Seven"), s.state.value.results.map { it.name })
        data.revealed = true
        s.refresh(); runCurrent()
        assertEquals(setOf("Lane Seven", "Adult Lane"), s.state.value.results.map { it.name }.toSet())
    }

    @Test fun `BACK goes from the results to the keys - then to the tab row`() = runTest {
        val (s, _) = searched("lan")
        s.toResults()
        assertFalse(s.onKey(RemoteKey.BACK, false).toTabs)
        assertEquals(SearchArea.KEYS, s.state.value.area)
        assertTrue(s.onKey(RemoteKey.BACK, false).toTabs)
        // Left from the results goes to the keys too.
        s.toResults()
        s.onKey(RemoteKey.LEFT, false)
        assertEquals(SearchArea.KEYS, s.state.value.area)
    }

    @Test fun `a failed read says so and an old search never lands over a new one`() = runTest {
        val data = Data(items)
        val (s, _) = searched("la", data)
        data.failing = true
        s.typeOnGrid("n")
        advanceTimeBy(SearchController.PAUSE_MS + 1); runCurrent()
        assertEquals(SearchPhase.FAILED, s.state.value.phase)
        data.failing = false
        s.typeOnGrid("k")
        advanceTimeBy(SearchController.PAUSE_MS + 1); runCurrent()
        assertEquals(listOf("Lanka Travel"), s.state.value.results.map { it.name })
    }

    @Test fun `a held key types once - only the arrows repeat`() = runTest {
        val (s, _) = rig()
        s.enter(rtl = false)
        s.onKey(RemoteKey.OK, false)
        s.onKey(RemoteKey.OK, false, repeat = true)
        s.onKey(RemoteKey.DIGIT_1, false, repeat = true)
        assertEquals("a", s.state.value.query)
        s.onKey(RemoteKey.RIGHT, false, repeat = true)
        assertEquals(1, s.state.value.key)
    }

    @Test fun `a live result plays with the provider's number`() = runTest {
        val numbered = SearchHit("item:p:n", CatalogType.LIVE, "Lantern News", providerId = "p", itemId = "n", providerNumber = 101)
        val (s, _) = searched("lantern", Data(listOf(numbered)))
        s.toResults()
        val r = s.onKey(RemoteKey.OK, false)
        assertEquals(101, assertNotNull(r.play).first.providerNumber)
    }
}

