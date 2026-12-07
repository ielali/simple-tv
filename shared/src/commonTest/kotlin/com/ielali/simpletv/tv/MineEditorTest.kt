package com.ielali.simpletv.tv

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

/** M4 slice 1: Options, Mine-options, Mine-reorder and the hero's buttons, through Live TV's keys. */
@OptIn(ExperimentalCoroutinesApi::class)
class MineEditorTest {

    /** My channels numbered as given (gaps allowed); one subscription "sub" with a category "News" of 20 channels. */
    private class EditData(numbers: List<Int> = listOf(1, 2, 3, 7)) : LiveData {
        /** lineup id to number, the list as stored. */
        val stored = numbers.associateBy { "l$it" }.mapValues { it.key.drop(1).toInt() }.toMutableMap()
        val names = stored.keys.associateWith { "Mine ${it.drop(1)}" }.toMutableMap()
        val log = mutableListOf<String>()

        override suspend fun mine() = stored.entries.sortedBy { it.value }.map { (id, n) ->
            LiveChannel("lineup:$id", names.getValue(id), number = n, lineupId = id,
                providerId = if (id.startsWith("lsub")) "sub" else null, itemId = if (id.startsWith("lsub")) id.removePrefix("lsub") else null)
        }

        override suspend fun sources() = listOf(
            LiveSource("mine", SourceKind.MINE, "", stored.size),
            LiveSource("sub", SourceKind.SUBSCRIPTION, "Sub", 20, 1),
        )

        override suspend fun categories(source: LiveSource) = listOf(
            LiveCategory("mine", "", stored.size, CategoryKind.MINE),
            LiveCategory("News", "News", 20),
        )

        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int): LivePage {
            val all = (if (category.kind == CategoryKind.MINE) mine() else (0 until 20).map { i ->
                // A channel already added shows as its lineup entry, unnumbered, as LiveCatalog does.
                mine().firstOrNull { it.itemId == "$i" }?.copy(number = null)
                    ?: LiveChannel("item:sub:$i", "News $i", providerId = "sub", itemId = "$i")
            }).filter { ch -> filter.split(' ').filter(String::isNotEmpty).all { ch.name.contains(it, ignoreCase = true) } }
            return LivePage(all.size, offset, all.drop(offset).take(limit))
        }

        override suspend fun add(channel: LiveChannel): Int? {
            log += "add ${channel.itemId}"
            val n = (stored.values.maxOrNull() ?: 0) + 1
            stored["lsub${channel.itemId}"] = n
            names["lsub${channel.itemId}"] = channel.name
            return n
        }

        override suspend fun remove(channel: LiveChannel) {
            log += "remove ${channel.lineupId}"
            stored.remove(channel.lineupId)
        }

        override suspend fun move(channel: LiveChannel, after: LiveChannel?) {
            log += "move ${channel.lineupId} after ${after?.lineupId}"
            val order = stored.entries.sortedBy { it.value }.map { it.key }
            val slots = order.map { stored.getValue(it) }
            val rest = order - channel.lineupId!!
            val moved = rest.toMutableList().apply { add(if (after == null) 0 else rest.indexOf(after.lineupId) + 1, channel.lineupId) }
            moved.forEachIndexed { i, id -> stored[id] = slots[i] }
        }
    }

    private fun TestScope.live(data: EditData = EditData()): LiveController {
        val c = LiveController(backgroundScope, data)
        c.refreshMine(); runCurrent()
        c.enter()
        return c
    }

    private fun TestScope.press(c: LiveController, vararg keys: RemoteKey): LiveResult {
        val r = keys.map { c.onKey(it, rtl = false) }.last()
        runCurrent()
        return r
    }

    private fun LiveController.options() = editor.state.value.options
    private fun LiveController.reorder() = editor.state.value.reorder

    /** From Home to the News category's channels (one subscription: its categories open directly). */
    private fun TestScope.toNews(c: LiveController) {
        repeat(c.state.value.mine.size) { c.onKey(RemoteKey.RIGHT, false) }
        assertTrue(c.state.value.onBrowseCard)
        press(c, RemoteKey.OK)
        press(c, RemoteKey.DOWN, RemoteKey.RIGHT)
        assertEquals("News", c.state.value.browse?.open?.id)
        assertEquals(LiveColumn.CHANNELS, c.state.value.browse?.column)
    }

    @Test
    fun menuOnASubscriptionChannelOffersAddWithTheNextFreeNumber() = runTest {
        val c = live()
        toNews(c)
        press(c, RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.MENU)
        val o = c.options()!!
        assertEquals("News 2", o.channel.name)
        assertEquals(listOf(ChannelOption.WATCH, ChannelOption.ADD), o.items)
        // Lands on Add (board Options); gaps are not refilled, so 8 follows 7.
        assertEquals(ChannelOption.ADD, o.focused)
        assertEquals(8, o.nextNumber)
    }

    @Test
    fun addingPutsTheChannelInMyChannelsAndKeepsThePlaceInTheList() = runTest {
        val data = EditData()
        val c = live(data)
        toNews(c)
        press(c, RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.MENU, RemoteKey.OK)
        assertNull(c.options())
        assertEquals(listOf("add 2"), data.log)
        assertEquals(8, c.state.value.mine.last().number)
        assertEquals("News 2", c.state.value.mine.last().name)
        val b = c.state.value.browse!!
        assertEquals(2, b.channel)
        // The row is now the lineup's entry: in the subscription's category its options land on Watch,
        // offer Remove in place of Add, and show no number (F3).
        assertEquals("lineup:lsub2", b.rows[2]?.key)
        press(c, RemoteKey.MENU)
        val o = c.options()!!
        assertEquals(listOf(ChannelOption.WATCH, ChannelOption.REMOVE), o.items)
        assertEquals(ChannelOption.WATCH, o.focused)
        assertNull(o.number)
        press(c, RemoteKey.DOWN, RemoteKey.OK)
        assertEquals(listOf("add 2", "remove lsub2"), data.log)
        assertEquals("item:sub:2", c.state.value.browse!!.rows[2]?.key)
    }

    @Test
    fun menuOnAMyChannelsCardLandsOnMoveAndBackClosesWithoutAChange() = runTest {
        val data = EditData()
        val c = live(data)
        press(c, RemoteKey.RIGHT, RemoteKey.MENU)
        val o = c.options()!!
        assertEquals("lineup:l2", o.channel.key)
        assertEquals(ChannelOption.MOVE, o.focused)
        assertEquals(2, o.number)
        press(c, RemoteKey.BACK)
        assertNull(c.options())
        assertTrue(data.log.isEmpty())
        assertEquals(1, c.state.value.homeFocus)
    }

    @Test
    fun optionsMoveFocusWithoutWrappingAndTakeEveryOtherKey() = runTest {
        val c = live()
        press(c, RemoteKey.MENU)
        press(c, RemoteKey.UP, RemoteKey.UP)
        assertEquals(ChannelOption.WATCH, c.options()!!.focused)
        press(c, RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.DOWN)
        assertEquals(ChannelOption.REMOVE, c.options()!!.focused)
        assertTrue(press(c, RemoteKey.LEFT).handled)
        assertTrue(press(c, RemoteKey.INFO).handled)
        assertEquals(0, c.state.value.homeFocus)
    }

    @Test
    fun watchFromOptionsPlaysFullScreen() = runTest {
        val c = live()
        press(c, RemoteKey.RIGHT, RemoteKey.MENU, RemoteKey.UP, RemoteKey.OK)
        assertNull(c.options())
        assertEquals("lineup:l2", c.player.state.value?.channel?.key)
    }

    @Test
    fun aNumberClosesOptionsAndTunes() = runTest {
        val c = live()
        press(c, RemoteKey.MENU, RemoteKey.DIGIT_3, RemoteKey.OK)
        assertNull(c.options())
        assertEquals("lineup:l3", c.player.state.value?.channel?.key)
    }

    @Test
    fun removeTakesTheChannelOutAndFocusStaysInPlace() = runTest {
        val data = EditData()
        val c = live(data)
        press(c, RemoteKey.RIGHT, RemoteKey.MENU, RemoteKey.DOWN, RemoteKey.OK)
        assertEquals(listOf("remove l2"), data.log)
        assertEquals(listOf(1, 3, 7), c.state.value.mine.map { it.number })
        assertEquals(1, c.state.value.homeFocus)
        assertEquals("lineup:l3", c.state.value.mine[c.state.value.homeFocus].key)
    }

    @Test
    fun moveSlidesTheRowAndTheNumbersStayInTheirSlots() = runTest {
        val data = EditData()
        val c = live(data)
        press(c, RemoteKey.MENU, RemoteKey.OK)
        val r = c.reorder()!!
        assertEquals(0, r.moving)
        assertEquals(listOf(1, 2, 3, 7), r.numbers)
        press(c, RemoteKey.DOWN, RemoteKey.DOWN)
        assertEquals(listOf("l2", "l3", "l1", "l7"), c.reorder()!!.rows.map { it.lineupId })
        assertEquals(2, c.reorder()!!.moving)
        // Nothing is saved until OK.
        assertTrue(data.log.isEmpty())
        press(c, RemoteKey.OK)
        assertNull(c.reorder())
        assertEquals(listOf("move l1 after l3"), data.log)
        assertEquals(listOf("l2" to 1, "l3" to 2, "l1" to 3, "l7" to 7), c.state.value.mine.map { it.lineupId to it.number })
        // Back on Home, focus on the channel moved.
        assertEquals(2, c.state.value.homeFocus)
    }

    @Test
    fun moveStopsAtTheEndsAndBackRevertsEverything() = runTest {
        val data = EditData()
        val c = live(data)
        press(c, RemoteKey.RIGHT, RemoteKey.MENU, RemoteKey.OK)
        press(c, RemoteKey.UP, RemoteKey.UP, RemoteKey.UP)
        assertEquals(0, c.reorder()!!.moving)
        assertEquals("l2", c.reorder()!!.rows.first().lineupId)
        press(c, RemoteKey.BACK)
        assertNull(c.reorder())
        assertTrue(data.log.isEmpty())
        assertEquals(listOf("l1", "l2", "l3", "l7"), c.state.value.mine.map { it.lineupId })
        assertEquals(1, c.state.value.homeFocus)
        assertNull(c.player.state.value)
    }

    @Test
    fun okWithTheRowWhereItStartedSavesNothing() = runTest {
        val data = EditData()
        val c = live(data)
        press(c, RemoteKey.MENU, RemoteKey.OK, RemoteKey.DOWN, RemoteKey.UP, RemoteKey.OK)
        assertNull(c.reorder())
        assertTrue(data.log.isEmpty())
    }

    @Test
    fun aNumberInTheReorderListDropsTheMoveAndTunes() = runTest {
        val data = EditData()
        val c = live(data)
        press(c, RemoteKey.MENU, RemoteKey.OK, RemoteKey.DOWN, RemoteKey.DIGIT_7, RemoteKey.OK)
        assertNull(c.reorder())
        assertTrue(data.log.isEmpty())
        assertEquals("lineup:l7", c.player.state.value?.channel?.key)
    }

    @Test
    fun aNumberTypedJustBeforeMenuIsDroppedSoItCannotTuneUnderTheOptions() = runTest {
        val c = live()
        press(c, RemoteKey.DIGIT_3, RemoteKey.MENU, RemoteKey.OK)
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertNull(c.player.state.value)
        assertEquals(0, c.reorder()!!.moving)
    }

    @Test
    fun aRemovedNumberTunesTheNextOneUp() = runTest {
        val c = live()
        press(c, RemoteKey.RIGHT, RemoteKey.MENU, RemoteKey.DOWN, RemoteKey.OK)
        press(c, RemoteKey.DIGIT_2, RemoteKey.OK)
        assertEquals("lineup:l3", c.player.state.value?.channel?.key)
    }

    @Test
    fun removingTheLastChannelLeavesHomeEmpty() = runTest {
        val c = live(EditData(listOf(4)))
        press(c, RemoteKey.UP, RemoteKey.DOWN)            // the window plays channel 4
        assertEquals("lineup:l4", c.state.value.playing?.key)
        press(c, RemoteKey.MENU, RemoteKey.DOWN, RemoteKey.OK)
        assertTrue(c.state.value.mine.isEmpty())
        assertNull(c.state.value.playing, "nothing left to show but Empty-mine")
        assertTrue(c.state.value.heroButtons.isEmpty())
    }

    @Test
    fun aMoveInAFilteredListKeepsFocusOnTheChannelMoved() = runTest {
        val data = EditData(listOf(1, 2, 3, 4, 5))
        data.names["l3"] = "Sports One"; data.names["l4"] = "Sports Two"; data.names["l5"] = "Sports Three"
        val c = live(data)
        toNews(c)
        press(c, RemoteKey.LEFT, RemoteKey.UP)
        c.setFilter("sports"); runCurrent()
        press(c, RemoteKey.RIGHT)
        assertEquals("Sports One", c.state.value.browse!!.rows[0]?.name)
        press(c, RemoteKey.MENU, RemoteKey.OK, RemoteKey.DOWN, RemoteKey.OK)
        assertEquals(listOf("move l3 after l4"), data.log)
        val b = c.state.value.browse!!
        assertEquals("Sports One", b.rows[b.channel - b.firstChannel]?.name)
        assertEquals(1, b.channel)
    }

    @Test
    fun addIsOfferedOnlyWhileANumberUpTo9999IsLeft() = runTest {
        val c = live(EditData(listOf(1, 9999)))
        toNews(c)
        press(c, RemoteKey.MENU)
        assertEquals(listOf(ChannelOption.WATCH), c.options()!!.items)
        assertEquals(ChannelOption.WATCH, c.options()!!.focused)
    }

    @Test
    fun aHeldArrowKeepsMovingTheRow() = runTest {
        val c = live()
        press(c, RemoteKey.MENU, RemoteKey.OK)
        c.onKey(RemoteKey.DOWN, rtl = false); c.onKey(RemoteKey.DOWN, rtl = false, repeat = true); runCurrent()
        assertEquals(2, c.reorder()!!.moving)
    }

    @Test
    fun upFromMyChannelsReachesTheHeroButtonsThenTheTabs() = runTest {
        val c = live()
        press(c, RemoteKey.UP)
        assertEquals(0, c.state.value.heroFocus)
        // The playing channel is in My channels: Watch only.
        assertEquals(listOf(ChannelOption.WATCH), c.state.value.heroButtons)
        assertTrue(press(c, RemoteKey.UP).toTabs)
        c.enter()
        assertNull(c.state.value.heroFocus, "coming down from the tabs lands on the playing card again")
        press(c, RemoteKey.UP, RemoteKey.DOWN)
        assertNull(c.state.value.heroFocus)
    }

    @Test
    fun heroWatchPlaysTheChannelInTheWindowFullScreen() = runTest {
        val c = live()
        press(c, RemoteKey.UP, RemoteKey.OK)
        assertEquals("lineup:l1", c.player.state.value?.channel?.key)
    }

    @Test
    fun heroAddPutsAChannelPlayingFromACategoryInMyChannels() = runTest {
        val data = EditData()
        val c = live(data)
        toNews(c)
        press(c, RemoteKey.DOWN, RemoteKey.OK)   // News 1 full screen
        press(c, RemoteKey.BACK)                 // back to its row
        press(c, RemoteKey.BACK)                 // Home
        assertEquals(LiveScreen.HOME, c.state.value.screen)
        assertEquals("item:sub:1", c.state.value.playing?.key)
        press(c, RemoteKey.UP)
        assertEquals(listOf(ChannelOption.WATCH, ChannelOption.ADD), c.state.value.heroButtons)
        press(c, RemoteKey.RIGHT, RemoteKey.OK)
        assertEquals(listOf("add 1"), data.log)
        // The window carries on with the same channel, now as My channels' entry 8; Add has gone.
        assertEquals("lineup:lsub1", c.state.value.playing?.key)
        assertEquals(listOf(ChannelOption.WATCH), c.state.value.heroButtons)
        assertEquals(0, c.state.value.heroFocus)
    }

    @Test
    fun optionsFromMyChannelsCategoryAndMoveReturnToThatList() = runTest {
        val data = EditData()
        val c = live(data)
        toNews(c)
        press(c, RemoteKey.LEFT, RemoteKey.UP, RemoteKey.RIGHT)   // My channels, first row
        assertEquals(CategoryKind.MINE, c.state.value.browse?.open?.kind)
        press(c, RemoteKey.MENU, RemoteKey.OK, RemoteKey.DOWN, RemoteKey.OK)
        assertEquals(listOf("move l1 after l2"), data.log)
        val b = c.state.value.browse!!
        assertEquals(LiveScreen.CATEGORIES, c.state.value.screen)
        assertEquals(1, b.channel)
        assertEquals("lineup:l1", b.rows[1]?.key)
        assertEquals(2, b.rows[1]?.number)
    }

    @Test
    fun menuOnTheBrowseCardDoesNothing() = runTest {
        val c = live()
        repeat(4) { press(c, RemoteKey.RIGHT) }
        assertTrue(c.state.value.onBrowseCard)
        press(c, RemoteKey.MENU)
        assertNull(c.options())
        assertFalse(c.editor.isOpen)
    }

    // Open in guide (M6 slice 4, Q7): offered only where the caller passes it, after Watch.

    @Test fun `with a guide action each dialog offers Open in guide after Watch and keeps its focus`() = runTest {
        val data = EditData()
        val mine = data.mine()
        val asked = mutableListOf<String>()
        val ed = MineEditor(backgroundScope, data, mine = { mine }, watch = {}, changed = {})
        val sub = LiveChannel("item:sub:4", "News 4", providerId = "sub", itemId = "4")

        assertTrue(ed.open(mine[0], inMine = true, guide = { asked += it.key }))
        assertEquals(listOf(ChannelOption.WATCH, ChannelOption.GUIDE, ChannelOption.MOVE, ChannelOption.REMOVE), ed.state.value.options!!.items)
        assertEquals(ChannelOption.MOVE, ed.state.value.options!!.focused)

        assertTrue(ed.open(mine[0], inMine = false, guide = { asked += it.key }))
        assertEquals(listOf(ChannelOption.WATCH, ChannelOption.GUIDE, ChannelOption.REMOVE), ed.state.value.options!!.items)
        assertEquals(ChannelOption.WATCH, ed.state.value.options!!.focused)

        assertTrue(ed.open(sub, inMine = false, guide = { asked += it.key }))
        assertEquals(listOf(ChannelOption.WATCH, ChannelOption.GUIDE, ChannelOption.ADD), ed.state.value.options!!.items)
        assertEquals(ChannelOption.ADD, ed.state.value.options!!.focused)

        ed.onKey(RemoteKey.UP, repeat = false)
        ed.onKey(RemoteKey.OK, repeat = false)
        assertEquals(listOf("item:sub:4"), asked)
        assertNull(ed.state.value.options)
    }

    @Test fun `without a guide action the dialogs are as before`() = runTest {
        val data = EditData()
        val mine = data.mine()
        val ed = MineEditor(backgroundScope, data, mine = { mine }, watch = {}, changed = {})
        ed.open(mine[0], inMine = true)
        assertEquals(listOf(ChannelOption.WATCH, ChannelOption.MOVE, ChannelOption.REMOVE), ed.state.value.options!!.items)
        // A guide action from an earlier dialog is not carried over.
        ed.open(mine[0], inMine = true, guide = {})
        ed.close()
        ed.open(mine[0], inMine = false)
        assertFalse(ChannelOption.GUIDE in ed.state.value.options!!.items)
    }
}
