package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.Channel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** How Live TV, Search and full screen name a channel: My channels' number, or the provider's (F3). */
class LiveViewsTest {

    private val item = CatalogItem(id = "9", name = "UK: News 24 HD", type = CatalogType.LIVE, group = "News", num = 101)
    private val lineup = Channel(id = "L", number = 7, name = "UK: News 24 HD", url = "http://h/9.ts", providerId = "p", sourceId = "9")

    @Test
    fun `a subscription's channel carries the provider's number and no number of its own`() {
        val v = LiveViews.item("p", item)
        assertEquals(101, v.providerNumber)
        assertNull(v.number)
        assertEquals("News 24", v.name)
    }

    @Test
    fun `provider 101 in My channels as 7 shows 7 in My channels and 101 in its subscription`() {
        val mine = LiveViews.lineup(lineup, numbered = true, logo = null)
        assertEquals(7, mine.number)
        assertNull(mine.providerNumber)
        val browsed = LiveViews.lineup(lineup, numbered = false, logo = null, providerNumber = item.num)
        assertNull(browsed.number)
        assertEquals(101, browsed.providerNumber)
        assertEquals("lineup:L", browsed.key)
    }

    @Test
    fun `a search result keeps its provider number when it plays`() {
        val hit = SearchHit("item:p:9", CatalogType.LIVE, "News 24", providerId = "p", itemId = "9", providerNumber = 101)
        assertEquals(101, LiveViews.hit(hit).providerNumber)
        assertEquals("item:p:9", LiveViews.hit(hit).key)
    }

    @Test
    fun `digits tune My channels only - a provider number is never a target`() {
        val mine = listOf(LiveViews.lineup(lineup, numbered = true, logo = null))
        // 101 is the provider's number of the same channel: the tuner's rule takes the next one up, else the first.
        assertEquals(7, PlaybackController.resolve(101, mine)?.number)
        assertEquals(7, PlaybackController.resolve(3, mine)?.number)
    }
}
