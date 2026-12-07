package com.ielali.simpletv.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GuidePlanTest {
    private fun p(start: Long, stop: Long, title: String) = Programme(start, stop, title)
    private val xml = listOf(p(0, 100, "Xml now"), p(100, 200, "Xml next"))
    private val short = listOf(p(0, 100, "Short now"), p(100, 200, "Short next"))

    @Test
    fun `the window is an hour back and a day ahead`() {
        assertEquals((10 * GuidePlan.HOUR - GuidePlan.HOUR) to (10 * GuidePlan.HOUR + 24 * GuidePlan.HOUR), GuidePlan.window(10 * GuidePlan.HOUR))
    }

    @Test
    fun `a guide kept for My channels keeps channels by id name or hand-picked`() {
        val ids = setOf("abc.au"); val names = setOf(GuideMatch.normalise("Seven HD"))
        assertTrue(GuidePlan.keepLimited("ABC.au", listOf("x"), ids, names, emptySet()))
        assertTrue(GuidePlan.keepLimited("7", listOf("Seven"), ids, names, emptySet()))
        assertTrue(GuidePlan.keepLimited("other", listOf("Other"), ids, names, setOf("other")))
        assertFalse(GuidePlan.keepLimited("other", listOf("Other"), ids, names, emptySet()))
    }

    @Test
    fun `now and next come from the same place as before`() {
        // The provider's short guide first, when it has programmes.
        assertEquals("Short now", GuidePlan.nowNext("provider", null, "P", short, "P", xml, 50)?.now?.title)
        // Provider match with nothing to show: nothing, as before.
        assertNull(GuidePlan.nowNext("provider", null, "P", emptyList(), "P", null, 50))
        assertNull(GuidePlan.nowNext("provider", null, "P", null, "P", null, 50))
        // A matched guide channel.
        assertEquals(NowNext(xml[0], xml[1], "G"), GuidePlan.nowNext("id", "g|1", "G", short, "P", xml, 50))
        assertEquals(NowNext(xml[0], xml[1], "G"), GuidePlan.nowNext("name", "g|1", "G", null, null, xml, 50))
        // Matched, nothing in the guide: the source and no titles.
        assertEquals(NowNext(source = "G"), GuidePlan.nowNext("name", "g|1", "G", null, null, emptyList(), 50))
        assertEquals(NowNext(source = "G"), GuidePlan.nowNext("name", "g|1", "G", short, "P", null, 50))
        // No guide, and "no guide" picked by hand.
        assertNull(GuidePlan.nowNext("none", null, null, short, "P", null, 50))
        assertNull(GuidePlan.nowNext("off", null, null, short, "P", null, 50))
        // Matched by hand: its guide channel, or meanwhile the provider's short guide (Q3).
        assertEquals("Xml now", GuidePlan.nowNext("override", "g|1", "G", short, "P", xml, 50)?.now?.title)
        assertEquals(NowNext(short[0], short[1], "P"), GuidePlan.nowNext("override", "g|1", "G", short, "P", emptyList(), 50))
        assertEquals(NowNext(source = "G"), GuidePlan.nowNext("override", "g|1", "G", null, null, null, 50))
    }

    @Test
    fun `a short guide names the server account and stream it came from`() {
        val a = GuidePlan.shortFrom("http://a", "u", "1")
        assertEquals(a, GuidePlan.shortFrom("http://a", "u", "1"))
        assertNotEquals(a, GuidePlan.shortFrom("http://b", "u", "1"))
        assertNotEquals(a, GuidePlan.shortFrom("http://a", "v", "1"))
        // Two accounts whose names share a 32-bit hash are still told apart.
        assertNotEquals(GuidePlan.shortFrom("http://a", "Aa", "1234"), GuidePlan.shortFrom("http://a", "BB", "1234"))
        assertTrue(GuidePlan.shortKey("ch", a).startsWith(GuidePlan.shortPrefix("ch")))
    }
}
