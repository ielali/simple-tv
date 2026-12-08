package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.data.SourceType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
        // My channels 3, 7 and 120; the one numbered 7 is provider 101, the one numbered 120 provider 7.
        val mine = listOf(
            LiveViews.lineup(lineup.copy(id = "A", number = 3, sourceId = "1"), numbered = true, logo = null),
            LiveViews.lineup(lineup, numbered = true, logo = null),
            LiveViews.lineup(lineup.copy(id = "C", number = 120, sourceId = "7"), numbered = true, logo = null),
        )
        // 101 is no lineup number: the next one up is 120, not the channel the provider numbers 101.
        assertEquals(120, PlaybackController.resolve(101, mine)?.number)
        // 7 is My channels' 7, not the provider's 7 (lineup 120).
        assertEquals(7, PlaybackController.resolve(7, mine)?.number)
        assertEquals(3, PlaybackController.resolve(3, mine)?.number)
    }
}

class SearchHitsTest {
    @Test
    fun `a live row found by Search carries the provider's number - a film never does`() {
        val live = CatalogItem(id = "9", name = "UK: News 24", type = CatalogType.LIVE, num = 101)
        val film = CatalogItem(id = "5", name = "Zorro", type = CatalogType.FILM, num = 3, year = "1998", minutes = 0)
        assertEquals(101, LiveViews.searchHit("p", live, percent = null).providerNumber)
        assertEquals("News 24", LiveViews.searchHit("p", live, percent = null).name)
        assertEquals(101, LiveViews.hit(LiveViews.searchHit("p", live, percent = null)).providerNumber)
        val f = LiveViews.searchHit("p", film, percent = 40)
        assertNull(f.providerNumber)
        assertNull(f.minutes)
        assertEquals(40, f.percent)
    }

    @Test
    fun `a YouTube playlist channel is marked as one - a single video and a stream are not`() {
        val list = Channel(id = "Y", number = 3, name = "Songs", url = "https://www.youtube.com/playlist?list=PL0123456789abcdef", type = SourceType.YOUTUBE)
        val video = list.copy(url = "https://www.youtube.com/watch?v=abcdefghijk")
        assertTrue(LiveViews.lineup(list, numbered = true, logo = null).playlist)
        assertFalse(LiveViews.lineup(video, numbered = true, logo = null).playlist)
        assertFalse(LiveViews.lineup(list.copy(type = SourceType.STREAM, url = "http://h/9.ts"), numbered = true, logo = null).playlist)
    }

    @Test
    fun `a subscription's YouTube playlist is marked as one in its lists and in Search`() {
        val item = CatalogItem("7", "Songs", CatalogType.LIVE, url = "https://www.youtube.com/playlist?list=PL0123456789abcdef")
        assertTrue(LiveViews.item("p", item).playlist)
        assertTrue(LiveViews.hit(LiveViews.searchHit("p", item, null)).playlist)
        val stream = item.copy(url = "http://h/7.ts")
        assertFalse(LiveViews.item("p", stream).playlist)
        assertFalse(LiveViews.hit(LiveViews.searchHit("p", stream, null)).playlist)
    }

    @Test
    fun `a subscription's YouTube entry is a YouTube channel in its lists and in Search`() {
        val video = CatalogItem("8", "Talks", CatalogType.LIVE, url = "https://www.youtube.com/watch?v=abcdefghijk")
        assertTrue(LiveViews.item("p", video).youtube)
        assertTrue(LiveViews.hit(LiveViews.searchHit("p", video, null)).youtube)
        val stream = video.copy(url = "http://h/8.ts")
        assertFalse(LiveViews.item("p", stream).youtube)
        assertFalse(LiveViews.hit(LiveViews.searchHit("p", stream, null)).youtube)
        // A list read without addresses says nothing yet: full screen learns it from the address.
        assertFalse(LiveViews.item("p", video.copy(url = null)).youtube)
    }
}
