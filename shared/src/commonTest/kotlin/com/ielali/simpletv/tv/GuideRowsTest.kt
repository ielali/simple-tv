package com.ielali.simpletv.tv

import com.ielali.simpletv.data.ChannelName
import com.ielali.simpletv.data.GuideChannel
import com.ielali.simpletv.data.GuideMatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class GuideRowsTest {
    private val scoped = GuideMatch.Scoped(
        listOf(
            GuideChannel("xt:p1|news", "news", listOf("NEWS | News One"), "xt:p1"),
            GuideChannel("free|one", "one", listOf("News One HD"), "free"),
        ),
        order = listOf("xt:p1", "free"),
    )
    private val lineup = mapOf("l1" to listOf("g|chosen", "short|l1|f"), "l2" to emptyList<String>())

    private fun keys(row: LiveChannel) = GuideRows.keys(row, { lineup[it].orEmpty() }, scoped)

    @Test
    fun `a subscription's channel is matched by the name the provider sends`() {
        val raw = "NEWS | News One"
        val shown = ChannelName.split(raw).name
        // The tidied name on screen matches a different guide channel than the raw one.
        assertNotEquals(GuideMatch.normalise(raw), GuideMatch.normalise(shown))
        val row = LiveChannel("item:p1:9", shown, providerId = "p1", itemId = "9", rawName = raw)
        assertEquals(listOf("xt:p1|news"), keys(row))
        // Without the raw name (an older row), the name shown is used.
        assertEquals(listOf("free|one"), keys(row.copy(rawName = null)))
    }

    @Test
    fun `a My channels entry reads what its banner reads - wherever it shows`() {
        val inCategory = LiveChannel("lineup:l1", "News One", lineupId = "l1", providerId = "p1", itemId = "9", rawName = "NEWS | News One")
        assertEquals(listOf("g|chosen", "short|l1|f"), keys(inCategory))
        // Its guide turned off on the page: nothing, not a match of its own.
        assertEquals(emptyList(), keys(inCategory.copy(lineupId = "l2")))
    }

    @Test
    fun `YouTube and film or series channels have no guide`() {
        assertEquals(emptyList(), keys(LiveChannel("lineup:l1", "News One", lineupId = "l1", youtube = true)))
        assertEquals(emptyList(), keys(LiveChannel("lineup:l1", "News One", lineupId = "l1", queue = true)))
    }
}
