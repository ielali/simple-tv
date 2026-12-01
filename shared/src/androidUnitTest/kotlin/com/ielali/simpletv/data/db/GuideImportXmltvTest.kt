package com.ielali.simpletv.data.db

import com.ielali.simpletv.data.AndroidXmlPull
import com.ielali.simpletv.data.GuideChannel
import com.ielali.simpletv.data.GuidePlan
import com.ielali.simpletv.data.XmltvReader
import com.ielali.simpletv.data.XmltvTime
import kotlinx.coroutines.test.runTest
import org.kxml2.io.KXmlParser
import java.io.StringReader
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** An XMLTV guide streamed into the database as GuideService reads one, window trimmed at both ends. */
class GuideImportXmltvTest {
    private val db = inMemoryTellyDatabase()
    @AfterTest fun close() = db.close()

    private fun t(s: String) = XmltvTime.parse(s)!!

    private val xml = """<?xml version="1.0" encoding="UTF-8"?>
        <tv>
          <channel id="a"><display-name>A One</display-name><icon src="https://img.example/a.png"/></channel>
          <programme start="20261124073000 +0000" stop="20261124083000 +0000" channel="a"><title>Ended before the window</title></programme>
          <programme start="20261124093000 +0000" stop="20261124103000 +0000" channel="a"><title>Started before, still on</title></programme>
          <programme start="20261124103000 +0000" stop="20261124113000 +0000" channel="a"><title>Next</title></programme>
          <programme start="20261125110000 +0000" stop="20261125120000 +0000" channel="a"><title>Past the window</title></programme>
          <channel id="b"><display-name>B</display-name></channel>
          <programme start="20261124100000 +0000" stop="20261124110000 +0000" channel="b"><title>B now</title></programme>
        </tv>"""

    @Test
    fun `every channel's programmes inside the window are kept`() = runTest {
        val now = t("20261124100000 +0000")
        val counts = GuideImport(db) { now }.replace("free", GuideImport.Limits()) { sink ->
            val icons = HashMap<String, String>()
            val seen = ArrayList<GuideChannel>()
            XmltvReader.read(
                AndroidXmlPull(KXmlParser().apply { setInput(StringReader(xml)) }), GuidePlan.window(now).first, GuidePlan.window(now).second,
                keep = { true },
                onChannel = { id, names -> seen += GuideChannel("free|$id", id, names, "free") },
                onProgramme = { id, p -> sink.programme("free|$id", p) },
                onIcon = { id, url -> icons[id] = url },
            )
            for (c in seen) sink.channel(c.copy(icon = icons[c.id]))
        }
        assertEquals(3, counts.programmes)
        val guide = db.guide()
        assertEquals("Started before, still on", guide.now("free|a", now)?.title)
        assertEquals("Next", guide.next("free|a", now)?.title)
        assertNull(guide.next("free|a", t("20261124110000 +0000")))
        assertEquals("B now", guide.now("free|b", now)?.title)
        assertEquals("https://img.example/a.png", guide.channels().first { it.id == "a" }.icon)
    }
}
