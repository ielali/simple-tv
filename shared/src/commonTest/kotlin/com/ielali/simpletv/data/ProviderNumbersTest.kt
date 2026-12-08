package com.ielali.simpletv.data

import kotlin.test.Test
import kotlin.test.assertEquals

/** The provider's own channel numbers (F3): shown on its channels, never tuned. */
class ProviderNumbersTest {

    @Test
    fun `xtream keeps each channel's num and skips one that is missing or not a number`() {
        val body = """[
            {"num":101,"name":"News","stream_id":1,"category_id":"5"},
            {"num":"7","name":"Sport","stream_id":2,"category_id":"5"},
            {"name":"Plain","stream_id":3,"category_id":"5"},
            {"num":"abc","name":"Odd","stream_id":4,"category_id":"5"},
            {"num":0,"name":"Zero","stream_id":5,"category_id":"5"}
        ]"""
        val channels = XtreamApi.parseLiveStreams(body, "http://h", "u", "p", mapOf("5" to "News"), emptyList())
        assertEquals(mapOf("News" to 101, "Sport" to 7, "Plain" to null, "Odd" to null, "Zero" to null), channels.associate { it.name to it.providerNumber })
    }

    @Test
    fun `an m3u entry's tvg-chno is its number - and none without one`() {
        val text = """
            #EXTM3U
            #EXTINF:-1 tvg-chno="12" group-title="News",Twelve
            http://h/12.ts
            #EXTINF:-1 tvg-chno="x9",Odd
            http://h/x.ts
            #EXTINF:-1,Plain
            http://h/p.ts
        """.trimIndent()
        assertEquals(listOf(12, null, null), M3uParser.parse(text).map { it.providerNumber })
    }

    @Test
    fun `the number never reaches a saved lineup`() {
        val ch = Channel(id = "a", number = 3, name = "News", url = "http://h/1.ts", providerNumber = 101)
        val json = kotlinx.serialization.json.Json.encodeToString(ChannelList.serializer(), ChannelList(channels = listOf(ch)))
        assertEquals(false, json.contains("101"))
    }
}
