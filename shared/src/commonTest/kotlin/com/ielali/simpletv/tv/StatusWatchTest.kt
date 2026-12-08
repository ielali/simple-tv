package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogStatus
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.RefreshFailure
import com.ielali.simpletv.data.RefreshRun
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The shell's watch on the subscriptions' refresh statuses (M7b review fix 12): what ShellViewModel
 * runs, with Live TV and Films over data that reads the same statuses.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StatusWatchTest {

    private val statuses = MutableStateFlow(mapOf("harbour" to CatalogStatus().record(RefreshRun(100, ok = true), null, null)))

    private val live = object : LiveData {
        override suspend fun mine() = emptyList<LiveChannel>()
        override suspend fun sources() = listOf(LiveSource("mine", SourceKind.MINE, "", 0)) +
            statuses.value.map { (id, st) -> LiveSource(id, SourceKind.SUBSCRIPTION, id, 2, 1, problem = st.problem()) }
        override suspend fun categories(source: LiveSource) = listOf(LiveCategory("News", "News", 2))
        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int) =
            LivePage(2, offset, (0 until 2).map { LiveChannel("$it", "News $it", providerId = source.id, itemId = "$it") })
    }

    private val films = object : LibraryData {
        override suspend fun sources(type: CatalogType) =
            statuses.value.map { (id, st) -> LibrarySource(id, id, 3, problem = st.problem()) }
        override suspend fun rows(source: LibrarySource, type: CatalogType) =
            LibraryRows(listOf(LibraryRow(LibraryRowKind.CATEGORY, "Drama", 3)), hidden = false)
        override suspend fun page(source: LibrarySource, type: CatalogType, row: LibraryRow, offset: Int, limit: Int) =
            LibraryPage(3, offset, (0 until 3).map { LibraryItem("$it", type, source.id, "$it", "Film $it") })
    }

    private fun end() {
        val ended = com.ielali.simpletv.data.XtreamApi.Account(true, "Expired", null, null, null, emptyList())
        statuses.value = statuses.value.mapValues { (_, st) -> st.record(RefreshRun(200, ok = false), null, ended, failure = RefreshFailure.ENDED) }
    }

    @Test fun `an ended refresh reaches open categories and Films`() = runTest {
        val c = LiveController(backgroundScope, live)
        val f = LibraryController(backgroundScope, films, CatalogType.FILM)
        backgroundScope.launch { StatusWatch.follow(statuses, c, f) }
        c.refreshMine(); runCurrent()
        c.enter(); c.onKey(RemoteKey.OK, rtl = false); runCurrent()
        f.open(); runCurrent()
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen)
        assertEquals(LibraryStatus.READY, f.state.value.status)
        end(); runCurrent()
        assertEquals(LiveScreen.ENDED, c.state.value.screen)
        assertEquals(LibraryStatus.ENDED, f.state.value.status)
    }

    @Test fun `the statuses as they first are and an unchanged refresh tell nobody`() = runTest {
        var told = 0
        backgroundScope.launch { StatusWatch.changes(statuses).collect { told++ } }
        runCurrent()
        assertEquals(0, told)
        // Another refresh, as well as the last: told once (the cards' "last update" moves).
        statuses.value = statuses.value.mapValues { (_, st) -> st.record(RefreshRun(150, ok = true), null, null) }
        runCurrent()
        assertEquals(1, told)
        // Counts alone, no refresh: nobody.
        statuses.value = statuses.value.mapValues { (_, st) -> st.copy(added = 9) }
        runCurrent()
        assertEquals(1, told)
        end(); runCurrent()
        assertEquals(2, told)
    }
}
