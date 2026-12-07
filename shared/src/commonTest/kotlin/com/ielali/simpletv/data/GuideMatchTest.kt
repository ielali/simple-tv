package com.ielali.simpletv.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Matching a subscription's channel to a guide channel for the Guide grid (M6 slice 1). */
class GuideMatchTest {
    private fun gc(source: String, id: String, vararg names: String) = GuideChannel("$source|$id", id, names.toList(), source)

    private val channels = listOf(
        gc("xt:p1", "news.uk", "News One"),
        gc("xt:p2", "news.uk", "Other News"),
        gc("xt:p2", "sport.uk", "Sport Max"),
        gc("epgshare-au", "news.uk", "News One AU"),
        gc("epgshare-au", "seven.au", "Seven Sydney"),
        gc("m3u:p3", "kids.tv", "Kids TV"),
    )
    private val scoped = GuideMatch.Scoped(channels, order = listOf("xt:p1", "xt:p2", "m3u:p3", "epgshare-au"))

    @Test
    fun `a subscription's channel matches its own guide first`() {
        assertEquals("xt:p1|news.uk", scoped.match("NEWS.uk", "Anything", "p1"))
        assertEquals("xt:p2|news.uk", scoped.match("news.uk", "Anything", "p2"))
    }

    @Test
    fun `another subscription's guide is never used`() {
        // p1 has no sport.uk; p2's guide has it, but it is not p1's.
        assertNull(scoped.match("sport.uk", "Sport Max", "p1"))
        assertNull(scoped.match(null, "Kids TV", "p1"))
    }

    @Test
    fun `the free guides follow by id then by tidied name`() {
        assertEquals("epgshare-au|seven.au", scoped.match("seven.au", "x", "p1"))
        assertEquals("epgshare-au|seven.au", scoped.match(null, "AU: Seven HD", "p1"))
        assertEquals("epgshare-au|seven.au", scoped.match("unknown.id", "Seven", "p3"))
    }

    @Test
    fun `its own guide by name wins over a free guide by id`() {
        val s = GuideMatch.Scoped(
            listOf(gc("xt:p1", "a", "Seven"), gc("free", "seven.au", "Seven Sydney")),
            order = listOf("xt:p1", "free"),
        )
        assertEquals("xt:p1|a", s.match("seven.au", "Seven", "p1"))
        assertEquals("xt:p1|a", s.match(null, "Seven", "p1"))
        // Within the free guides an id still comes before a name.
        val f = GuideMatch.Scoped(
            listOf(gc("free", "x", "Seven"), gc("other", "seven.au", "Something")),
            order = listOf("free", "other"),
        )
        assertEquals("other|seven.au", f.match("seven.au", "Seven", "p1"))
    }

    @Test
    fun `the raw name is matched - not the name shown`() {
        assertEquals("xt:p1|news.uk", scoped.match(null, "UK: News One FHD", "p1"))
    }

    @Test
    fun `the first listed of two channels with one id wins`() {
        val s = GuideMatch.Scoped(listOf(gc("free", "dup", "First"), gc("free", "DUP", "Second")), order = listOf("free"))
        assertEquals("free|dup", s.match("dup", "x", null))
    }

    @Test
    fun `a channel of no subscription uses the free guides only`() {
        assertNull(scoped.match("news.uk", "x", null)?.takeIf { it.startsWith("xt:") })
        assertEquals("epgshare-au|news.uk", scoped.match("news.uk", "x", null))
    }

    @Test
    fun `a source missing from the order is never used`() {
        val s = GuideMatch.Scoped(listOf(gc("gone", "a", "A")), order = emptyList())
        assertNull(s.match("a", "A", null))
    }

    @Test
    fun `the grid reads the same list now and next comes from`() {
        assertEquals(listOf("short|c1|f"), GuidePlan.gridKeys("provider", null, "short|c1|f"))
        assertEquals(emptyList(), GuidePlan.gridKeys("provider", null, null))
        // The XMLTV match comes after the short guide, and alone while the short guide has not come.
        assertEquals(listOf("short|c1|f", "g|1"), GuidePlan.gridKeys("provider", null, "short|c1|f", fallback = "g|1"))
        assertEquals(listOf("g|1"), GuidePlan.gridKeys("provider", null, null, fallback = "g|1"))
        assertEquals(listOf("g|1"), GuidePlan.gridKeys("id", "g|1", null, fallback = "g|2"))
        // Matched by hand: that guide channel, else the provider's short guide meanwhile (plan Q3 of M2).
        assertEquals(listOf("g|1", "short|c1|f"), GuidePlan.gridKeys("override", "g|1", "short|c1|f"))
        assertEquals(listOf("g|1"), GuidePlan.gridKeys("id", "g|1", "short|c1|f"))
        assertEquals(listOf("g|1"), GuidePlan.gridKeys("name", "g|1", null))
        assertEquals(emptyList(), GuidePlan.gridKeys("off", null, "short|c1|f"))
        assertEquals(emptyList(), GuidePlan.gridKeys("none", null, null))
    }

    @Test
    fun `provider guides are named after their subscription`() {
        assertEquals(listOf("xt:p1", "m3u:p1"), GuidePlan.providerSources("p1"))
        assertEquals(true, GuidePlan.isProviderSource("xt:p1"))
        assertEquals(true, GuidePlan.isProviderSource("m3u:p1"))
        assertEquals(false, GuidePlan.isProviderSource("epgshare-au"))
    }
}
