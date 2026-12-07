package com.ielali.simpletv.tv

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LiveControllerTest {

    /** Subscriptions whose categories hold "<category> n" channels; My channels holds [mineCount]. */
    private class FakeData(
        val subs: List<String> = listOf("harbour"),
        val youtube: Int = 0,
        var mineCount: Int = 5,
        /** Categories whose channels the TV no longer shows (F4). */
        var hiddenGroups: Set<String> = emptySet(),
        /** Single channels the TV no longer shows, by key. */
        var hiddenKeys: Set<String> = emptySet(),
        /** Every subscription says some of its categories are hidden (F4). */
        var hiding: Boolean = false,
        var sizes: Map<String, Int> = mapOf("News" to 214, "Sport" to 482, "Kids" to 9),
    ) : LiveData {
        val requests = mutableListOf<Triple<String, String, Int>>()
        /** With [hold] on, every read waits for its own entry here to complete. */
        var hold = false
        val held = mutableListOf<CompletableDeferred<Unit>>()
        /** With [fail] on, every read throws, as a provider that cannot be reached. */
        var fail = false

        private suspend fun wait() {
            if (hold) CompletableDeferred<Unit>().also { held += it }.await()
            if (fail) error("unreachable")
        }

        /** The first My channels number; 0 puts a new channel in front of the others. */
        var mineFirst = 1

        fun mineList() = (mineFirst..mineCount).map { LiveChannel("mine:$it", "Mine $it", number = it, lineupId = "l$it") }

        override suspend fun mine() = mineList()

        override suspend fun sources(): List<LiveSource> = wait().let { buildList {
            add(LiveSource("mine", SourceKind.MINE, "My channels", mineCount))
            subs.forEach { add(LiveSource(it, SourceKind.SUBSCRIPTION, it, sizes.values.sum(), sizes.size, hidden = hiding)) }
            if (youtube > 0) add(LiveSource("youtube", SourceKind.YOUTUBE, "YouTube", youtube))
        } }

        override suspend fun categories(source: LiveSource): List<LiveCategory> = wait().let { when (source.kind) {
            SourceKind.MINE -> listOf(LiveCategory("mine", "My channels", mineCount, CategoryKind.MINE))
            SourceKind.YOUTUBE -> listOf(LiveCategory("youtube", "YouTube", youtube, CategoryKind.YOUTUBE))
            SourceKind.SUBSCRIPTION -> listOf(LiveCategory("mine", "My channels", mineCount, CategoryKind.MINE)) +
                sizes.map { (k, v) -> LiveCategory(k, k, v) }
        } }

        /** The check of whether a channel is shown waits here for the database. */
        var shownGate: CompletableDeferred<Unit>? = null

        override suspend fun shown(channel: LiveChannel): Boolean {
            shownGate?.await()
            return channel.lineupId != null || (channel.key !in hiddenKeys && hiddenGroups.none { channel.key.contains(":$it:") })
        }

        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int): LivePage {
            requests += Triple(category.id, filter, offset)
            wait()
            val all = when (category.kind) {
                CategoryKind.MINE -> mineList()
                else -> (0 until (sizes[category.id] ?: category.count)).map {
                    LiveChannel("${source.id}:${category.id}:$it", "${category.id} $it", providerId = source.id, itemId = "$it")
                }
            }.filter { ch -> filter.split(' ').filter(String::isNotEmpty).all { ch.name.contains(it, ignoreCase = true) } }
            return LivePage(all.size, offset, all.drop(offset).take(limit))
        }
    }

    private fun TestScope.live(data: FakeData = FakeData()): LiveController {
        val c = LiveController(backgroundScope, data)
        c.refreshMine()
        runCurrent()
        return c
    }

    private fun LiveController.press(vararg keys: RemoteKey, rtl: Boolean = false) = keys.map { onKey(it, rtl) }.last()

    private fun TestScope.toBrowse(c: LiveController) {
        c.enter()
        repeat(c.state.value.mine.size) { c.press(RemoteKey.RIGHT) }
        c.press(RemoteKey.OK)
        runCurrent()
    }

    // Home

    @Test fun `home lands on the playing channel`() = runTest {
        val c = live()
        c.startOn("l3")
        c.enter()
        assertEquals(2, c.state.value.homeFocus)
        assertEquals("mine:3", c.state.value.hero?.key)
    }

    @Test fun `the channel to start on waits for My channels`() = runTest {
        val c = LiveController(backgroundScope, FakeData())
        c.startOn("l4")
        c.refreshMine(); runCurrent()
        assertEquals("mine:4", c.state.value.playing?.key)
    }

    @Test fun `with nothing playing home lands on the first card`() = runTest {
        val c = live()
        c.enter()
        assertEquals(0, c.state.value.homeFocus)
    }

    @Test fun `empty My channels lands on the Browse card`() = runTest {
        val c = live(FakeData(mineCount = 0))
        c.enter()
        assertTrue(c.state.value.onBrowseCard)
    }

    @Test fun `resting on a card plays it in the window`() = runTest {
        val c = live()
        c.enter()
        c.press(RemoteKey.RIGHT)
        advanceTimeBy(LiveController.PREVIEW_DELAY_MS - 1); runCurrent()
        assertNull(c.state.value.playing)
        advanceTimeBy(2); runCurrent()
        assertEquals("mine:2", c.state.value.playing?.key)
    }

    @Test fun `passing over cards plays none of them`() = runTest {
        val c = live()
        c.enter()
        c.press(RemoteKey.RIGHT); advanceTimeBy(300)
        c.press(RemoteKey.RIGHT); advanceTimeBy(300)
        c.press(RemoteKey.RIGHT); advanceTimeBy(300); runCurrent()
        assertNull(c.state.value.playing)
        advanceTimeBy(LiveController.PREVIEW_DELAY_MS); runCurrent()
        assertEquals("mine:4", c.state.value.playing?.key)
    }

    @Test fun `OK plays the card at once`() = runTest {
        val c = live()
        c.enter()
        c.press(RemoteKey.RIGHT, RemoteKey.OK); runCurrent()
        assertEquals("mine:2", c.state.value.playing?.key)
    }

    @Test fun `the hero follows focus and falls back to what plays`() = runTest {
        val c = live()
        c.startOn("l1")
        c.enter()
        c.press(RemoteKey.RIGHT)
        assertEquals("mine:2", c.state.value.hero?.key)
        repeat(5) { c.press(RemoteKey.RIGHT) }
        assertTrue(c.state.value.onBrowseCard)
        assertEquals("mine:1", c.state.value.hero?.key)
    }

    @Test fun `the row stops at its ends`() = runTest {
        val c = live()
        c.enter()
        c.press(RemoteKey.LEFT)
        assertEquals(0, c.state.value.homeFocus)
        repeat(20) { c.press(RemoteKey.RIGHT) }
        assertEquals(5, c.state.value.homeFocus)
    }

    @Test fun `arabic mirrors the row`() = runTest {
        val c = live()
        c.enter()
        c.press(RemoteKey.LEFT, rtl = true)
        assertEquals(1, c.state.value.homeFocus)
        c.press(RemoteKey.RIGHT, rtl = true)
        assertEquals(0, c.state.value.homeFocus)
    }

    @Test fun `up past the hero's buttons and BACK on home go to the tab row`() = runTest {
        val c = live()
        c.enter()
        assertFalse(c.press(RemoteKey.UP).toTabs)
        assertTrue(c.press(RemoteKey.UP).toTabs)
        assertFalse(c.state.value.active)
        c.enter()
        assertTrue(c.press(RemoteKey.BACK).toTabs)
    }

    @Test fun `My channels changing keeps focus on the same card`() = runTest {
        val data = FakeData(mineCount = 5)
        val c = LiveController(backgroundScope, data)
        c.refreshMine(); runCurrent()
        c.enter(); c.press(RemoteKey.RIGHT, RemoteKey.RIGHT)
        data.mineFirst = 0
        c.refreshMine(); runCurrent()
        assertEquals(3, c.state.value.homeFocus, "a channel added in front: focus follows Mine 3")
        assertEquals("mine:3", c.state.value.mine[c.state.value.homeFocus].key)
    }

    // Sources

    @Test fun `one subscription opens its categories directly`() = runTest {
        val c = live()
        toBrowse(c)
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen)
        assertEquals("harbour", c.state.value.browse?.source?.id)
    }

    @Test fun `several subscriptions show Sources on the first subscription`() = runTest {
        val c = live(FakeData(subs = listOf("harbour", "dune")))
        toBrowse(c)
        assertEquals(LiveScreen.SOURCES, c.state.value.screen)
        assertEquals("harbour", c.state.value.sources[c.state.value.sourceFocus].id)
        assertEquals(SourceKind.MINE, c.state.value.sources.first().kind)
    }

    @Test fun `a subscription and YouTube are two sources`() = runTest {
        val c = live(FakeData(youtube = 3))
        toBrowse(c)
        assertEquals(LiveScreen.SOURCES, c.state.value.screen)
    }

    @Test fun `no subscription opens My channels as the one source`() = runTest {
        val c = live(FakeData(subs = emptyList()))
        toBrowse(c)
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen)
        assertEquals(SourceKind.MINE, c.state.value.browse?.source?.kind)
    }

    @Test fun `Sources lands on the source last used`() = runTest {
        val c = live(FakeData(subs = listOf("harbour", "dune")))
        toBrowse(c)
        c.press(RemoteKey.RIGHT, RemoteKey.OK); runCurrent()
        assertEquals("dune", c.state.value.browse?.source?.id)
        c.press(RemoteKey.BACK)
        assertEquals(LiveScreen.SOURCES, c.state.value.screen)
        assertEquals("dune", c.state.value.sources[c.state.value.sourceFocus].id)
        c.press(RemoteKey.BACK)
        assertEquals(LiveScreen.HOME, c.state.value.screen)
        assertTrue(c.state.value.onBrowseCard)
        c.press(RemoteKey.OK); runCurrent()
        assertEquals("dune", c.state.value.sources[c.state.value.sourceFocus].id)
    }

    // Categories and channels

    @Test fun `a category hidden from the page leaves the open list for the categories`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN); runCurrent()
        c.press(RemoteKey.RIGHT, RemoteKey.DOWN); runCurrent()
        assertEquals(LiveColumn.CHANNELS, c.state.value.browse?.column)
        data.sizes = mapOf("News" to 214, "Kids" to 9)
        c.refreshCategories(); runCurrent()
        val b = c.state.value.browse!!
        assertEquals(listOf("mine", "News", "Kids"), b.categories.map { it.id })
        assertEquals(LiveColumn.CATEGORIES, b.column)
        assertEquals("Kids", b.open?.id)
        assertEquals(0, b.channel)
        assertEquals(9, b.total)
    }

    @Test fun `a category shown again keeps the open list where it was`() = runTest {
        val data = FakeData(sizes = mapOf("News" to 214, "Kids" to 9))
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN); runCurrent()
        c.press(RemoteKey.RIGHT, RemoteKey.DOWN, RemoteKey.DOWN); runCurrent()
        data.sizes = mapOf("News" to 214, "Sport" to 482, "Kids" to 9)
        c.refreshCategories(); runCurrent()
        val b = c.state.value.browse!!
        assertEquals("News", b.open?.id)
        assertEquals(LiveColumn.CHANNELS, b.column)
        assertEquals(2, b.channel)
    }

    @Test fun `a channel playing full screen from a category just hidden stops`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        assertEquals("harbour:Sport:0", c.player.state.value?.channel?.key)
        data.sizes = mapOf("News" to 214, "Kids" to 9); data.hiddenGroups = setOf("Sport")
        c.refreshCategories(); runCurrent()
        assertNull(c.player.state.value)
        assertNull(c.state.value.playing)
        assertEquals(listOf("mine", "News", "Kids"), c.state.value.browse!!.categories.map { it.id })
    }

    @Test fun `a check that answers late does not close the channel tuned since`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        val hidden = c.player.state.value!!
        assertEquals("harbour:Sport:0", hidden.channel.key)
        data.hiddenGroups = setOf("Sport")
        val gate = CompletableDeferred<Unit>()
        data.shownGate = gate
        c.refreshCategories(); runCurrent()
        // While the TV reads, the viewer tunes one of My channels.
        c.player.open(data.mineList()[1], hidden.place)
        gate.complete(Unit); runCurrent()
        assertEquals("mine:2", c.player.state.value?.channel?.key)
    }

    @Test fun `options on a channel from a category just hidden close`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.MENU)
        assertEquals("harbour:Sport:0", c.editor.state.value.options?.channel?.key)
        data.hiddenGroups = setOf("Sport")
        c.refreshCategories(); runCurrent()
        assertNull(c.editor.state.value.options)
    }

    @Test fun `a check that answers late leaves the number being typed`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        // Back on its row: the window keeps the channel, nothing is full screen.
        c.press(RemoteKey.BACK); runCurrent()
        assertNull(c.player.state.value)
        assertEquals("harbour:Sport:0", c.state.value.playing?.key)
        data.hiddenGroups = setOf("Sport")
        val gate = CompletableDeferred<Unit>()
        data.shownGate = gate
        c.refreshCategories(); runCurrent()
        // While the TV reads, the viewer starts a number.
        c.player.digit(2)
        gate.complete(Unit); runCurrent()
        assertNull(c.state.value.playing)
        assertEquals("2", c.player.digits.value)
    }

    @Test fun `a check that answers late leaves the options opened on another channel`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        c.press(RemoteKey.BACK); runCurrent()
        assertEquals("harbour:Sport:0", c.state.value.playing?.key)
        data.hiddenKeys = setOf("harbour:Sport:0")
        val gate = CompletableDeferred<Unit>()
        data.shownGate = gate
        c.refreshCategories(); runCurrent()
        // While the TV reads about the window's channel, the viewer opens the next row's options.
        c.press(RemoteKey.DOWN); runCurrent()
        c.press(RemoteKey.MENU)
        assertEquals("harbour:Sport:1", c.editor.state.value.options?.channel?.key)
        gate.complete(Unit); runCurrent()
        assertNull(c.state.value.playing)
        assertEquals("harbour:Sport:1", c.editor.state.value.options?.channel?.key)
    }

    @Test fun `a check of the options that answers late leaves those opened since`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.MENU)
        assertEquals("harbour:Sport:0", c.editor.state.value.options?.channel?.key)
        data.hiddenKeys = setOf("harbour:Sport:0")
        val gate = CompletableDeferred<Unit>()
        data.shownGate = gate
        c.refreshCategories(); runCurrent()
        // While the TV reads, the viewer closes them and opens the next row's.
        c.press(RemoteKey.BACK); runCurrent()
        c.press(RemoteKey.DOWN); runCurrent()
        c.press(RemoteKey.MENU)
        assertEquals("harbour:Sport:1", c.editor.state.value.options?.channel?.key)
        gate.complete(Unit); runCurrent()
        assertEquals("harbour:Sport:1", c.editor.state.value.options?.channel?.key)
    }

    // What the PIN showed leaves with it (F4, ADR-036)

    @Test fun `a channel tuned while the PIN showed hidden categories closes the moment they hide`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.hiddenShown()
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        assertEquals("harbour:Sport:0", c.player.state.value?.channel?.key)
        // The database is not asked: it may answer after Telly is back in front.
        data.shownGate = CompletableDeferred()
        c.hiddenHid()
        assertNull(c.player.state.value)
        assertNull(c.state.value.playing)
    }

    @Test fun `the window lets go of a channel tuned while the PIN showed hidden categories`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.hiddenShown()
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        c.press(RemoteKey.BACK); runCurrent()
        assertNull(c.player.state.value)
        assertEquals("harbour:Sport:0", c.state.value.playing?.key)
        c.hiddenHid()
        assertNull(c.state.value.playing)
        assertNull(c.state.value.heroFocus)
    }

    @Test fun `the hero's buttons go with a channel tuned while the PIN showed hidden categories`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.hiddenShown()
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        // Back to its row, to Home, and up to Watch and Add under its name.
        c.press(RemoteKey.BACK); runCurrent()
        c.press(RemoteKey.BACK); runCurrent()
        assertEquals(LiveScreen.HOME, c.state.value.screen)
        c.press(RemoteKey.UP)
        assertEquals(0, c.state.value.heroFocus)
        assertEquals("harbour:Sport:0", c.state.value.hero?.key)
        c.hiddenHid()
        assertNull(c.state.value.hero?.takeIf { it.lineupId == null })
        assertNull(c.state.value.heroFocus)
        assertEquals(emptyList(), c.state.value.heroButtons)
    }

    @Test fun `options opened while the PIN showed hidden categories close the moment they hide`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.hiddenShown()
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.MENU)
        assertEquals("harbour:Sport:0", c.editor.state.value.options?.channel?.key)
        c.hiddenHid()
        assertNull(c.editor.state.value.options)
    }

    @Test fun `the channel that was on before the PIN showed hidden categories stays`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        c.press(RemoteKey.BACK); runCurrent()
        c.hiddenShown()
        // Told twice, as by the Settings item and by word of it: the first telling counts.
        c.hiddenShown()
        c.hiddenHid()
        assertEquals("harbour:Sport:0", c.state.value.playing?.key)
    }

    @Test fun `a channel tuned under the PIN after another was on closes and the first is not brought back`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        c.press(RemoteKey.BACK); runCurrent()
        c.hiddenShown()
        c.press(RemoteKey.DOWN); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        assertEquals("harbour:Sport:1", c.player.state.value?.channel?.key)
        // Word of the reveal comes round again while it is on: what was on before it is not read anew.
        c.hiddenShown()
        c.hiddenHid()
        assertNull(c.player.state.value)
        assertNull(c.state.value.playing)
    }

    @Test fun `the channel from before the PIN closes when it was tuned again under it`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        c.press(RemoteKey.BACK); runCurrent()
        c.hiddenShown()
        c.press(RemoteKey.OK); runCurrent()
        assertEquals("harbour:Sport:0", c.player.state.value?.channel?.key)
        c.hiddenHid()
        assertNull(c.player.state.value)
        assertNull(c.state.value.playing)
    }

    @Test fun `the channel from before the PIN leaves the window when it was tuned again under it`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        c.press(RemoteKey.BACK); runCurrent()
        c.hiddenShown()
        c.press(RemoteKey.OK); runCurrent()
        c.press(RemoteKey.BACK); runCurrent()
        assertEquals("harbour:Sport:0", c.state.value.playing?.key)
        c.hiddenHid()
        assertNull(c.state.value.playing)
    }

    @Test fun `the channel from before the PIN found again in Search under it closes`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        val before = c.player.state.value!!
        c.press(RemoteKey.BACK); runCurrent()
        c.hiddenShown()
        c.play(before.channel, before.place); runCurrent()
        c.player.onKey(RemoteKey.BACK); runCurrent()
        assertEquals("harbour:Sport:0", c.state.value.playing?.key)
        c.hiddenHid()
        assertNull(c.state.value.playing)
    }

    @Test fun `options opened under the PIN on the channel from before it close`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        c.press(RemoteKey.BACK); runCurrent()
        c.hiddenShown()
        c.press(RemoteKey.MENU)
        assertEquals("harbour:Sport:0", c.editor.state.value.options?.channel?.key)
        c.hiddenHid()
        assertNull(c.editor.state.value.options)
        // Nothing was tuned: the window keeps the channel it had before the PIN.
        assertEquals("harbour:Sport:0", c.state.value.playing?.key)
    }

    @Test fun `a step still being read when hidden categories hide lands nowhere`() = runTest {
        val data = FakeData()
        val c = live(data)
        c.hiddenShown()
        // One of My channels, chosen from a category the PIN showed: up and down move through that list.
        val sport = Place(LiveSource("harbour", SourceKind.SUBSCRIPTION, "harbour", 705, 3), LiveCategory("Sport", "Sport", 482), "", 3, 482)
        c.play(data.mineList()[1], sport); runCurrent()
        data.hold = true
        c.player.onKey(RemoteKey.UP); runCurrent()
        assertEquals(1, data.held.size)
        c.hiddenHid()
        data.hold = false
        data.held.single().complete(Unit); runCurrent()
        val p = c.player.state.value!!
        assertEquals("mine:2", p.channel.key)
        // Up and down are My channels' from here on, and BACK returns to its card.
        assertTrue(p.place.mine)
        assertEquals(1, p.place.index)
        c.player.onKey(RemoteKey.UP); runCurrent()
        assertEquals("mine:3", c.player.state.value?.channel?.key)
    }

    @Test fun `a number being typed outlives the channel that closes under it`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.hiddenShown()
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        c.press(RemoteKey.DIGIT_2)
        c.hiddenHid()
        assertNull(c.player.state.value)
        assertEquals("2", c.player.digits.value)
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertEquals("mine:2", c.player.state.value?.channel?.key)
    }

    @Test fun `a number being typed outlives a channel whose category was just hidden`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        c.press(RemoteKey.DIGIT_2)
        data.hiddenGroups = setOf("Sport")
        c.refreshCategories(); runCurrent()
        assertNull(c.player.state.value)
        assertEquals("2", c.player.digits.value)
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertEquals("mine:2", c.player.state.value?.channel?.key)
    }

    @Test fun `My channels stay on when hidden categories hide again`() = runTest {
        val data = FakeData()
        val c = live(data)
        c.hiddenShown()
        c.enter()
        c.press(RemoteKey.RIGHT, RemoteKey.OK); runCurrent()
        assertEquals("mine:2", c.player.state.value?.channel?.key)
        c.hiddenHid()
        assertEquals("mine:2", c.player.state.value?.channel?.key)
        assertEquals("mine:2", c.state.value.playing?.key)
    }

    @Test fun `a channel taken out of My channels under the PIN closes when hidden categories hide`() = runTest {
        val data = FakeData()
        val c = live(data)
        c.hiddenShown()
        // One of My channels, chosen from a category the PIN showed.
        val sport = Place(LiveSource("harbour", SourceKind.SUBSCRIPTION, "harbour", 705, 3), LiveCategory("Sport", "Sport", 482), "", 3, 482)
        c.play(data.mineList()[4], sport); runCurrent()
        // The page takes it out of My channels while it plays: it is a subscription's channel again.
        data.mineCount = 4
        c.refreshMine(); runCurrent()
        assertEquals("mine:5", c.player.state.value?.channel?.key)
        c.hiddenHid()
        assertNull(c.player.state.value)
        assertNull(c.state.value.playing)
    }

    @Test fun `a card taken out of My channels under the PIN closes when hidden categories hide`() = runTest {
        val data = FakeData()
        val c = live(data)
        c.hiddenShown()
        c.enter()
        repeat(4) { c.press(RemoteKey.RIGHT) }
        c.press(RemoteKey.OK); runCurrent()
        assertEquals("mine:5", c.player.state.value?.channel?.key)
        assertTrue(c.player.state.value!!.place.mine)
        data.mineCount = 4
        c.refreshMine(); runCurrent()
        c.hiddenHid()
        assertNull(c.player.state.value)
        assertNull(c.state.value.playing)
    }

    @Test fun `the window lets go of a card taken out of My channels under the PIN`() = runTest {
        val data = FakeData()
        val c = live(data)
        c.hiddenShown()
        c.enter()
        repeat(4) { c.press(RemoteKey.RIGHT) }
        c.press(RemoteKey.OK); runCurrent()
        data.mineCount = 4
        c.refreshMine(); runCurrent()
        // BACK from full screen leaves it in the window, though its card is gone.
        c.press(RemoteKey.BACK); runCurrent()
        assertNull(c.player.state.value)
        assertEquals("mine:5", c.state.value.playing?.key)
        c.hiddenHid()
        assertNull(c.state.value.playing)
    }

    @Test fun `a list of My channels is kept when hidden categories hide`() = runTest {
        val data = FakeData()
        val c = live(data)
        c.hiddenShown()
        // My channels as a subscription lists them, filtered with the household's own words: nothing the PIN showed.
        val place = Place(
            LiveSource("harbour", SourceKind.SUBSCRIPTION, "harbour", 705, 3),
            LiveCategory("mine", "My channels", 5, CategoryKind.MINE), "Mine", 1, 5,
        )
        c.play(data.mineList()[1], place); runCurrent()
        c.hiddenHid()
        assertEquals("mine:2", c.player.state.value?.channel?.key)
        assertEquals(place, c.player.state.value?.place)
    }

    @Test fun `Telly leaving the screen without the PIN closes no channel`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        c.hiddenHid()
        assertEquals("harbour:Sport:0", c.player.state.value?.channel?.key)
        assertEquals("harbour:Sport:0", c.state.value.playing?.key)
    }

    @Test fun `a channel tuned after hidden categories hid stays when Telly leaves the screen`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.hiddenShown()
        c.hiddenHid()
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.OK); runCurrent()
        // Telly leaves the screen: told again that they are hidden, with nothing shown since.
        c.hiddenHid()
        assertEquals("harbour:Sport:0", c.player.state.value?.channel?.key)
    }

    @Test fun `My channels keep playing when their category is hidden`() = runTest {
        val data = FakeData()
        val c = live(data)
        c.startOn("l2")
        data.hiddenGroups = setOf("Sport", "News", "Kids")
        c.refreshCategories(); runCurrent()
        assertEquals("mine:2", c.state.value.playing?.key)
    }

    @Test fun `keys pressed while the categories are read again are kept`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN); runCurrent()
        data.hold = true
        c.refreshCategories(); runCurrent()
        // Sources read; the categories' read is now on its way.
        data.held.removeFirst().complete(Unit); runCurrent()
        assertEquals(1, data.held.size)
        c.press(RemoteKey.DOWN)
        data.hold = false
        data.held.toList().forEach { it.complete(Unit) }; runCurrent()
        assertEquals("Sport", c.state.value.browse?.open?.id)
    }

    @Test fun `Sources are read again when categories are hidden`() = runTest {
        val data = FakeData(subs = listOf("harbour", "dune"))
        val c = live(data)
        toBrowse(c)
        data.sizes = mapOf("News" to 214)
        c.refreshCategories(); runCurrent()
        assertEquals(214, c.state.value.sources.first { it.id == "dune" }.channels)
    }

    @Test fun `the open source learns that categories were hidden`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        assertFalse(c.state.value.browse!!.source.hidden)
        data.hiding = true
        c.refreshCategories(); runCurrent()
        assertTrue(c.state.value.browse!!.source.hidden)
    }

    @Test fun `categories open on the first with its first page`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        val b = c.state.value.browse!!
        assertEquals(0, b.category)
        assertEquals(LiveColumn.CATEGORIES, b.column)
        assertEquals(5, b.total)
        assertEquals(listOf(Triple("mine", "", 0)), data.requests)
    }

    @Test fun `moving through categories shows each one's channels`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN); runCurrent()
        val b = c.state.value.browse!!
        assertEquals("Sport", b.open?.id)
        assertEquals(482, b.total)
        assertEquals(listOf("Sport 0", "Sport 1", "Sport 2", "Sport 3", "Sport 4", "Sport 5"), b.rows.map { it?.name })
    }

    @Test fun `channels page by fifty as focus moves down`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        data.requests.clear()
        repeat(35) { c.press(RemoteKey.DOWN) }
        runCurrent()
        assertEquals(emptyList(), data.requests)
        repeat(5) { c.press(RemoteKey.DOWN) }
        runCurrent()
        // Rows 35–40 on screen: the next page is fetched before it is reached, once.
        assertEquals(listOf(Triple("Sport", "", 50)), data.requests)
        repeat(20) { c.press(RemoteKey.DOWN) }
        runCurrent()
        val b = c.state.value.browse!!
        assertEquals(60, b.channel)
        assertEquals("Sport 60", b.rows[b.channel - b.firstChannel]?.name)
        assertTrue(b.channel - b.firstChannel in 0 until LiveController.VISIBLE_CHANNELS)
    }

    @Test fun `rows still loading are empty then filled`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        repeat(10) { c.onKey(RemoteKey.CHANNEL_DOWN, false) }
        val before = c.state.value.browse!!
        assertEquals(60, before.channel)
        assertTrue(before.rows.any { it == null })
        runCurrent()
        assertTrue(c.state.value.browse!!.rows.all { it != null })
    }

    @Test fun `channel down and page down move a screenful`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.CHANNEL_DOWN)
        assertEquals(6, c.state.value.browse!!.channel)
        c.press(RemoteKey.PAGE_DOWN)
        assertEquals(12, c.state.value.browse!!.channel)
        c.press(RemoteKey.CHANNEL_UP)
        assertEquals(6, c.state.value.browse!!.channel)
    }

    @Test fun `a held arrow speeds up`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.onKey(RemoteKey.DOWN, false)
        repeat(LiveController.ACCEL_AFTER - 1) { c.onKey(RemoteKey.DOWN, false, repeat = true) }
        val slow = c.state.value.browse!!.channel
        assertEquals(LiveController.ACCEL_AFTER, slow)
        c.onKey(RemoteKey.DOWN, false, repeat = true)
        assertEquals(slow + 3, c.state.value.browse!!.channel)
        repeat(LiveController.FAST_AFTER) { c.onKey(RemoteKey.DOWN, false, repeat = true) }
        val fast = c.state.value.browse!!.channel
        c.onKey(RemoteKey.DOWN, false, repeat = true)
        assertEquals(fast + 10, c.state.value.browse!!.channel)
        // Let go and press again: one row.
        c.onKey(RemoteKey.DOWN, false)
        assertEquals(fast + 11, c.state.value.browse!!.channel)
    }

    @Test fun `the list stops at its last channel`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        repeat(20) { c.press(RemoteKey.DOWN) }
        runCurrent()
        val b = c.state.value.browse!!
        assertEquals(8, b.channel)
        assertEquals(3, b.firstChannel)
    }

    @Test fun `only a few pages are kept`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        repeat(60) { c.press(RemoteKey.CHANNEL_DOWN); runCurrent() }
        data.requests.clear()
        repeat(60) { c.press(RemoteKey.CHANNEL_UP); runCurrent() }
        assertTrue(data.requests.any { it.third == 0 }, "the first page was dropped and read again")
    }

    @Test fun `left and right move between the lists mirrored in arabic`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.LEFT, rtl = true); runCurrent()
        assertEquals(LiveColumn.CHANNELS, c.state.value.browse!!.column)
        c.press(RemoteKey.RIGHT, rtl = true)
        assertEquals(LiveColumn.CATEGORIES, c.state.value.browse!!.column)
    }

    @Test fun `OK on a channel plays it full screen in its list`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.DOWN, RemoteKey.OK)
        val p = c.player.state.value!!
        assertEquals("harbour:Sport:1", p.channel.key)
        assertEquals(1, p.place.index)
        assertEquals(482, p.place.total)
        assertEquals("Sport", p.place.category.id)
        runCurrent()
        assertEquals("harbour:Sport:1", c.state.value.playing?.key)
    }

    @Test fun `BACK from full screen lands on the channel's row`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.DOWN, RemoteKey.OK)
        c.press(RemoteKey.UP, RemoteKey.UP); runCurrent()
        assertEquals("Sport 3", c.player.state.value?.channel?.name, "up and down stay in Sport")
        c.press(RemoteKey.BACK); runCurrent()
        assertNull(c.player.state.value)
        val b = c.state.value.browse!!
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen)
        assertEquals(LiveColumn.CHANNELS, b.column)
        assertEquals(3, b.channel)
        assertEquals("Sport 3", b.rows[b.channel - b.firstChannel]?.name)
        assertEquals("harbour:Sport:3", c.state.value.playing?.key)
    }

    @Test fun `a filtered list keeps its filter across full screen`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN); runCurrent()
        c.setFilter("48"); runCurrent()
        c.press(RemoteKey.RIGHT, RemoteKey.DOWN, RemoteKey.OK)
        c.press(RemoteKey.UP); runCurrent()
        assertEquals("Sport 248", c.player.state.value?.channel?.name)
        c.press(RemoteKey.BACK); runCurrent()
        val b = c.state.value.browse!!
        assertEquals("48", b.filter)
        assertEquals(2, b.channel)
        assertEquals("Sport 248", b.rows[b.channel - b.firstChannel]?.name)
    }

    @Test fun `OK on a My channels card plays full screen and BACK returns to the card`() = runTest {
        val c = live()
        c.enter()
        c.press(RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.OK)
        assertEquals("mine:3", c.player.state.value?.channel?.key)
        assertTrue(c.player.state.value!!.place.mine)
        c.press(RemoteKey.UP); runCurrent()
        c.press(RemoteKey.BACK)
        assertEquals(LiveScreen.HOME, c.state.value.screen)
        assertEquals(3, c.state.value.homeFocus, "on Mine 4's card, where up took it")
        assertEquals("mine:4", c.state.value.playing?.key)
    }

    @Test fun `OK on a My channels entry in Categories returns to its card`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.OK)
        assertEquals("mine:3", c.player.state.value?.channel?.key)
        c.press(RemoteKey.BACK); runCurrent()
        val b = c.state.value.browse!!
        assertEquals("mine", b.open?.id, "My channels within the subscription is a category like the others")
        assertEquals(2, b.channel)
    }

    @Test fun `numbers tune My channels from Live TV's screens`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.DIGIT_4)
        assertEquals("4", c.player.digits.value)
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen, "nothing moves while typing")
        c.press(RemoteKey.OK); runCurrent()
        assertEquals(4, c.player.state.value?.channel?.number)
        c.press(RemoteKey.BACK)
        assertEquals(LiveScreen.HOME, c.state.value.screen, "a My channels number returns to its card")
        assertEquals(3, c.state.value.homeFocus)
    }

    @Test fun `Full mode opening again drops a number being typed`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.DIGIT_4)
        c.reset()
        assertEquals("", c.player.digits.value)
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertNull(c.player.state.value)
    }

    @Test fun `BACK drops typed numbers before it steps back`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.DIGIT_4, RemoteKey.BACK)
        assertEquals("", c.player.digits.value)
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen)
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertNull(c.player.state.value)
    }

    @Test fun `numbers are the keyboard's while the filter is typed`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.UP, RemoteKey.OK)
        assertFalse(c.press(RemoteKey.DIGIT_4).handled)
        assertEquals("", c.player.digits.value)
    }

    @Test fun `Categories lands on the category and channel last used`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        repeat(70) { c.press(RemoteKey.DOWN) }
        runCurrent()
        c.press(RemoteKey.BACK)
        assertEquals(LiveScreen.HOME, c.state.value.screen)
        assertTrue(c.state.value.onBrowseCard)
        data.requests.clear()
        c.press(RemoteKey.OK); runCurrent()
        val b = c.state.value.browse!!
        assertEquals("Sport", b.open?.id)
        assertEquals(LiveColumn.CATEGORIES, b.column)
        assertEquals(70, b.channel)
        assertEquals("Sport 70", b.rows[b.channel - b.firstChannel]?.name)
        assertEquals(Triple("Sport", "", 50), data.requests.first(), "reads the page focus is on, not the first")
    }

    @Test fun `up from the lists reaches the filter and the tab row`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.UP)
        assertEquals(LiveColumn.FILTER, c.state.value.browse!!.column)
        assertTrue(c.press(RemoteKey.UP).toTabs)
        c.enter()
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen, "back down from the tabs to where it was")
        c.press(RemoteKey.LEFT)
        assertEquals(LiveColumn.CATEGORIES, c.state.value.browse!!.column)
        assertTrue(c.press(RemoteKey.UP).toTabs, "up from the first category")
    }

    @Test fun `the filter's QR code lets a phone fill it and closes with it`() = runTest {
        val c = live()
        val form = TvForm(backgroundScope, newToken = { "tok" }, submit = { _, _ -> null })
        c.form = form
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.UP, RemoteKey.OK)
        assertEquals(FormKind.FILTER, form.state.value?.kind)
        // The form is the phone's half only: the keyboard keeps the keys.
        assertFalse(form.hasKeys)
        form.fill("tok", mapOf("filter" to " 48 ")); runCurrent()
        val b = c.state.value.browse!!
        assertEquals("48", b.filter)
        assertFalse(b.editingFilter)
        assertNull(form.state.value)
        // Typed on the TV, Done closes it too.
        c.press(RemoteKey.OK)
        assertTrue(form.isOpen)
        c.setFilter("4"); runCurrent()
        assertNull(form.state.value)
    }

    @Test fun `the filter's form closes when its category is hidden from the page`() = runTest {
        val data = FakeData()
        val c = live(data)
        val form = TvForm(backgroundScope, newToken = { "tok" }, submit = { _, _ -> null })
        c.form = form
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.UP, RemoteKey.OK)
        assertTrue(form.isOpen)
        data.sizes = mapOf("News" to 214, "Kids" to 9)
        c.refreshCategories(); runCurrent()
        assertFalse(c.state.value.browse!!.editingFilter)
        assertNull(form.state.value)
    }

    @Test fun `the filter narrows the open category and BACK clears it`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.UP, RemoteKey.OK)
        assertTrue(c.state.value.browse!!.editingFilter)
        // The keyboard has the keys while it is open.
        assertFalse(c.onKey(RemoteKey.DIGIT_4, false).handled)
        assertFalse(c.onKey(RemoteKey.LEFT, false).handled)
        c.setFilter(" 48 "); runCurrent()
        var b = c.state.value.browse!!
        assertEquals("48", b.filter)
        assertFalse(b.editingFilter)
        assertEquals(LiveColumn.FILTER, b.column)
        assertEquals(listOf("Sport 48", "Sport 148", "Sport 248", "Sport 348", "Sport 448"), b.rows.map { it?.name }.take(5))
        assertEquals(7, b.total)
        c.press(RemoteKey.DOWN, RemoteKey.BACK); runCurrent()
        b = c.state.value.browse!!
        assertEquals("", b.filter)
        assertEquals(482, b.total)
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen, "the first BACK only cleared the filter")
    }

    @Test fun `BACK with the keyboard gone keeps what was typed`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.UP, RemoteKey.OK)
        c.typeFilter("4")
        c.typeFilter("48")
        c.press(RemoteKey.BACK); runCurrent()
        val b = c.state.value.browse!!
        assertFalse(b.editingFilter)
        assertEquals("48", b.filter)
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen)
    }

    @Test fun `while typing even held keys are the keyboard's`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.RIGHT); runCurrent()
        c.press(RemoteKey.UP, RemoteKey.OK)
        assertTrue(c.state.value.browse!!.editingFilter)
        assertFalse(c.onKey(RemoteKey.DOWN, false, repeat = true).handled)
        assertFalse(c.onKey(RemoteKey.CHANNEL_DOWN, false).handled)
        assertTrue(c.state.value.browse!!.editingFilter)
    }

    @Test fun `a page read for an earlier list is dropped`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        data.hold = true
        c.press(RemoteKey.DOWN, RemoteKey.DOWN) // News, then Sport: two reads waiting
        c.press(RemoteKey.DOWN, RemoteKey.UP) // Kids, then Sport again
        runCurrent()
        data.held.last().complete(Unit); runCurrent()
        c.press(RemoteKey.RIGHT, RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.DOWN)
        data.hold = false
        data.held.forEach { it.complete(Unit) }; runCurrent()
        val b = c.state.value.browse!!
        assertEquals("Sport", b.open?.id)
        assertEquals(482, b.total)
        assertEquals(3, b.channel, "the earlier Sport read did not move focus back")
        assertEquals("Sport 3", b.rows[b.channel - b.firstChannel]?.name)
    }

    @Test fun `keys pressed before the first page lands are kept`() = runTest {
        val data = FakeData()
        val c = live(data)
        toBrowse(c)
        data.hold = true
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT)
        repeat(8) { c.press(RemoteKey.DOWN) }
        assertEquals(8, c.state.value.browse!!.channel)
        data.hold = false
        data.held.forEach { it.complete(Unit) }; runCurrent()
        val b = c.state.value.browse!!
        assertEquals(8, b.channel)
        assertEquals("Sport 8", b.rows[b.channel - b.firstChannel]?.name)
    }

    @Test fun `BACK drops a source still opening`() = runTest {
        val data = FakeData(subs = listOf("harbour", "dune"))
        val c = live(data)
        toBrowse(c)
        assertEquals(LiveScreen.SOURCES, c.state.value.screen)
        data.hold = true
        c.press(RemoteKey.OK, RemoteKey.BACK)
        data.held.forEach { it.complete(Unit) }; runCurrent()
        assertEquals(LiveScreen.HOME, c.state.value.screen)
        assertNull(c.state.value.browse)
    }

    @Test fun `reset closes full screen and forgets places`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        repeat(5) { c.press(RemoteKey.DOWN) }
        c.press(RemoteKey.OK)
        c.reset()
        assertNull(c.player.state.value, "reset closes full screen")
        toBrowse(c)
        val b = c.state.value.browse!!
        assertEquals("mine", b.open?.id, "reset forgets places")
        assertEquals(0, b.channel)
    }

    @Test fun `a read that fails leaves the screen and is asked again`() = runTest {
        val data = FakeData()
        val c = live(data)
        c.enter()
        repeat(5) { c.press(RemoteKey.RIGHT) }
        data.fail = true
        c.press(RemoteKey.OK); runCurrent()
        assertEquals(LiveScreen.HOME, c.state.value.screen, "no sources read: still on Home")
        data.fail = false
        c.press(RemoteKey.OK); runCurrent()
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen)
        data.fail = true
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT); runCurrent()
        assertTrue(c.state.value.browse!!.rows.all { it == null })
        data.fail = false
        c.press(RemoteKey.DOWN); runCurrent()
        val b = c.state.value.browse!!
        assertEquals("Sport 1", b.rows[b.channel - b.firstChannel]?.name)
    }

    @Test fun `a filter is dropped on another category`() = runTest {
        val c = live()
        toBrowse(c)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN); runCurrent()
        c.setFilter("4"); runCurrent()
        c.press(RemoteKey.LEFT, RemoteKey.DOWN); runCurrent()
        assertEquals("", c.state.value.browse!!.filter)
        assertEquals(9, c.state.value.browse!!.total)
    }

    @Test fun `a held OK or BACK acts once`() = runTest {
        val c = live()
        toBrowse(c)
        assertTrue(c.onKey(RemoteKey.BACK, false, repeat = true).handled)
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen)
        assertTrue(c.onKey(RemoteKey.OK, false, repeat = true).handled)
        assertEquals(LiveColumn.CATEGORIES, c.state.value.browse!!.column)
    }

    @Test fun `keys Live TV has no use for go to the system`() = runTest {
        val c = live()
        c.enter()
        assertFalse(c.press(RemoteKey.PLAY_PAUSE).handled)
        assertFalse(c.onKey(null, false).handled)
    }

    @Test fun `reset returns to Home and forgets places`() = runTest {
        val c = live(FakeData(subs = listOf("harbour", "dune")))
        toBrowse(c)
        c.press(RemoteKey.RIGHT, RemoteKey.OK); runCurrent()
        c.reset()
        assertEquals(LiveScreen.HOME, c.state.value.screen)
        assertNull(c.state.value.browse)
        toBrowse(c)
        assertEquals("harbour", c.state.value.sources[c.state.value.sourceFocus].id)
    }

    @Test fun `touch actions`() = runTest {
        val c = live(FakeData(subs = listOf("harbour", "dune")))
        c.chooseHome(1)
        assertEquals("mine:2", c.player.state.value?.channel?.key)
        c.press(RemoteKey.BACK)
        c.chooseHome(5); runCurrent()
        assertEquals(LiveScreen.SOURCES, c.state.value.screen)
        c.chooseSource(2); runCurrent()
        assertEquals("dune", c.state.value.browse?.source?.id)
        c.chooseCategoryAt(2); runCurrent()
        assertEquals("Sport", c.state.value.browse?.open?.id)
        c.chooseChannel(3)
        assertEquals("dune:Sport:3", c.player.state.value?.channel?.key)
        assertEquals(3, c.player.state.value?.place?.index, "the row touched, so up and down and BACK start there")
    }

    @Test fun `the window moves as little as it can`() {
        assertEquals(0, LiveController.window(3, 0, 100, 6))
        assertEquals(1, LiveController.window(6, 0, 100, 6))
        assertEquals(4, LiveController.window(4, 10, 100, 6))
        assertEquals(94, LiveController.window(99, 0, 100, 6))
        assertEquals(0, LiveController.window(4, 3, 5, 6))
    }
}
