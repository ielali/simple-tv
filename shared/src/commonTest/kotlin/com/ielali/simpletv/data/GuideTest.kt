package com.ielali.simpletv.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GuideTest {

    private fun t(s: String) = XmltvTime.parse(s)!!

    @Test
    fun `xmltv times honour their offset and default to UTC`() {
        assertEquals(t("20261124083000 +0000"), t("20261124193000 +1100"))
        assertEquals(t("20261124083000 +0000"), t("20261124083000"))
        assertEquals(t("20261124083000 +0000"), t("20261124113000 +03:00"))
        assertNull(XmltvTime.parse("soon"))
    }

    @Test
    fun `xmltv times are read as java time's smart resolver read them`() {
        assertEquals(t("20261124083000 +0000"), t("202611240830"))
        assertEquals(t("20240229120000"), t("20240230120000"))
        assertEquals(t("20250228120000"), t("20250229120000"))
        assertEquals(t("20260430120000"), t("20260431120000"))
        assertEquals(t("20261125000000"), t("20261124240000"))
        assertEquals(t("20261124083000 +0000"), t("20261124193000 +1100 (AEDT)"))
        assertEquals(0L, t("19700101000000"))
        assertEquals(1795509000000L, t("20261124193000 +1100"))
        assertNull(XmltvTime.parse("00001124120000"))
        assertNull(XmltvTime.parse("20261324120000"))
        assertNull(XmltvTime.parse("20261132120000"))
        assertNull(XmltvTime.parse("20261124240100"))
        assertNull(XmltvTime.parse("20261124126000"))
        assertNull(XmltvTime.parse("2026-11-24 19:30"))
        assertEquals(t("20261124120000 +1800"), t("20261123180000"))
        assertFailsWith<IllegalArgumentException> { XmltvTime.parse("20261124120000 +1900") }
        assertFailsWith<IllegalArgumentException> { XmltvTime.parse("20261124120000 +1801") }
        assertFailsWith<IllegalArgumentException> { XmltvTime.parse("20261124120000 -0060") }
    }

    @Test
    fun `base64 decoding and the strict UTF-8 check`() {
        assertEquals("ABC", Base64Lite.decode("QUJD")?.decodeToString())
        assertEquals("AB", Base64Lite.decode("QUI=")?.decodeToString())
        assertNull(Base64Lite.decode("QUJD!"))
        assertEquals("محمد", XtreamGuide.maybeBase64("2YXYrdmF2K8="))
        assertEquals("wMA=", XtreamGuide.maybeBase64("wMA="), "invalid UTF-8 stays as it came")
        assertEquals("SGVsbG8Ad29ybGQ=", XtreamGuide.maybeBase64("SGVsbG8Ad29ybGQ="), "control characters: not text")
        assertEquals("Hello\nWorld", XtreamGuide.maybeBase64("SGVsbG8KV29ybGQ="))
    }

    @Test
    fun `now and next`() {
        val list = listOf(Programme(100, 200, "A"), Programme(200, 300, "B"), Programme(300, 400, "C"))
        val nn = NowNext.of(list, 250, "guide")
        assertEquals("B", nn.now?.title); assertEquals("C", nn.next?.title)
        val gap = NowNext.of(list, 50, null)
        assertNull(gap.now); assertEquals("A", gap.next?.title)
    }

    @Test
    fun `names are tidied and matched`() {
        assertEquals("7", GuideMatch.normalise("AU: Seven HD (Sydney)"))
        assertEquals("abc", GuideMatch.normalise("ABC TV Sydney"))
        assertEquals("al jazeera", GuideMatch.normalise("AR | Al Jazeera Arabic FHD"))
        assertEquals("9", GuideMatch.normalise("Channel 9"))
        val index = GuideMatch.Index(listOf(
            GuideChannel("g|ABC.au", "ABC.au", listOf("ABC TV Sydney"), "g"),
            GuideChannel("g|Seven.au", "Seven.au", listOf("7 Sydney"), "g"),
        ))
        val ch = Channel("c1", 1, "Seven HD", url = "x")
        assertEquals("g|Seven.au", GuideMatch.match(ch, index))
        assertEquals("g|ABC.au", GuideMatch.match(ch.copy(name = "Something", epgId = "abc.AU"), index))
        assertNull(GuideMatch.match(ch.copy(name = "Unknown channel"), index))
    }

    @Test
    fun `xtream short guide decodes base64 and uses timestamps`() {
        val body = """{"epg_listings":[
            {"id":"1","title":"QUJDIE5ld3M=","description":"VGhlIGRheSdzIG5ld3Mu","start":"2026-11-24 18:00:00","end":"2026-11-24 19:00:00","start_timestamp":"1795935600","stop_timestamp":"1795939200"},
            {"id":"2","title":"Plain title","description":"","start_timestamp":1795939200,"stop_timestamp":1795941000}]}"""
        val list = XtreamGuide.parse(body)
        assertEquals("ABC News", list[0].title)
        assertEquals("The day's news.", list[0].desc)
        assertEquals(1795935600000L, list[0].start)
        assertEquals("Plain title", list[1].title)
        assertNull(list[1].desc)
        assertTrue(XtreamGuide.parse("[]").isEmpty())
        // Words that happen to look like base64 but decode to junk stay as they are.
        assertEquals("News", XtreamGuide.maybeBase64("News"))
    }

    @Test
    fun `m3u keeps guide ids and the playlist's guide link`() {
        val text = "#EXTM3U x-tvg-url=\"http://guide.example/epg.xml.gz,http://other\"\n#EXTINF:-1 tvg-id=\"ABC.au\" group-title=\"AU\",ABC\nhttp://s/1.m3u8\n"
        assertEquals("http://guide.example/epg.xml.gz", M3uParser.guideUrl(text))
        assertEquals("ABC.au", M3uParser.parse(text).single().epgId)
        assertNull(M3uParser.guideUrl("#EXTM3U\n"))
    }

    @Test
    fun `presets and defaults`() {
        assertEquals(listOf("epgshare01-au"), GuidePresets.defaultFor("au"))
        assertTrue(GuidePresets.defaultFor("FR").isEmpty())
        assertTrue(GuidePresets.ALL.all { it.url.startsWith("https://") })
    }

    @Test
    fun `xtream stream id comes from the source id else from the end of the stream address`() {
        assertEquals("1234", XtreamGuide.streamId("1234", "http://h/live/u/p/1234.ts"))
        assertEquals("5678", XtreamGuide.streamId("u0a1b2c3d4e5f6a7b", "http://h:8080/live/u/p/5678.m3u8"))
        assertEquals("91", XtreamGuide.streamId(null, "http://h/u/p/91"))
        assertEquals("42", XtreamGuide.streamId(null, "http://h/live/u/p/42.ts?token=abc"))
        assertEquals(null, XtreamGuide.streamId("uabc", "http://h/stream/news.m3u8"))
    }

    @Test
    fun `the provider's whole guide address`() {
        assertEquals("http://h.example:8080/xmltv.php?username=me&password=p%26w", XtreamApi.xmltvUrl("http://h.example:8080", "me", "p&w"))
    }
}
