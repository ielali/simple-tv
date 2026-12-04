package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogType
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Search inside the shell (M4): number keys, full screen from a result and BACK. */
class ShellSearchTest {

    private val hits = (1..120).map { SearchHit("item:p:$it", CatalogType.LIVE, "Orbit $it", providerId = "p", itemId = "$it") }

    private inner class Data : LiveData, SearchData {
        private val mine = (1..3).map { LiveChannel("m$it", "Mine $it", number = it, lineupId = "l$it") }
        override suspend fun mine() = mine
        override suspend fun sources() = listOf(LiveSource("mine", SourceKind.MINE, "My channels", 3))
        override suspend fun categories(source: LiveSource) = listOf(LiveCategory("mine", "", 3, CategoryKind.MINE))
        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int): LivePage =
            if (category.kind == CategoryKind.SEARCH) {
                val found = hits.filter { filter.lowercase() in it.name.lowercase() }
                LivePage(found.size, offset, found.drop(offset).take(limit).map { LiveChannel(it.key, it.name, providerId = "p", itemId = it.itemId) })
            } else LivePage(3, offset, mine.drop(offset).take(limit))
        override suspend fun counts(query: String) = mapOf(CatalogType.LIVE to hits.count { query.lowercase() in it.name.lowercase() })
        override suspend fun find(query: String, type: CatalogType?, offset: Int, limit: Int): SearchPage {
            val found = hits.filter { query.lowercase() in it.name.lowercase() }
            return SearchPage(found.size, found.drop(offset).take(limit))
        }
    }

    private class Rig(val shell: ShellController, val live: LiveController, val search: SearchController)

    private fun TestScope.rig(): Rig {
        val data = Data()
        val live = LiveController(backgroundScope, data)
        live.refreshMine(); runCurrent()
        val search = SearchController(backgroundScope, data)
        return Rig(ShellController(live, search = search), live, search)
    }

    private fun ShellController.press(vararg keys: RemoteKey): ShellResult = keys.map { onKey(it, rtl = false) }.last()

    private fun Rig.toSearchTab() {
        repeat(Tab.SEARCH.ordinal) { shell.press(RemoteKey.RIGHT) }
        assertEquals(Tab.SEARCH, shell.state.value.tab)
        assertEquals(ShellFocus.TABS, shell.state.value.focus)
    }

    @Test fun `a number with focus on the Search tab types there and tunes nothing`() = runTest {
        val r = rig()
        r.toSearchTab()
        r.shell.press(RemoteKey.DIGITS[3])
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertEquals(Tab.SEARCH, r.shell.state.value.tab)
        assertEquals(ShellFocus.CONTENT, r.shell.state.value.focus)
        assertEquals("3", r.search.state.value.query)
        assertNull(r.live.player.state.value)
    }

    @Test fun `BACK from full screen returns to Search on the channel watched - even past the pages read`() = runTest {
        val r = rig()
        r.toSearchTab()
        r.shell.press(RemoteKey.DOWN)
        // "or" with the number keys would type digits: type it by touch on the grid.
        val rows = r.search.state.value.rows
        "or".forEach { c -> val row = rows.indexOfFirst { k -> k.any { it.text == c.toString() } }; r.search.tapKey(row, rows[row].indexOfFirst { it.text == c.toString() }) }
        advanceTimeBy(SearchController.PAUSE_MS + 1); runCurrent()
        assertEquals(50, r.search.state.value.results.size)
        // Right along the row to the results, OK on the first: full screen.
        while (r.search.state.value.area == SearchArea.KEYS) r.shell.press(RemoteKey.RIGHT)
        r.shell.press(RemoteKey.OK); runCurrent()
        assertEquals("Orbit 1", assertNotNull(r.live.player.state.value).channel.name)
        // Up twice (the next channels), then down three times: wraps to the last of 120.
        r.shell.press(RemoteKey.UP, RemoteKey.UP); runCurrent()
        assertEquals("Orbit 3", r.live.player.state.value?.channel?.name)
        r.shell.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.DOWN); runCurrent()
        assertEquals("Orbit 120", r.live.player.state.value?.channel?.name)
        r.shell.press(RemoteKey.BACK); runCurrent()
        assertNull(r.live.player.state.value)
        assertEquals(Tab.SEARCH, r.shell.state.value.tab)
        assertEquals(SearchArea.RESULTS, r.search.state.value.area)
        assertEquals("Orbit 120", r.search.state.value.results[r.search.state.value.result].name)
    }

    @Test fun `a touch on a live result plays it full screen`() = runTest {
        val r = rig()
        r.toSearchTab()
        r.shell.press(RemoteKey.DOWN)
        val rows = r.search.state.value.rows
        "or".forEach { c -> val row = rows.indexOfFirst { k -> k.any { it.text == c.toString() } }; r.search.tapKey(row, rows[row].indexOfFirst { it.text == c.toString() }) }
        advanceTimeBy(SearchController.PAUSE_MS + 1); runCurrent()
        r.shell.tapSearchResult(4); runCurrent()
        assertEquals("Orbit 5", r.live.player.state.value?.channel?.name)
        r.shell.press(RemoteKey.BACK); runCurrent()
        assertEquals(4, r.search.state.value.result)
    }
}
