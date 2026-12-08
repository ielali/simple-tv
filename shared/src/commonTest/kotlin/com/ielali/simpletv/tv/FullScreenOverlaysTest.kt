package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.Programme
import com.ielali.simpletv.player.PlaybackState
import com.ielali.simpletv.player.QueueKeys
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Full screen's channel list (board Mini-list) and Options (board Options over the video), M7b slice 3:
 * one route through the shell whichever tab full screen was opened from (Live TV, the Guide, Search).
 */
class FullScreenOverlaysTest {

    private class Data(
        mineNumbers: List<Int> = (1..9).toList(),
        /** My channels' third entry is a film channel (ADR-019), its fourth a YouTube playlist (ADR-023). */
        special: Boolean = false,
    ) : LiveData, SearchData {
        var mine = mineNumbers.mapIndexed { i, n ->
            LiveChannel(
                "m${i + 1}", "Mine ${i + 1}", number = n, lineupId = "l${i + 1}",
                queue = special && i == 2, youtube = special && i == 3, playlist = special && i == 3,
            )
        }
        val subs = (1..120).map { LiveChannel("item:p:$it", "Orbit $it", providerId = "p", itemId = "$it", providerNumber = 100 + it) }
        val hidden = mutableSetOf<String>()
        /** Categories the page has hidden (F4): gone from Categories, and their reads come back empty. */
        val hiddenCats = mutableSetOf<String>()
        /** Set: the next read of the subscription's category waits for it. */
        var gate: CompletableDeferred<Unit>? = null
        var reads = 0
        val source = LiveSource("p", SourceKind.SUBSCRIPTION, "Harbour", 120)
        val news = LiveCategory("news", "News", 120)

        override suspend fun mine() = mine
        override suspend fun sources() = listOf(LiveSource("mine", SourceKind.MINE, "My channels", mine.size), source)
        override suspend fun categories(source: LiveSource) =
            if (source.kind == SourceKind.MINE) listOf(LiveCategory("mine", "", mine.size, CategoryKind.MINE)) else listOf(news).filter { it.id !in hiddenCats }
        override suspend fun shown(channel: LiveChannel) = channel.key !in hidden
        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int): LivePage {
            if (category.kind == CategoryKind.MINE) return LivePage(mine.size, offset, mine.drop(offset).take(limit))
            reads++
            // The page is what the database held when asked: a read held at the gate lands stale.
            val list = subs.filter {
                category.id !in hiddenCats && it.key !in hidden && (category.kind != CategoryKind.SEARCH || filter.lowercase() in it.name.lowercase())
            }
            val page = LivePage(list.size, offset, list.drop(offset).take(limit))
            gate?.let { g -> gate = null; g.await() }
            return page
        }
        override suspend fun add(channel: LiveChannel): Int? {
            val n = (mine.mapNotNull { it.number }.maxOrNull() ?: 0) + 1
            mine = mine + LiveChannel("m$n", channel.name, number = n, lineupId = "l$n", providerId = channel.providerId, itemId = channel.itemId)
            return n
        }
        override suspend fun remove(channel: LiveChannel) { mine = mine.filter { it.lineupId != channel.lineupId } }
        override suspend fun counts(query: String) = mapOf(CatalogType.LIVE to subs.count { query.lowercase() in it.name.lowercase() })
        override suspend fun find(query: String, type: CatalogType?, offset: Int, limit: Int): SearchPage {
            val found = subs.filter { query.lowercase() in it.name.lowercase() }
                .map { SearchHit(it.key, CatalogType.LIVE, it.name, providerId = "p", itemId = it.itemId!!) }
            return SearchPage(found.size, found.drop(offset).take(limit))
        }
    }

    private object NoProgrammes : GuideData {
        override suspend fun keys(rows: List<LiveChannel>) = rows.associate { it.key to emptyList<String>() }
        override suspend fun programmes(keys: Collection<String>, from: Long, to: Long) = emptyMap<String, List<Programme>>()
        override fun keptUntil() = Long.MAX_VALUE
    }

    private class Rig(val shell: ShellController, val live: LiveController, val guide: GuideController, val search: SearchController, val data: Data) {
        val player get() = live.player
        val list get() = live.player.miniList.state.value
        val options get() = live.editor.state.value.options
    }

    private fun TestScope.rig(data: Data = Data()): Rig {
        val live = LiveController(backgroundScope, data)
        live.refreshMine(); runCurrent()
        val guide = GuideController(backgroundScope, live, data, NoProgrammes, clock = { 1_000_000_000_000L + testScheduler.currentTime }, zone = { TimeZone.UTC })
        val search = SearchController(backgroundScope, data)
        return Rig(ShellController(live, search = search, guide = guide), live, guide, search, data)
    }

    private fun TestScope.press(r: Rig, vararg keys: RemoteKey, rtl: Boolean = false): ShellResult {
        val res = keys.map { r.shell.onKey(it, rtl = rtl) }.last()
        runCurrent()
        return res
    }

    /** Live TV: down into Home, right to the card [n] (1-based), OK plays it full screen. */
    private fun TestScope.playFromHome(r: Rig, n: Int = 1) {
        press(r, RemoteKey.DOWN)
        repeat(n - 1) { press(r, RemoteKey.RIGHT) }
        press(r, RemoteKey.OK)
        assertEquals("m$n", assertNotNull(r.player.state.value).channel.key)
    }

    /** The Guide's tab: OK on its first row plays full screen from the Guide. */
    private fun TestScope.playFromGuide(r: Rig) {
        press(r, RemoteKey.RIGHT, RemoteKey.DOWN)
        press(r, RemoteKey.DOWN, RemoteKey.OK)
        assertEquals(PlayOrigin.GUIDE, assertNotNull(r.player.state.value).origin)
    }

    /** Search for "orbit", then OK on the first result. */
    private fun TestScope.playFromSearch(r: Rig) {
        repeat(Tab.SEARCH.ordinal) { press(r, RemoteKey.RIGHT) }
        press(r, RemoteKey.DOWN)
        val rows = r.search.state.value.rows
        "orbit".forEach { c -> val row = rows.indexOfFirst { k -> k.any { it.text == c.toString() } }; r.search.tapKey(row, rows[row].indexOfFirst { it.text == c.toString() }) }
        advanceTimeBy(SearchController.PAUSE_MS + 1); runCurrent()
        while (r.search.state.value.area == SearchArea.KEYS) press(r, RemoteKey.RIGHT)
        press(r, RemoteKey.OK)
        assertEquals(CategoryKind.SEARCH, assertNotNull(r.player.state.value).place.category.kind)
    }

    // The Mini-list

    @Test fun `LEFT over a live channel opens the list on the channel playing and BACK closes only the list`() = runTest {
        val r = rig()
        playFromHome(r, 3)
        press(r, RemoteKey.LEFT)
        val l = assertNotNull(r.list)
        assertEquals(2, l.focus)
        assertEquals(9, l.total)
        assertEquals("m3", l.playing)
        assertEquals(CategoryKind.MINE, l.place.category.kind)
        press(r, RemoteKey.BACK)
        assertNull(r.list)
        assertEquals("m3", r.player.state.value?.channel?.key, "full screen stays")
        press(r, RemoteKey.BACK)
        assertNull(r.player.state.value)
        assertEquals(Tab.LIVE, r.shell.state.value.tab)
    }

    @Test fun `RIGHT opens the list in Arabic and LEFT does not`() = runTest {
        val r = rig()
        playFromHome(r)
        press(r, RemoteKey.LEFT, rtl = true)
        assertNull(r.list, "the end side's arrow")
        press(r, RemoteKey.RIGHT, rtl = true)
        assertNotNull(r.list)
    }

    @Test fun `OK in the list plays the focused row and up and down then move on from it`() = runTest {
        val r = rig()
        playFromHome(r, 3)
        press(r, RemoteKey.LEFT, RemoteKey.DOWN, RemoteKey.DOWN)
        assertEquals(4, r.list?.focus)
        press(r, RemoteKey.OK)
        assertNull(r.list)
        val p = assertNotNull(r.player.state.value)
        assertEquals("m5", p.channel.key)
        assertEquals(4, p.place.index)
        // Up is the next channel, as before the list.
        press(r, RemoteKey.UP)
        assertEquals("m6", r.player.state.value?.channel?.key)
    }

    @Test fun `the list wraps at its ends as up and down do`() = runTest {
        val r = rig()
        playFromHome(r, 1)
        press(r, RemoteKey.LEFT, RemoteKey.UP)
        assertEquals(8, r.list?.focus)
        press(r, RemoteKey.DOWN)
        assertEquals(0, r.list?.focus)
    }

    @Test fun `a number in the list closes it and tunes My channels`() = runTest {
        val r = rig()
        playFromHome(r, 1)
        press(r, RemoteKey.LEFT, RemoteKey.DIGIT_7)
        assertNull(r.list)
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertEquals("m7", r.player.state.value?.channel?.key)
    }

    @Test fun `the list reads a long category in pages around the channel playing`() = runTest {
        val r = rig()
        r.live.play(r.data.subs[99], Place(r.data.source, r.data.news, "", 99, 120)); runCurrent()
        press(r, RemoteKey.LEFT)
        val l = assertNotNull(r.list)
        assertEquals(99, l.focus)
        assertEquals("item:p:100", l.rows[l.focus - l.first]?.key)
        // Up past the page's start reads the page before.
        repeat(1) { press(r, RemoteKey.UP) }
        val l2 = assertNotNull(r.list)
        assertEquals(98, l2.focus)
        assertEquals("item:p:99", l2.rows[l2.focus - l2.first]?.key)
        assertTrue(l2.rows.size <= MiniListController.VISIBLE)
    }

    @Test fun `channel up and down move the list a screenful`() = runTest {
        val r = rig()
        r.live.play(r.data.subs[20], Place(r.data.source, r.data.news, "", 20, 120)); runCurrent()
        press(r, RemoteKey.LEFT, RemoteKey.CHANNEL_DOWN)
        assertEquals(20 + MiniListController.VISIBLE, r.list?.focus)
        press(r, RemoteKey.CHANNEL_UP, RemoteKey.CHANNEL_UP)
        assertEquals(20 - MiniListController.VISIBLE, r.list?.focus)
    }

    @Test fun `the list from the Guide is the Guide's list and BACK twice returns to the Guide`() = runTest {
        val r = rig()
        playFromGuide(r)
        press(r, RemoteKey.LEFT)
        assertEquals(CategoryKind.MINE, assertNotNull(r.list).place.category.kind)
        press(r, RemoteKey.DOWN, RemoteKey.OK)
        assertEquals(PlayOrigin.GUIDE, r.player.state.value?.origin, "still from the Guide")
        press(r, RemoteKey.BACK)
        assertNull(r.player.state.value)
        assertEquals(Tab.GUIDE, r.shell.state.value.tab)
    }

    @Test fun `the list from Search is its live results and BACK twice returns to Search`() = runTest {
        val r = rig()
        playFromSearch(r)
        press(r, RemoteKey.LEFT)
        val l = assertNotNull(r.list)
        assertEquals(CategoryKind.SEARCH, l.place.category.kind)
        assertEquals(120, l.total)
        press(r, RemoteKey.DOWN, RemoteKey.OK)
        assertEquals("item:p:2", r.player.state.value?.channel?.key)
        press(r, RemoteKey.BACK)
        assertNull(r.player.state.value)
        assertEquals(Tab.SEARCH, r.shell.state.value.tab)
    }

    @Test fun `a channel hidden while the list is open drops its rows and pages still being read`() = runTest {
        val r = rig()
        r.live.play(r.data.subs[110], Place(r.data.source, r.data.news, "", 110, 120)); runCurrent()
        press(r, RemoteKey.LEFT)
        assertEquals(110, assertNotNull(r.list).focus)
        // The first page is on its way, read before the page hides channel 2: what it brings is not shown.
        val late = CompletableDeferred<Unit>()
        r.data.gate = late
        repeat(11) { press(r, RemoteKey.CHANNEL_UP) }
        assertEquals(44, r.list?.focus)
        r.data.hidden += "item:p:2"
        r.live.refreshCategories(); runCurrent()
        late.complete(Unit); runCurrent()
        repeat(9) { press(r, RemoteKey.CHANNEL_UP) }
        val l = assertNotNull(r.list)
        assertEquals(0, l.focus)
        assertEquals(119, l.total)
        assertFalse(l.rows.any { it?.key == "item:p:2" }, "the hidden channel is gone from the list")
        assertEquals("item:p:3", l.rows[1]?.key)
    }

    @Test fun `a category hidden under the list closes it - its name is never left up`() = runTest {
        val r = rig()
        // One of My channels plays from the subscription's News: it plays on when News hides.
        r.live.play(r.data.mine[0], Place(r.data.source, r.data.news, "", 0, 120)); runCurrent()
        press(r, RemoteKey.LEFT)
        assertEquals("News", assertNotNull(r.list).place.category.name)
        r.data.hiddenCats += "news"
        r.live.refreshCategories(); runCurrent()
        assertNull(r.list, "the list of a hidden category closed")
        assertEquals("m1", r.player.state.value?.channel?.key, "My channels' entry plays on")
        // Nor does the arrow open it again.
        press(r, RemoteKey.LEFT)
        assertNull(r.list)
    }

    @Test fun `a list read again keeps its focus on the same channel`() = runTest {
        val r = rig()
        r.live.play(r.data.subs[10], Place(r.data.source, r.data.news, "", 10, 120)); runCurrent()
        press(r, RemoteKey.LEFT, RemoteKey.DOWN)
        assertEquals("item:p:12", r.list?.let { it.rows[it.focus - it.first] }?.key)
        r.data.hidden += "item:p:3"
        r.live.refreshCategories(); runCurrent()
        val l = assertNotNull(r.list)
        assertEquals(10, l.focus)
        assertEquals("item:p:12", l.rows[l.focus - l.first]?.key, "the focus stayed on its channel")
        // The focused channel hidden: the focus rests on the row that took its place.
        r.data.hidden += "item:p:12"
        r.live.refreshCategories(); runCurrent()
        val l2 = assertNotNull(r.list)
        assertEquals(10, l2.focus)
        assertEquals("item:p:13", l2.rows[l2.focus - l2.first]?.key)
    }

    @Test fun `My channels edited on the page while their list is open read the list again`() = runTest {
        val r = rig()
        playFromHome(r, 3)
        press(r, RemoteKey.LEFT)
        assertEquals("m5", assertNotNull(r.list).rows[4]?.key)
        r.data.mine = r.data.mine.filter { it.key != "m5" }
        r.live.refreshMine(); runCurrent()
        val l = assertNotNull(r.list)
        assertEquals(8, l.total)
        assertFalse(l.rows.any { it?.key == "m5" }, "the entry taken out is gone")
        press(r, RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.OK)
        assertEquals("m6", r.player.state.value?.channel?.key)
    }

    @Test fun `held arrows in the list speed up as in Categories`() = runTest {
        val r = rig()
        r.live.play(r.data.subs[0], Place(r.data.source, r.data.news, "", 0, 120)); runCurrent()
        press(r, RemoteKey.LEFT)
        r.shell.onKey(RemoteKey.DOWN, rtl = false); runCurrent()
        repeat(LiveController.FAST_AFTER + 1) { r.shell.onKey(RemoteKey.DOWN, rtl = false, repeat = true); runCurrent() }
        // 1, then 7 single steps, 16 of 3 and 2 of 10.
        assertEquals(1 + (LiveController.ACCEL_AFTER - 1) + 3 * (LiveController.FAST_AFTER - LiveController.ACCEL_AFTER) + 10 * 2, r.list?.focus)
        // A fresh press is one row again.
        r.shell.onKey(RemoteKey.UP, rtl = false); runCurrent()
        assertEquals(1 + 7 + 48 + 20 - 1, r.list?.focus)
    }

    @Test fun `the PIN's reveal ending closes a list of a subscription's channels`() = runTest {
        val r = rig()
        r.live.hiddenShown()
        r.live.play(r.data.subs[4], Place(r.data.source, r.data.news, "", 4, 120)); runCurrent()
        press(r, RemoteKey.LEFT)
        assertNotNull(r.list)
        r.live.hiddenHid(); runCurrent()
        assertNull(r.list)
    }

    @Test fun `a film channel keeps LEFT RIGHT and OK and reaches the list through Options`() = runTest {
        val r = rig(Data(special = true))
        val moves = mutableListOf<QueueKeys.Action>()
        r.player.queueKey = { moves += it }
        playFromHome(r, 3)
        press(r, RemoteKey.LEFT, RemoteKey.RIGHT, RemoteKey.OK)
        assertEquals(3, moves.size, "the queue moved")
        assertNull(r.list)
        press(r, RemoteKey.MENU)
        val o = assertNotNull(r.options)
        assertFalse(ChannelOption.WATCH in o.items)
        val at = o.items.indexOf(ChannelOption.LIST)
        assertTrue(at >= 0)
        repeat(at - o.focus) { press(r, RemoteKey.DOWN) }
        press(r, RemoteKey.OK)
        assertNull(r.options)
        assertEquals(2, assertNotNull(r.list).focus)
    }

    @Test fun `a YouTube playlist's arrows are its own - the list comes from Options`() = runTest {
        val r = rig(Data(special = true))
        playFromHome(r, 4)
        press(r, RemoteKey.LEFT)
        assertNull(r.list)
        press(r, RemoteKey.MENU)
        assertTrue(ChannelOption.LIST in assertNotNull(r.options).items)
    }

    // Options over full screen

    @Test fun `MENU over one of My channels opens its options on Move with no Watch`() = runTest {
        val r = rig()
        playFromHome(r, 2)
        press(r, RemoteKey.MENU)
        val o = assertNotNull(r.options)
        assertEquals(listOf(ChannelOption.MOVE, ChannelOption.GUIDE, ChannelOption.LIST, ChannelOption.REMOVE), o.items)
        assertEquals(ChannelOption.MOVE, o.focused)
        // A new picture, or the banner going, leaves the options up.
        r.player.onStream("m2", PlaybackState.PLAYING); runCurrent()
        advanceTimeBy(PlaybackController.BANNER_MS + 1); runCurrent()
        assertNotNull(r.options)
        press(r, RemoteKey.BACK)
        assertNull(r.options)
        assertEquals("m2", r.player.state.value?.channel?.key, "BACK closed only the options")
    }

    @Test fun `a subscription's channel offers Add first and at 9999 the first choice left`() = runTest {
        val r = rig()
        r.live.play(r.data.subs[0], Place(r.data.source, r.data.news, "", 0, 120)); runCurrent()
        press(r, RemoteKey.MENU)
        assertEquals(listOf(ChannelOption.ADD, ChannelOption.GUIDE, ChannelOption.LIST), assertNotNull(r.options).items)
        assertEquals(ChannelOption.ADD, r.options?.focused)

        val full = rig(Data(mineNumbers = listOf(1, 9999)))
        full.live.play(full.data.subs[0], Place(full.data.source, full.data.news, "", 0, 120)); runCurrent()
        press(full, RemoteKey.MENU)
        val o = assertNotNull(full.options)
        assertFalse(ChannelOption.ADD in o.items)
        assertEquals(0, o.focus)
    }

    @Test fun `Open in guide from Live TV's full screen closes it and opens the Guide on that channel`() = runTest {
        val r = rig()
        playFromHome(r, 2)
        press(r, RemoteKey.MENU, RemoteKey.DOWN)
        assertEquals(ChannelOption.GUIDE, r.options?.focused)
        press(r, RemoteKey.OK)
        assertNull(r.player.state.value)
        assertEquals(Tab.GUIDE, r.shell.state.value.tab)
        assertEquals(ShellFocus.CONTENT, r.shell.state.value.focus)
    }

    @Test fun `Options from the Guide's or Search's full screen offer no Open in guide and take their keys`() = runTest {
        val g = rig()
        playFromGuide(g)
        press(g, RemoteKey.MENU)
        val o = assertNotNull(g.options)
        assertFalse(ChannelOption.GUIDE in o.items)
        // The options have the keys, not the player: DOWN moves the focus, BACK closes them.
        val ch = g.player.state.value?.channel?.key
        press(g, RemoteKey.DOWN)
        assertEquals(1, g.options?.focus)
        assertEquals(ch, g.player.state.value?.channel?.key)
        press(g, RemoteKey.BACK)
        assertNull(g.options)
        assertNotNull(g.player.state.value)

        val s = rig()
        playFromSearch(s)
        press(s, RemoteKey.MENU)
        assertFalse(ChannelOption.GUIDE in assertNotNull(s.options).items)
        press(s, RemoteKey.DOWN)
        assertEquals(1, s.options?.focus)
        assertEquals("item:p:1", s.player.state.value?.channel?.key)
    }

    @Test fun `a long OK over full screen opens Options from every tab and its release does nothing`() = runTest {
        for (from in listOf("live", "guide", "search")) {
            val r = rig(Data(special = true))
            val moves = mutableListOf<QueueKeys.Action>()
            r.player.queueKey = { moves += it }
            when (from) {
                "live" -> playFromHome(r, 3)
                "guide" -> playFromGuide(r)
                else -> playFromSearch(r)
            }
            assertTrue(r.shell.onOkDown())
            assertTrue(r.shell.onOkHeld(rtl = false).handled); runCurrent()
            assertNotNull(r.options, "options from $from")
            assertTrue(r.shell.onOkUp(rtl = false).handled); runCurrent()
            assertNotNull(r.options, "the release chose nothing ($from)")
            assertTrue(moves.isEmpty(), "a film channel did not pause ($from)")
        }
    }

    @Test fun `a number with the options up closes them and tunes`() = runTest {
        val r = rig()
        playFromSearch(r)
        press(r, RemoteKey.MENU, RemoteKey.DIGIT_4)
        assertNull(r.options)
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertEquals("m4", r.player.state.value?.channel?.key)
    }

    @Test fun `MENU with a number being typed drops the number and opens nothing`() = runTest {
        val r = rig()
        playFromHome(r)
        press(r, RemoteKey.DIGIT_5, RemoteKey.MENU)
        assertEquals("", r.player.digits.value)
        assertNull(r.options)
    }

    @Test fun `a move kept over full screen puts the new number on the banner`() = runTest {
        val r = rig()
        playFromHome(r, 2)
        assertEquals(2, r.player.state.value?.channel?.number)
        // The page moved it meanwhile: My channels read again.
        r.data.mine = r.data.mine.toMutableList().apply { this[1] = this[1].copy(number = 42) }
        r.live.refreshMine(); runCurrent()
        assertEquals(42, r.player.state.value?.channel?.number)
    }

    @Test fun `Options for a channel already in My channels offer Move and Remove - not Add`() = runTest {
        // Added from full screen's own Options.
        val r = rig()
        r.live.play(r.data.subs[0], Place(r.data.source, r.data.news, "", 0, 120)); runCurrent()
        press(r, RemoteKey.MENU)
        assertEquals(ChannelOption.ADD, r.options?.focused)
        press(r, RemoteKey.OK)
        assertEquals(10, r.data.mine.size)
        press(r, RemoteKey.MENU)
        val o = assertNotNull(r.options)
        assertFalse(ChannelOption.ADD in o.items)
        assertEquals(listOf(ChannelOption.MOVE, ChannelOption.GUIDE, ChannelOption.LIST, ChannelOption.REMOVE), o.items)
        assertEquals("l10", o.channel.lineupId, "the options are the entry's")

        // Played from Search's results, one of My channels already.
        val s = rig()
        s.data.mine = s.data.mine + LiveChannel("m10", "Orbit 1", number = 10, lineupId = "l10", providerId = "p", itemId = "1")
        s.live.refreshMine(); runCurrent()
        playFromSearch(s)
        press(s, RemoteKey.MENU)
        val so = assertNotNull(s.options)
        assertEquals(listOf(ChannelOption.MOVE, ChannelOption.LIST, ChannelOption.REMOVE), so.items)
        assertEquals("l10", so.channel.lineupId)
    }

    @Test fun `a subscription's YouTube playlist keeps its arrows once its address shows it is one`() = runTest {
        val r = rig()
        r.live.play(r.data.subs[0], Place(r.data.source, r.data.news, "", 0, 120)); runCurrent()
        r.player.youtube("item:p:1", playlist = true); runCurrent()
        assertTrue(assertNotNull(r.player.state.value).channel.playlist)
        press(r, RemoteKey.LEFT)
        assertNull(r.list)
        press(r, RemoteKey.MENU)
        assertTrue(ChannelOption.LIST in assertNotNull(r.options).items)
        // Told about another channel: nothing changes.
        val o = rig()
        o.live.play(o.data.subs[0], Place(o.data.source, o.data.news, "", 0, 120)); runCurrent()
        o.player.youtube("item:p:2", playlist = true)
        assertFalse(assertNotNull(o.player.state.value).channel.playlist)
    }
}
