package com.ielali.simpletv.tv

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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Live TV's states (M7b slice 2): boards Sources-offline, State-expired and State-empty. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveStatesTest {

    private class Data(
        /** Subscriptions by id, with their problem (null: fine). */
        val subs: MutableMap<String, SourceProblem?> = linkedMapOf("harbour" to null, "dune" to null),
        val sizes: Map<String, Int> = mapOf("News" to 3, "Kids" to 0, "Sport" to 2),
    ) : LiveData {
        val retried = mutableListOf<String>()
        /** Each Try again waits here until the test lets it finish. */
        var retryGate: CompletableDeferred<Unit>? = null
        /** What a Try again leaves each subscription with. */
        var afterRetry: SourceProblem? = null
        var next: Long? = 1_000L
        var holdPages = false
        val held = mutableListOf<CompletableDeferred<Unit>>()
        /** Categories hidden from the page (F4). */
        val hiddenCats = mutableSetOf<String>()
        /** Each categories read takes its list, then waits here: what it read may be out of date when it lands. */
        var categoriesGate: CompletableDeferred<Unit>? = null

        override suspend fun mine() = listOf(LiveChannel("mine:1", "Mine 1", number = 1, lineupId = "l1"))

        override suspend fun sources(): List<LiveSource> = buildList {
            add(LiveSource("mine", SourceKind.MINE, "", 1))
            subs.forEach { (id, p) -> add(LiveSource(id, SourceKind.SUBSCRIPTION, id, 5, sizes.size, problem = p)) }
        }

        override suspend fun categories(source: LiveSource): List<LiveCategory> {
            val read = listOf(LiveCategory("mine", "", 1, CategoryKind.MINE)) +
                sizes.filterKeys { it !in hiddenCats }.map { (k, v) -> LiveCategory(k, k, v) }
            categoriesGate?.await()
            return read
        }

        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int): LivePage {
            if (holdPages) CompletableDeferred<Unit>().also { held += it }.await()
            val all = (0 until (sizes[category.id] ?: category.count)).map { LiveChannel("${source.id}:${category.id}:$it", "${category.id} $it", providerId = source.id, itemId = "$it") }
                .filter { ch -> filter.isEmpty() || ch.name.contains(filter, ignoreCase = true) }
            return LivePage(all.size, offset, all.drop(offset).take(limit))
        }

        override suspend fun retry(source: LiveSource) {
            retried += source.id
            retryGate?.await()
            subs[source.id] = afterRetry
        }

        override suspend fun nextUpdate(): Long? = next
    }

    private val offline = SourceProblem(RefreshFailure.UNREACHABLE, lastGood = 500, endedOn = null)
    private val ended = SourceProblem(RefreshFailure.ENDED, lastGood = 500, endedOn = 400)

    private fun TestScope.live(data: Data): LiveController {
        val c = LiveController(backgroundScope, data)
        c.refreshMine(); runCurrent()
        return c
    }

    private fun LiveController.press(vararg keys: RemoteKey) = keys.map { onKey(it, rtl = false) }.last()

    /** Home's Browse card: Sources with two subscriptions, the lone one's categories (or State-expired) with one. */
    private fun TestScope.browse(c: LiveController) {
        c.enter()
        c.press(RemoteKey.RIGHT, RemoteKey.OK)
        runCurrent()
    }

    // Sources-offline

    @Test fun `down from an offline card reaches Try again - OK on the card still opens its categories`() = runTest {
        val data = Data(linkedMapOf("harbour" to offline, "dune" to null))
        val c = live(data)
        browse(c)
        assertEquals(LiveScreen.SOURCES, c.state.value.screen)
        assertEquals("harbour", c.state.value.offlineBar?.id)
        assertEquals(1, c.state.value.focusedCard)
        c.press(RemoteKey.DOWN)
        assertTrue(c.state.value.sourceRetry)
        // One focus look at a time: the card gives it up to Try again (review fix 10).
        assertNull(c.state.value.focusedCard)
        c.press(RemoteKey.UP)
        assertFalse(c.state.value.sourceRetry)
        assertEquals(1, c.state.value.focusedCard)
        c.press(RemoteKey.OK); runCurrent()
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen)
    }

    @Test fun `a card that is fine has no bar and down does nothing`() = runTest {
        val c = live(Data(linkedMapOf("harbour" to offline, "dune" to null)))
        browse(c)
        c.press(RemoteKey.RIGHT)
        assertEquals("dune", c.state.value.sources[c.state.value.sourceFocus].id)
        assertNull(c.state.value.offlineBar)
        c.press(RemoteKey.DOWN)
        assertFalse(c.state.value.sourceRetry)
    }

    @Test fun `Try again refreshes that one subscription once - then focus is back on its card`() = runTest {
        val data = Data(linkedMapOf("harbour" to offline, "dune" to offline))
        data.retryGate = CompletableDeferred()
        val c = live(data)
        browse(c)
        c.press(RemoteKey.DOWN, RemoteKey.OK); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        assertEquals(listOf("harbour"), data.retried)
        assertEquals(setOf("harbour"), c.state.value.retrying)
        data.retryGate!!.complete(Unit); runCurrent()
        assertTrue(c.state.value.retrying.isEmpty())
        assertNull(c.state.value.sources.first { it.id == "harbour" }.problem)
        assertFalse(c.state.value.sourceRetry)
        assertEquals("harbour", c.state.value.sources[c.state.value.sourceFocus].id)
    }

    @Test fun `Try again that fails again keeps the bar and its focus`() = runTest {
        val data = Data(linkedMapOf("harbour" to offline, "dune" to null))
        data.afterRetry = offline.copy(kind = RefreshFailure.REFUSED)
        val c = live(data)
        browse(c)
        c.press(RemoteKey.DOWN, RemoteKey.OK); runCurrent()
        assertTrue(c.state.value.sourceRetry)
        assertEquals(RefreshFailure.REFUSED, c.state.value.offlineBar?.problem?.kind)
    }

    @Test fun `a refresh failing while Sources is open shows the bar on its card`() = runTest {
        val data = Data()
        val c = live(data)
        browse(c)
        assertNull(c.state.value.offlineBar)
        data.subs["harbour"] = offline
        c.statusChanged(); runCurrent()
        assertEquals("harbour", c.state.value.offlineBar?.id)
    }

    // State-expired

    @Test fun `an ended card opens State-expired on Try again - Subscriptions opens Settings - BACK returns to its card`() = runTest {
        val data = Data(linkedMapOf("harbour" to ended, "dune" to null))
        val c = live(data)
        var opened = 0
        c.openSubscriptions = { opened++ }
        browse(c)
        assertNull(c.state.value.offlineBar)
        c.press(RemoteKey.OK); runCurrent()
        assertEquals(LiveScreen.ENDED, c.state.value.screen)
        assertEquals("harbour", c.state.value.ended?.id)
        assertEquals(EndedButton.TRY_AGAIN, c.state.value.endedFocus)
        c.press(RemoteKey.RIGHT)
        assertEquals(EndedButton.SUBSCRIPTIONS, c.state.value.endedFocus)
        c.press(RemoteKey.OK)
        assertEquals(1, opened)
        c.press(RemoteKey.BACK)
        assertEquals(LiveScreen.SOURCES, c.state.value.screen)
        assertEquals("harbour", c.state.value.sources[c.state.value.sourceFocus].id)
    }

    @Test fun `a lone ended subscription shows State-expired behind Browse - Home and My channels still work`() = runTest {
        val c = live(Data(linkedMapOf("harbour" to ended)))
        browse(c)
        assertEquals(LiveScreen.ENDED, c.state.value.screen)
        c.press(RemoteKey.BACK)
        assertEquals(LiveScreen.HOME, c.state.value.screen)
        assertTrue(c.state.value.onBrowseCard)
        c.press(RemoteKey.LEFT, RemoteKey.OK)
        assertEquals("mine:1", c.player.state.value?.channel?.key)
    }

    @Test fun `Try again on a subscription that has come back opens its categories`() = runTest {
        val data = Data(linkedMapOf("harbour" to ended))
        val c = live(data)
        browse(c)
        c.press(RemoteKey.OK); runCurrent()
        assertEquals(listOf("harbour"), data.retried)
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen)
        assertEquals("harbour", c.state.value.browse?.source?.id)
    }

    @Test fun `Try again that is still ended stays - UP goes to the tabs`() = runTest {
        val data = Data(linkedMapOf("harbour" to ended))
        data.afterRetry = ended
        val c = live(data)
        browse(c)
        c.press(RemoteKey.OK); runCurrent()
        assertEquals(LiveScreen.ENDED, c.state.value.screen)
        assertTrue(c.press(RemoteKey.UP).toTabs)
    }

    // State-empty

    private fun TestScope.openKids(c: LiveController) {
        browse(c)
        // My channels, News, then Kids.
        c.press(RemoteKey.DOWN, RemoteKey.DOWN); runCurrent()
    }

    @Test fun `a category with no channels says so and its button takes focus`() = runTest {
        val c = live(Data(linkedMapOf("harbour" to null)))
        openKids(c)
        val b = c.state.value.browse!!
        assertEquals("Kids", b.open?.id)
        assertTrue(b.empty)
        assertEquals(1_000L, b.nextUpdate)
        // Focus lands on Back to categories as the panel comes, with no key pressed.
        assertEquals(LiveColumn.CHANNELS, b.column)
        c.press(RemoteKey.OK)
        assertEquals(LiveColumn.CATEGORIES, c.state.value.browse?.column)
        c.press(RemoteKey.OK)
        c.press(RemoteKey.BACK)
        assertEquals(LiveColumn.CATEGORIES, c.state.value.browse?.column)
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen)
    }

    @Test fun `an empty category still loading is not State-empty`() = runTest {
        val data = Data(linkedMapOf("harbour" to null))
        val c = live(data)
        browse(c)
        data.holdPages = true
        c.press(RemoteKey.DOWN, RemoteKey.DOWN); runCurrent()
        assertFalse(c.state.value.browse!!.empty)
        assertFalse(c.state.value.browse!!.listed)
        assertEquals(LiveColumn.CATEGORIES, c.state.value.browse?.column)
        data.held.forEach { it.complete(Unit) }; runCurrent()
        assertTrue(c.state.value.browse!!.empty)
        assertEquals(LiveColumn.CHANNELS, c.state.value.browse?.column)
    }

    @Test fun `a filter that matches nothing is not State-empty`() = runTest {
        val c = live(Data(linkedMapOf("harbour" to null)))
        browse(c)
        c.press(RemoteKey.DOWN); runCurrent()
        c.setFilter("zzz"); runCurrent()
        val b = c.state.value.browse!!
        assertEquals(0, b.total)
        assertTrue(b.listed)
        assertFalse(b.empty)
        c.press(RemoteKey.RIGHT)
        assertEquals(LiveColumn.CATEGORIES, c.state.value.browse?.column)
    }

    @Test fun `State-empty without a known update time has none`() = runTest {
        val data = Data(linkedMapOf("harbour" to null))
        data.next = null
        val c = live(data)
        openKids(c)
        assertTrue(c.state.value.browse!!.empty)
        assertNull(c.state.value.browse!!.nextUpdate)
    }

    @Test fun `up and down from Back to categories move along the categories`() = runTest {
        val c = live(Data(linkedMapOf("harbour" to null)))
        openKids(c)
        c.press(RemoteKey.DOWN); runCurrent()
        assertEquals("Sport", c.state.value.browse?.open?.id)
        assertEquals(LiveColumn.CATEGORIES, c.state.value.browse?.column)
        c.press(RemoteKey.UP); runCurrent()
        assertEquals("Kids", c.state.value.browse?.open?.id)
        c.press(RemoteKey.UP); runCurrent()
        assertEquals("News", c.state.value.browse?.open?.id)
        assertEquals(LiveColumn.CATEGORIES, c.state.value.browse?.column)
    }

    // Review fix 3: a lone subscription offline opens on its categories with the offline bar.

    @Test fun `a lone offline subscription shows the bar on its categories - down past the last one reaches Try again`() = runTest {
        val data = Data(linkedMapOf("harbour" to offline))
        data.retryGate = CompletableDeferred()
        val c = live(data)
        browse(c)
        val s = c.state.value
        assertEquals(LiveScreen.CATEGORIES, s.screen)
        assertEquals("harbour", s.categoriesBar?.id)
        // Landing focus as before: the first category.
        assertEquals(LiveColumn.CATEGORIES, s.browse?.column)
        assertEquals(0, s.browse?.category)
        assertFalse(s.categoryRetry)
        // My channels, News, Kids (whose button takes focus), Sport, then the bar.
        repeat(3) { c.press(RemoteKey.DOWN); runCurrent() }
        assertEquals("Sport", c.state.value.browse?.open?.id)
        c.press(RemoteKey.DOWN)
        assertTrue(c.state.value.categoryRetry)
        c.press(RemoteKey.UP)
        assertFalse(c.state.value.categoryRetry)
        assertEquals("Sport", c.state.value.browse?.open?.id)
        c.press(RemoteKey.DOWN, RemoteKey.OK); runCurrent()
        assertEquals(listOf("harbour"), data.retried)
        assertEquals(setOf("harbour"), c.state.value.retrying)
        data.retryGate!!.complete(Unit); runCurrent()
        assertNull(c.state.value.categoriesBar)
        assertFalse(c.state.value.categoryRetry)
        assertEquals(LiveColumn.CATEGORIES, c.state.value.browse?.column)
    }

    @Test fun `BACK from the categories' Try again returns to the categories`() = runTest {
        val c = live(Data(linkedMapOf("harbour" to offline)))
        browse(c)
        repeat(4) { c.press(RemoteKey.DOWN); runCurrent() }
        assertTrue(c.state.value.categoryRetry)
        c.press(RemoteKey.BACK)
        assertFalse(c.state.value.categoryRetry)
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen)
    }

    @Test fun `a subscription that is fine has no bar on its categories - down at the last one stays`() = runTest {
        val c = live(Data(linkedMapOf("harbour" to null)))
        browse(c)
        assertNull(c.state.value.categoriesBar)
        repeat(4) { c.press(RemoteKey.DOWN); runCurrent() }
        assertFalse(c.state.value.categoryRetry)
        assertEquals("Sport", c.state.value.browse?.open?.id)
    }

    // Review fix 5: categories already open when a refresh says the subscription ended.

    @Test fun `categories open when the provider ends the subscription switch to State-expired at once`() = runTest {
        val data = Data(linkedMapOf("harbour" to null))
        val c = live(data)
        browse(c)
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen)
        data.subs["harbour"] = ended
        c.statusChanged(); runCurrent()
        assertEquals(LiveScreen.ENDED, c.state.value.screen)
        assertEquals("harbour", c.state.value.ended?.id)
        assertEquals(EndedButton.TRY_AGAIN, c.state.value.endedFocus)
        c.press(RemoteKey.BACK)
        assertEquals(LiveScreen.HOME, c.state.value.screen)
    }

    // Review fix 8: a recovery's read of the categories meets a hide, or BACK, before it lands.

    @Test fun `a recovery read made before a hide does not show the hidden category`() = runTest {
        val data = Data(linkedMapOf("harbour" to ended))
        val c = live(data)
        browse(c)
        assertEquals(LiveScreen.ENDED, c.state.value.screen)
        data.categoriesGate = CompletableDeferred()
        data.subs["harbour"] = null
        c.statusChanged(); runCurrent()
        // The read has its list (Kids in it) and waits; meanwhile the page hides Kids.
        data.hiddenCats += "Kids"
        c.refreshCategories(); runCurrent()
        data.categoriesGate!!.complete(Unit); runCurrent()
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen)
        assertEquals(listOf("mine", "News", "Sport"), c.state.value.browse?.categories?.map { it.id })
    }

    @Test fun `BACK while a recovery read is on its way is not undone when it lands`() = runTest {
        val data = Data(linkedMapOf("harbour" to ended))
        val c = live(data)
        browse(c)
        data.categoriesGate = CompletableDeferred()
        data.subs["harbour"] = null
        c.statusChanged(); runCurrent()
        c.press(RemoteKey.BACK)
        assertEquals(LiveScreen.HOME, c.state.value.screen)
        data.categoriesGate!!.complete(Unit); runCurrent()
        assertEquals(LiveScreen.HOME, c.state.value.screen)
        assertNull(c.state.value.browse)
    }
}
