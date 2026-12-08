package com.ielali.simpletv.tv

import com.ielali.simpletv.data.TvMode
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** First run (M7 slice 5): each step's keys, BACK, steps done on the phone, resume, the PIN twice. */
class FirstRunControllerTest {

    private class Host : FirstRunHost {
        override val languages = listOf("en", "ar")
        var lang = "en"
        var subs = 0
        var down: Boolean? = null
        var retries = 0
        var lineup = false
        var pin: String? = null
        var forms = 0
        var formsClosed = 0
        var finishOk = true
        val saves = mutableListOf<Pair<RunStep, TvMode?>>()
        var finished: TvMode? = null
        var restoring = false

        override fun language() = lang
        override fun setLanguage(tag: String) { lang = tag }
        override fun subscriptions() = subs
        override fun downloadingName() = if (subs > 0) "Harbour IPTV" else null
        override fun downloaded() = down
        override fun retryDownload() { retries++ }
        override fun hasLineup() = lineup
        override fun pinSet() = pin != null
        override fun openForm() { forms++ }
        override fun closeForm() { formsClosed++ }
        override suspend fun save(step: RunStep, mode: TvMode?) { saves += step to mode }
        override suspend fun setPin(pin: String): PinChange = if (restoring) PinChange.Restoring else { this.pin = pin; PinChange.Done }
        override suspend fun finish(mode: TvMode): Boolean { if (finishOk) finished = mode; return finishOk }
    }

    private val source = LiveSource("p1", SourceKind.SUBSCRIPTION, "Harbour IPTV", 120, 2)

    private class Data(val source: LiveSource) : LiveData {
        val mine = mutableListOf<LiveChannel>()
        // As LiveCatalog answers: My channels' row first, unnamed, then the provider's groups.
        var cats = listOf(LiveCategory("mine", "", 0, CategoryKind.MINE), LiveCategory("news", "News", 60), LiveCategory("kids", "Kids", 3))
        override suspend fun mine() = mine.toList()
        override suspend fun sources() = listOf(LiveSource("mine", SourceKind.MINE, "", mine.size), source)
        override suspend fun categories(source: LiveSource) = cats
        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int): LivePage {
            // A channel already in My channels is listed with that entry's id, as LiveCatalog lists it.
            val all = (0 until category.count).map { i ->
                val inMine = mine.firstOrNull { it.itemId == "${category.id}$i" }
                LiveChannel("item:p1:${category.id}$i", "${category.name} $i", providerId = "p1", itemId = "${category.id}$i", lineupId = inMine?.lineupId)
            }
            return LivePage(all.size, offset, all.drop(offset).take(limit))
        }
        override suspend fun add(channel: LiveChannel): Int? {
            // LiveCatalog: a channel carrying an entry's id is that entry, or nothing once it is gone.
            channel.lineupId?.let { id -> return mine.firstOrNull { it.lineupId == id }?.number }
            val n = (mine.maxOfOrNull { it.number ?: 0 } ?: 0) + 1
            mine += channel.copy(key = "lineup:$n", number = n, lineupId = "l$n")
            return n
        }
        override suspend fun remove(channel: LiveChannel) { mine.removeAll { it.lineupId == channel.lineupId } }
    }

    private class Rig(val c: FirstRunController, val host: Host, val data: Data)

    private fun TestScope.rig(saved: RunStep? = null, mode: TvMode? = null, setup: Host.() -> Unit = {}): Rig {
        val host = Host().apply(setup)
        val data = Data(source)
        val c = FirstRunController(backgroundScope, host, data, saved, mode)
        c.start(); runCurrent()
        return Rig(c, host, data)
    }

    private fun FirstRunController.press(vararg keys: RemoteKey) = keys.forEach { onKey(it, rtl = false) }

    private fun PinPad.typeIn(digits: String) {
        digits.forEach { d -> onKey(RemoteKey.entries.first { it.digit == d - '0' }) }
        press(PinPad.OK)
    }

    @Test fun `it starts on the language and OK chooses one`() = runTest {
        val r = rig()
        assertEquals(RunStep.LANGUAGE, r.c.state.value.step)
        r.c.press(RemoteKey.DOWN, RemoteKey.OK); runCurrent()
        assertEquals("ar", r.host.lang)
        assertEquals(RunStep.SUBSCRIPTION, r.c.state.value.step)
        assertEquals(RunStep.SUBSCRIPTION, r.host.saves.last().first)
    }

    @Test fun `BACK on the language does nothing and never leaves`() = runTest {
        val r = rig()
        assertTrue(r.c.onKey(RemoteKey.BACK, rtl = false))
        assertEquals(RunStep.LANGUAGE, r.c.state.value.step)
        // Volume and the rest go on to the system (A1).
        assertFalse(r.c.onKey(null, rtl = false))
    }

    @Test fun `OK with no subscription opens the TV's form and one added moves on to the download`() = runTest {
        val r = rig(RunStep.SUBSCRIPTION)
        r.c.press(RemoteKey.OK)
        assertEquals(1, r.host.forms)
        r.host.subs = 1
        r.c.changed(); runCurrent()
        assertEquals(RunStep.DOWNLOAD, r.c.state.value.step)
        assertEquals("Harbour IPTV", r.c.state.value.downloading)
    }

    @Test fun `a subscription added on the phone skips the subscription step`() = runTest {
        val r = rig { subs = 1 }
        r.c.press(RemoteKey.OK); runCurrent()
        assertEquals(RunStep.DOWNLOAD, r.c.state.value.step)
    }

    @Test fun `the download says when it failed and OK tries again`() = runTest {
        val r = rig(RunStep.DOWNLOAD) { subs = 1 }
        r.host.down = false
        r.c.changed()
        assertTrue(r.c.state.value.downloadFailed)
        r.c.press(RemoteKey.OK)
        assertEquals(1, r.host.retries)
        assertFalse(r.c.state.value.downloadFailed)
        r.host.down = true
        r.c.changed(); runCurrent()
        assertEquals(RunStep.PICK, r.c.state.value.step)
    }

    @Test fun `BACK from the download goes to the subscription step and stays there`() = runTest {
        val r = rig(RunStep.DOWNLOAD) { subs = 1 }
        r.c.press(RemoteKey.BACK); runCurrent()
        assertEquals(RunStep.SUBSCRIPTION, r.c.state.value.step)
        r.c.changed()
        assertEquals(RunStep.SUBSCRIPTION, r.c.state.value.step)
        // OK goes on with the subscription there is.
        r.c.press(RemoteKey.OK); runCurrent()
        assertEquals(RunStep.DOWNLOAD, r.c.state.value.step)
    }

    @Test fun `categories with no channels are left out of Run-pick`() = runTest {
        val host = Host().apply { subs = 1; down = true }
        val data = Data(source).apply {
            cats = listOf(LiveCategory("mine", "", 0, CategoryKind.MINE), LiveCategory("empty", "Empty", 0), LiveCategory("news", "News", 60))
        }
        val c = FirstRunController(backgroundScope, host, data, RunStep.PICK, null)
        c.start(); runCurrent()
        assertEquals(listOf("News"), c.state.value.pick?.categories?.map { it.name })
    }

    @Test fun `picking numbers channels in pick order and OK again takes one out`() = runTest {
        val r = rig(RunStep.PICK) { subs = 1; down = true }
        val p0 = r.c.state.value.pick!!
        assertEquals(listOf("News", "Kids"), p0.categories.map { it.name })
        assertEquals(FirstRunController.PAGE, p0.channels.size)
        r.c.press(RemoteKey.RIGHT, RemoteKey.DOWN, RemoteKey.OK); runCurrent()
        r.c.press(RemoteKey.UP, RemoteKey.OK); runCurrent()
        assertEquals(mapOf("p1/news1" to 1, "p1/news0" to 2), r.c.state.value.pick!!.picked)
        r.c.press(RemoteKey.DOWN, RemoteKey.OK); runCurrent()
        assertEquals(mapOf("p1/news0" to 2), r.c.state.value.pick!!.picked)
        assertEquals(listOf(2), r.data.mine.map { it.number })
    }

    @Test fun `the channel list pages by fifty`() = runTest {
        val r = rig(RunStep.PICK) { subs = 1; down = true }
        r.c.press(RemoteKey.RIGHT)
        repeat(FirstRunController.PAGE) { r.c.press(RemoteKey.DOWN) }; runCurrent()
        val p = r.c.state.value.pick!!
        assertEquals(FirstRunController.PAGE, p.offset)
        assertEquals(10, p.channels.size)
        r.c.press(RemoteKey.UP); runCurrent()
        assertEquals(0, r.c.state.value.pick!!.offset)
        assertEquals(FirstRunController.PAGE - 1, r.c.state.value.pick!!.channel)
    }

    @Test fun `Done and Skip for now are one arrow from the channels and both go on`() = runTest {
        val r = rig(RunStep.PICK) { subs = 1; down = true }
        r.c.press(RemoteKey.RIGHT, RemoteKey.RIGHT)
        assertEquals(PickColumn.BUTTONS, r.c.state.value.pick!!.column)
        assertEquals(0, r.c.state.value.pick!!.button)
        r.c.press(RemoteKey.DOWN)
        assertEquals(1, r.c.state.value.pick!!.button)
        r.c.press(RemoteKey.OK); runCurrent()
        assertEquals(RunStep.WHO, r.c.state.value.step)
    }

    @Test fun `channels picked on the phone before Run-pick skip it`() = runTest {
        val r = rig(RunStep.DOWNLOAD) { subs = 1; down = true; lineup = true }
        assertEquals(RunStep.WHO, r.c.state.value.step)
    }

    @Test fun `channels picked on the phone during Run-pick move it on - the TV's own do not`() = runTest {
        val r = rig(RunStep.PICK) { subs = 1; down = true }
        r.c.press(RemoteKey.RIGHT, RemoteKey.OK); runCurrent()
        r.c.changed(); runCurrent()
        assertEquals(RunStep.PICK, r.c.state.value.step)
        r.data.mine += LiveChannel("lineup:9", "Phone pick", number = 9, lineupId = "l9", providerId = "p1", itemId = "kids0")
        r.c.changed(); runCurrent()
        assertEquals(RunStep.WHO, r.c.state.value.step)
    }

    @Test fun `taking a channel out finds it by what it is after the phone renumbered`() = runTest {
        val r = rig(RunStep.PICK) { subs = 1; down = true }
        r.c.press(RemoteKey.RIGHT, RemoteKey.OK); runCurrent()
        r.c.press(RemoteKey.DOWN, RemoteKey.OK); runCurrent()
        // The phone swaps their numbers: news0 is 2 now, news1 is 1.
        for (i in r.data.mine.indices) r.data.mine[i] = r.data.mine[i].let { it.copy(number = if (it.itemId == "news0") 2 else 1) }
        r.data.mine.sortBy { it.number }
        r.c.press(RemoteKey.UP, RemoteKey.OK); runCurrent()
        assertEquals(listOf("news1"), r.data.mine.map { it.itemId })
    }

    @Test fun `a channel taken out can be picked again after its category was read anew`() = runTest {
        val r = rig(RunStep.PICK) { subs = 1; down = true }
        r.c.press(RemoteKey.RIGHT, RemoteKey.OK); runCurrent()
        r.c.tapCategory(0); runCurrent()
        assertTrue(r.c.state.value.pick!!.channels[0].lineupId != null)
        r.c.tapChannel(0); runCurrent()
        assertTrue(r.data.mine.isEmpty())
        r.c.tapChannel(0); runCurrent()
        assertEquals(listOf("news0"), r.data.mine.map { it.itemId })
        assertEquals(setOf("p1/news0"), r.c.state.value.pick!!.picked.keys)
    }

    @Test fun `a restart on Run-pick stays there with what was picked`() = runTest {
        val r = rig(RunStep.PICK) { subs = 1; down = true; lineup = true }
        assertEquals(RunStep.PICK, r.c.state.value.step)
    }

    @Test fun `the phone adding the subscription closes the TV's form`() = runTest {
        val r = rig(RunStep.SUBSCRIPTION)
        r.c.press(RemoteKey.OK)
        r.host.subs = 1
        r.c.changed(); runCurrent()
        assertEquals(RunStep.DOWNLOAD, r.c.state.value.step)
        assertTrue(r.host.formsClosed > 0)
    }

    @Test fun `after a failed download BACK then OK opens the TV's form for another`() = runTest {
        val r = rig(RunStep.DOWNLOAD) { subs = 1; down = false }
        r.c.press(RemoteKey.BACK)
        assertEquals(RunStep.SUBSCRIPTION, r.c.state.value.step)
        r.c.press(RemoteKey.OK)
        assertEquals(1, r.host.forms)
    }

    @Test fun `YouTube channels added on the phone go on to who the TV is for`() = runTest {
        val r = rig(RunStep.SUBSCRIPTION)
        r.host.lineup = true
        r.c.changed(); runCurrent()
        assertEquals(RunStep.WHO, r.c.state.value.step)
    }

    @Test fun `who the TV is for - then the PIN twice ends first run in that mode`() = runTest {
        val r = rig(RunStep.WHO) { subs = 1; down = true; lineup = true }
        assertEquals(TvMode.FULL, r.c.state.value.who)
        r.c.press(RemoteKey.DOWN, RemoteKey.OK); runCurrent()
        assertEquals(RunStep.PIN, r.c.state.value.step)
        assertEquals(RunStep.PIN to TvMode.SIMPLE, r.host.saves.last())
        // The mode is not switched before the PIN (Q8).
        assertNull(r.host.finished)
        r.c.pad.typeIn("2468"); runCurrent()
        r.c.pad.typeIn("2468"); runCurrent()
        assertEquals("2468", r.host.pin)
        assertEquals(TvMode.SIMPLE, r.host.finished)
    }

    @Test fun `the who cards' arrows mirror right to left`() = runTest {
        val r = rig(RunStep.WHO) { subs = 1; down = true; lineup = true }
        r.c.onKey(RemoteKey.RIGHT, rtl = true)
        assertEquals(TvMode.FULL, r.c.state.value.who)
        r.c.onKey(RemoteKey.LEFT, rtl = true)
        assertEquals(TvMode.SIMPLE, r.c.state.value.who)
        r.c.onKey(RemoteKey.RIGHT, rtl = true)
        assertEquals(TvMode.FULL, r.c.state.value.who)
        r.c.onKey(RemoteKey.RIGHT, rtl = false)
        assertEquals(TvMode.SIMPLE, r.c.state.value.who)
    }

    @Test fun `a PIN set on the page while the TV asks for one ends first run`() = runTest {
        val r = rig(RunStep.PIN, TvMode.SIMPLE)
        r.host.pin = "1111"
        r.c.changed(); runCurrent()
        assertEquals(TvMode.SIMPLE, r.host.finished)
    }

    @Test fun `an end that could not be saved says so and OK tries again`() = runTest {
        val r = rig(RunStep.PIN, TvMode.FULL) { finishOk = false }
        r.c.pad.typeIn("2468"); runCurrent()
        r.c.pad.typeIn("2468"); runCurrent()
        assertEquals(RunStep.WHO, r.c.state.value.step)
        assertTrue(r.c.state.value.failed)
        r.host.finishOk = true
        r.c.press(RemoteKey.OK); runCurrent()
        assertEquals(TvMode.FULL, r.host.finished)
    }

    @Test fun `BACK from the PIN forgets the mode so a restart asks again`() = runTest {
        val r = rig(RunStep.PIN, TvMode.SIMPLE)
        r.c.press(RemoteKey.BACK); runCurrent()
        assertEquals(RunStep.WHO to null, r.host.saves.last())
    }

    @Test fun `two PINs that differ start the PIN again and there is no skip`() = runTest {
        val r = rig(RunStep.PIN, TvMode.FULL)
        r.c.pad.typeIn("2468"); runCurrent()
        r.c.pad.typeIn("1357"); runCurrent()
        assertEquals(PinStep.NEW, r.c.pad.state.value!!.step)
        assertEquals(PinNote.MISMATCH, r.c.pad.state.value!!.note)
        assertNull(r.host.pin)
        assertNull(r.host.finished)
    }

    @Test fun `BACK from the PIN goes back to who the TV is for`() = runTest {
        val r = rig(RunStep.PIN, TvMode.SIMPLE)
        r.c.press(RemoteKey.BACK); runCurrent()
        assertEquals(RunStep.WHO, r.c.state.value.step)
        assertEquals(TvMode.SIMPLE, r.c.state.value.who)
        assertNull(r.host.finished)
    }

    @Test fun `a restart resumes at the saved step with the chosen mode`() = runTest {
        val r = rig(RunStep.PIN, TvMode.SIMPLE) { subs = 1; down = true }
        assertEquals(RunStep.PIN, r.c.state.value.step)
        assertTrue(r.c.pad.isOpen)
        r.c.pad.typeIn("1234"); runCurrent()
        r.c.pad.typeIn("1234"); runCurrent()
        assertEquals(TvMode.SIMPLE, r.host.finished)
    }

    @Test fun `a PIN set on the page meanwhile ends first run without asking for another`() = runTest {
        val r = rig(RunStep.WHO) { pin = "9999" }
        r.c.press(RemoteKey.OK); runCurrent()
        assertEquals(TvMode.FULL, r.host.finished)
        assertEquals("9999", r.host.pin)
    }

    @Test fun `a restore waiting keeps the PIN step open`() = runTest {
        val r = rig(RunStep.PIN, TvMode.FULL) { restoring = true }
        r.c.pad.typeIn("2468"); runCurrent()
        r.c.pad.typeIn("2468"); runCurrent()
        assertEquals(PinNote.RESTORING, r.c.pad.state.value!!.note)
        assertNull(r.host.finished)
    }

    @Test fun `taps act as the remote does`() = runTest {
        val r = rig()
        r.c.tapLanguage(1); runCurrent()
        assertEquals("ar", r.host.lang)
        r.c.tapSubscription()
        assertEquals(1, r.host.forms)
    }
}
