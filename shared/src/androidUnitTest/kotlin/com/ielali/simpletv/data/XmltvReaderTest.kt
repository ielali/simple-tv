package com.ielali.simpletv.data

import org.kxml2.io.KXmlParser
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The guide reader on a real XmlPullParser (kxml2, as Android's own is not on the JVM), through
 * the [AndroidXmlPull] adapter the TV uses. JVM only, so it lives here.
 */
class XmltvReaderTest {

    private fun t(s: String) = XmltvTime.parse(s)!!

    private fun parser(xml: String): XmlPullParser = KXmlParser().apply { setInput(StringReader(xml)) }

    private val xml = """<?xml version="1.0" encoding="UTF-8"?>
        <tv>
          <channel id="ABC.au"><display-name>ABC TV Sydney</display-name><display-name>ABC</display-name></channel>
          <channel id="Seven.au"><display-name>7 Sydney</display-name><icon src="https://img.example/7.png"/><icon src="https://img.example/7b.png"/></channel>
          <channel id="Other.us"><display-name>Other</display-name></channel>
          <programme start="20261124180000 +1100" stop="20261124190000 +1100" channel="ABC.au">
            <title lang="en">ABC News</title><desc>The day's news.</desc><category>News</category>
          </programme>
          <programme start="20261124190000 +1100" stop="20261124193000 +1100" channel="ABC.au">
            <title>Gardening Australia</title><episode-num system="xmltv_ns">35.3.0/1</episode-num><icon src="x"/>
          </programme>
          <programme start="20261130190000 +1100" stop="20261130193000 +1100" channel="ABC.au"><title>Too far ahead</title></programme>
          <programme start="20261124180000 +1100" stop="20261124190000 +1100" channel="Other.us"><title>Not wanted</title></programme>
        </tv>"""

    @Test
    fun `xmltv reader keeps wanted channels inside the window`() {
        val pull = AndroidXmlPull(parser(xml))
        val channels = mutableMapOf<String, List<String>>()
        val progs = mutableListOf<Pair<String, Programme>>()
        XmltvReader.read(pull, t("20261124060000"), t("20261126000000"), { it != "Other.us" }, { id, n -> channels[id] = n }, { c, p -> progs += c to p })
        assertEquals(listOf("ABC TV Sydney", "ABC"), channels["ABC.au"])
        assertEquals(3, channels.size)
        assertEquals(listOf("ABC News", "Gardening Australia"), progs.map { it.second.title })
        assertEquals("News", progs[0].second.category)
        assertEquals("The day's news.", progs[0].second.desc)
        assertEquals("S36 E4", progs[1].second.episode)
    }

    @Test
    fun `xmltv reader keeps a channel's first web logo`() {
        val pull = AndroidXmlPull(parser(xml))
        val icons = mutableMapOf<String, String>()
        XmltvReader.read(pull, t("20261124060000"), t("20261126000000"), { true }, { _, _ -> }, { _, _ -> }, { id, url -> icons[id] = url })
        assertEquals(mapOf("Seven.au" to "https://img.example/7.png"), icons)
    }

    @Test
    fun `the adapter's event numbers are XmlPullParser's`() {
        assertEquals(XmlPullParser.END_DOCUMENT, XmlPull.END_DOCUMENT)
        assertEquals(XmlPullParser.START_TAG, XmlPull.START_TAG)
        assertEquals(XmlPullParser.END_TAG, XmlPull.END_TAG)
    }

    /** Odd documents: a channel without an id, unknown and nested elements, bad times, a cut-off end. */
    private val odd = listOf(
        xml,
        """<tv><channel><display-name>No id</display-name><icon src="https://x/y.png"/></channel>
          <channel id="A"><display-name> </display-name><icon src="ftp://no"/><icon src=" http://ok/a.png "/><url>u</url></channel>
          <programme start="20261124180000 +1100" channel="A"><title>No stop</title><sub><title>nested</title></sub>
            <episode-num system="onscreen">Ep 3</episode-num><episode-num system="xmltv_ns">1.2.</episode-num></programme>
          <programme start="bad" stop="20261124190000" channel="A"><title>Bad start</title></programme>
          <programme start="20261124190000" channel="A"><title>   </title></programme>
          <programme start="20261124200000 -0530" stop="20261124210000 -05:30" channel="A"><title>Offset</title><desc></desc></programme>
          <programme start="20261124200000" stop="20261124210000"><title>No channel</title></programme>
        </tv>""",
        """<tv><channel id="C"><display-name>Cut""",
        """<tv><programme start="20261124180000" stop="20261124190000" channel="C"><title>Cut off""",
        """<tv><programme start="20261124180000 +1900" stop="20261124190000" channel="C"><title>Offset too far</title></programme></tv>""",
    )

    /** What a reader reported, or how it failed. */
    private fun run(read: (XmlPullParser, MutableList<String>) -> Unit, doc: String): List<String> {
        val out = mutableListOf<String>()
        try { read(parser(doc), out) } catch (e: Exception) { out += "threw" } // DateTimeException then, IllegalArgumentException now: both fail the download
        return out
    }

    private val from = 1795960800000L // 2026-11-24 06:00 UTC
    private val to = 1796083200000L // 2026-11-26 00:00 UTC

    @Test
    fun `reads the same as the TV's reader did`() {
        for (doc in odd) {
            val old = run({ p, out ->
                LegacyXmltvReader.read(p, from, to, { it != "Other.us" }, { id, n -> out += "channel $id $n" }, { c, pr -> out += "programme $c $pr" }, { id, u -> out += "icon $id $u" })
            }, doc)
            val new = run({ p, out ->
                XmltvReader.read(AndroidXmlPull(p), from, to, { it != "Other.us" }, { id, n -> out += "channel $id $n" }, { c, pr -> out += "programme $c $pr" }, { id, u -> out += "icon $id $u" })
            }, doc)
            assertEquals(old, new, doc)
        }
    }

    /** Every call made on the parser, with its arguments and answer. */
    private fun recording(p: XmlPullParser, log: MutableList<String>): XmlPullParser =
        Proxy.newProxyInstance(XmlPullParser::class.java.classLoader, arrayOf(XmlPullParser::class.java)) { _, m, args ->
            val result = try { m.invoke(p, *(args ?: emptyArray())) } catch (e: InvocationTargetException) {
                log += "${m.name}${args?.toList().orEmpty()} threw ${e.targetException::class.java.name}"; throw e.targetException
            }
            log += "${m.name}${args?.toList().orEmpty()} = $result"
            result
        } as XmlPullParser

    @Test
    fun `makes the same parser calls in the same order as the TV's reader did`() {
        for (doc in odd) {
            val old = mutableListOf<String>()
            val new = mutableListOf<String>()
            runCatching { LegacyXmltvReader.read(recording(parser(doc), old), from, to, { it != "Other.us" }, { _, _ -> }, { _, _ -> }, { _, _ -> }) }
            runCatching { XmltvReader.read(AndroidXmlPull(recording(parser(doc), new)), from, to, { it != "Other.us" }, { _, _ -> }, { _, _ -> }, { _, _ -> }) }
            assertEquals(old, new, doc)
        }
    }
}
