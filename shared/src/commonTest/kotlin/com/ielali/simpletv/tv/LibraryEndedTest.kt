package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.RefreshFailure
import com.ielali.simpletv.data.SourceProblem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Films and Series for a subscription its provider has ended (M7b slice 2, board State-expired, plan Q8). */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryEndedTest {

    private val ended = SourceProblem(RefreshFailure.ENDED, lastGood = 1, endedOn = null)

    private class Data(val subs: MutableMap<String, Pair<Int, SourceProblem?>>) : LibraryData {
        val retried = mutableListOf<String>()
        var gate: CompletableDeferred<Unit>? = null
        var afterRetry: SourceProblem? = null

        override suspend fun sources(type: CatalogType) = subs.map { (id, v) -> LibrarySource(id, id, v.first, problem = v.second) }

        override suspend fun rows(source: LibrarySource, type: CatalogType) =
            LibraryRows(listOf(LibraryRow(LibraryRowKind.CATEGORY, "Drama", subs.getValue(source.id).first)), hidden = false)

        override suspend fun page(source: LibrarySource, type: CatalogType, row: LibraryRow, offset: Int, limit: Int) =
            LibraryPage(row.count, offset, (offset until (offset + limit).coerceAtMost(row.count)).map {
                LibraryItem("${source.id}:$it", type, source.id, "$it", "Film $it")
            })

        override suspend fun retry(source: LibrarySource) {
            retried += source.id
            gate?.await()
            subs[source.id] = subs.getValue(source.id).first to afterRetry
        }
    }

    private fun TestScope.films(data: Data): LibraryController {
        val c = LibraryController(backgroundScope, data, CatalogType.FILM)
        c.open(); runCurrent()
        c.enter()
        return c
    }

    @Test fun `a lone ended subscription shows State-expired - even with titles still saved`() = runTest {
        val c = films(Data(linkedMapOf("harbour" to (12 to ended))))
        assertEquals(LibraryStatus.ENDED, c.state.value.status)
        assertEquals("harbour", c.state.value.ended?.id)
        assertEquals(EndedButton.TRY_AGAIN, c.state.value.endedFocus)
        assertTrue(c.state.value.active)
    }

    @Test fun `an ended subscription with no titles keeps its chip - the one landed on has titles`() = runTest {
        val c = films(Data(linkedMapOf("harbour" to (0 to ended), "dune" to (5 to null))))
        val s = c.state.value
        assertEquals(listOf("harbour", "dune"), s.sources.map { it.id })
        assertEquals("dune", s.sources[s.source].id)
        assertEquals(LibraryStatus.READY, s.status)
        // Up to the chips, back to harbour's, OK: State-expired.
        c.onKey(RemoteKey.UP, rtl = false)
        c.onKey(RemoteKey.LEFT, rtl = false)
        c.onKey(RemoteKey.OK, rtl = false); runCurrent()
        assertEquals(LibraryStatus.ENDED, c.state.value.status)
        assertEquals(LibraryArea.ROWS, c.state.value.area)
        // UP reaches the chips again, and dune's rows come back.
        c.onKey(RemoteKey.UP, rtl = false)
        assertEquals(LibraryArea.SOURCES, c.state.value.area)
        c.onKey(RemoteKey.RIGHT, rtl = false)
        c.onKey(RemoteKey.OK, rtl = false); runCurrent()
        assertEquals(LibraryStatus.READY, c.state.value.status)
    }

    @Test fun `its buttons - Subscriptions opens Settings - Try again refreshes once and reads again`() = runTest {
        val data = Data(linkedMapOf("harbour" to (3 to ended)))
        data.gate = CompletableDeferred()
        val c = films(data)
        var opened = 0
        c.openSubscriptions = { opened++ }
        c.onKey(RemoteKey.LEFT, rtl = true)
        assertEquals(EndedButton.SUBSCRIPTIONS, c.state.value.endedFocus)
        c.onKey(RemoteKey.OK, rtl = true)
        assertEquals(1, opened)
        c.onKey(RemoteKey.RIGHT, rtl = true)
        c.onKey(RemoteKey.OK, rtl = true); runCurrent()
        c.onKey(RemoteKey.OK, rtl = true); runCurrent()
        assertEquals(listOf("harbour"), data.retried)
        assertTrue(c.state.value.endedRetrying)
        data.gate!!.complete(Unit); runCurrent()
        assertFalse(c.state.value.endedRetrying)
        assertEquals(LibraryStatus.READY, c.state.value.status)
    }

    @Test fun `BACK goes to the tab row - a status change reads it again`() = runTest {
        val data = Data(linkedMapOf("harbour" to (3 to null)))
        val c = films(data)
        assertEquals(LibraryStatus.READY, c.state.value.status)
        data.subs["harbour"] = 3 to ended
        c.statusChanged(); runCurrent()
        assertEquals(LibraryStatus.ENDED, c.state.value.status)
        assertTrue(c.onKey(RemoteKey.BACK, rtl = false).toTabs)
    }

    // Review fix 6: Try again runs per subscription, not per tab.

    @Test fun `Try again on one ended subscription leaves another's free`() = runTest {
        val data = Data(linkedMapOf("harbour" to (3 to ended), "dune" to (2 to ended)))
        data.gate = CompletableDeferred()
        data.afterRetry = ended
        val c = films(data)
        assertEquals("harbour", c.state.value.ended?.id)
        c.onKey(RemoteKey.OK, rtl = false); runCurrent()
        assertTrue(c.state.value.endedRetrying)
        // To dune's chip: its Try again is not running, and OK runs it.
        c.onKey(RemoteKey.UP, rtl = false)
        c.onKey(RemoteKey.RIGHT, rtl = false)
        c.onKey(RemoteKey.OK, rtl = false); runCurrent()
        assertEquals("dune", c.state.value.ended?.id)
        assertFalse(c.state.value.endedRetrying)
        c.onKey(RemoteKey.DOWN, rtl = false)
        c.onKey(RemoteKey.OK, rtl = false); runCurrent()
        assertEquals(listOf("harbour", "dune"), data.retried)
        assertEquals(setOf("harbour", "dune"), c.state.value.retrying)
        data.gate!!.complete(Unit); runCurrent()
        assertTrue(c.state.value.retrying.isEmpty())
    }
}
