package com.ielali.simpletv.data

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Where films stopped (M5 slice 3, plan Q4): the rules, the file's clean-up, and forgetting a subscription. */
class WatchProgressTest {

    private val film = CatalogType.FILM
    private val hour = 3_600_000L

    private fun WatchFile.at(id: String, provider: String = "p1") = WatchProgress.place(this, provider, film, id)

    @Test
    fun `a place is kept from 30 seconds in`() {
        val f = WatchProgress.record(WatchFile(), "p1", film, "7", positionMs = 29_999, durationMs = hour, now = 1)
        assertNull(f.at("7"))
        assertTrue(f.places.isEmpty())
        val g = WatchProgress.record(WatchFile(), "p1", film, "7", positionMs = 30_000, durationMs = hour, now = 1)
        assertEquals(30_000L, g.at("7")?.positionMs)
        assertEquals(30_000L, WatchProgress.resumeAt(g.at("7")))
    }

    @Test
    fun `stopping early again forgets the place`() {
        val f = WatchProgress.record(WatchFile(), "p1", film, "7", 600_000, hour, now = 1)
        val g = WatchProgress.record(f, "p1", film, "7", 5_000, hour, now = 2)
        assertNull(g.at("7"))
    }

    @Test
    fun `from 95 percent the film counts as watched and has no place`() {
        val f = WatchProgress.record(WatchFile(), "p1", film, "7", 3_420_000, hour, now = 1)
        val p = f.at("7")
        assertTrue(p!!.watched)
        assertEquals(0L, p.positionMs)
        assertNull(WatchProgress.resumeAt(p))
        assertTrue(WatchProgress.recent(f, film).isEmpty())
        val under = WatchProgress.record(WatchFile(), "p1", film, "7", 3_419_999, hour, now = 1)
        assertFalse(under.at("7")!!.watched)
    }

    @Test
    fun `a film that ran to its end is watched though its length is unknown`() {
        val f = WatchProgress.record(WatchFile(), "p1", film, "7", 50_000, 0, now = 1, ended = true)
        assertTrue(f.at("7")!!.watched)
        val g = WatchProgress.record(WatchFile(), "p1", film, "7", 50_000, 0, now = 1)
        assertFalse(g.at("7")!!.watched)
        assertEquals(50_000L, g.at("7")!!.positionMs)
    }

    @Test
    fun `watching again from the start keeps the watched mark until a place is kept`() {
        val f = WatchProgress.record(WatchFile(), "p1", film, "7", hour, hour, now = 1)
        val early = WatchProgress.record(f, "p1", film, "7", 10_000, hour, now = 2)
        assertTrue(early.at("7")!!.watched)
        val later = WatchProgress.record(early, "p1", film, "7", 600_000, hour, now = 3)
        assertFalse(later.at("7")!!.watched)
        assertEquals(600_000L, WatchProgress.resumeAt(later.at("7")))
    }

    @Test
    fun `percent is whole and between 1 and 99`() {
        assertEquals(38, WatchProgress.percent(WatchPlace("p1", film, "7", positionMs = 2_280_000, durationMs = 6_000_000)))
        assertEquals(1, WatchProgress.percent(WatchPlace("p1", film, "7", positionMs = 30_000, durationMs = 10 * hour)))
        assertEquals(99, WatchProgress.percent(WatchPlace("p1", film, "7", positionMs = 5_999_000, durationMs = 6_000_000)))
        assertNull(WatchProgress.percent(WatchPlace("p1", film, "7", positionMs = 60_000, durationMs = 0)))
        assertNull(WatchProgress.percent(WatchPlace("p1", film, "7", watched = true, durationMs = hour)))
        assertNull(WatchProgress.percent(null))
    }

    @Test
    fun `the row holds the 20 most recent places newest first`() {
        var f = WatchFile()
        for (i in 1..25) f = WatchProgress.record(f, "p${i % 2}", film, "$i", 60_000, hour, now = i.toLong())
        f = WatchProgress.record(f, "p1", film, "w", hour, hour, now = 100)
        f = WatchProgress.record(f, "p1", CatalogType.SERIES, "s", 60_000, hour, now = 101)
        val row = WatchProgress.recent(f, film)
        assertEquals(20, row.size)
        assertEquals((25 downTo 6).map { "$it" }, row.map { it.id })
    }

    @Test
    fun `recording a title again moves it to the front`() {
        var f = WatchProgress.record(WatchFile(), "p1", film, "a", 60_000, hour, now = 1)
        f = WatchProgress.record(f, "p1", film, "b", 60_000, hour, now = 2)
        f = WatchProgress.record(f, "p1", film, "a", 90_000, hour, now = 3)
        assertEquals(listOf("a", "b"), WatchProgress.recent(f, film).map { it.id })
        assertEquals(2, f.places.size)
    }

    @Test
    fun `the same id in two subscriptions is two places`() {
        var f = WatchProgress.record(WatchFile(), "p1", film, "7", 60_000, hour, now = 1)
        f = WatchProgress.record(f, "p2", film, "7", 120_000, hour, now = 2)
        assertEquals(60_000L, f.at("7", "p1")?.positionMs)
        assertEquals(120_000L, f.at("7", "p2")?.positionMs)
    }

    @Test
    fun `the file keeps the 500 most recent`() {
        var f = WatchFile()
        for (i in 1..510) f = WatchProgress.record(f, "p1", film, "$i", 60_000, hour, now = i.toLong())
        assertEquals(500, f.places.size)
        assertNull(f.at("10"))
        assertEquals(60_000L, f.at("11")?.positionMs)
    }

    @Test
    fun `forgetting subscriptions drops their places`() {
        var f = WatchProgress.record(WatchFile(), "p1", film, "7", 60_000, hour, now = 1)
        f = WatchProgress.record(f, "p2", film, "8", 60_000, hour, now = 2)
        assertEquals(listOf("8"), WatchProgress.forget(f, "p1").places.map { it.id })
        assertEquals(listOf("7"), WatchProgress.keepOnly(f, setOf("p1")).places.map { it.id })
    }

    @Test
    fun `a file from elsewhere is cleaned as it is read`() {
        val f = WatchFile(
            places = listOf(
                WatchPlace("p1", film, "a", positionMs = 60_000, durationMs = hour, updatedAt = 5),
                WatchPlace("p1", film, "a", positionMs = 90_000, durationMs = hour, updatedAt = 9),
                WatchPlace("p1", film, "neg", positionMs = -5, durationMs = -1, updatedAt = 3),
                WatchPlace("p1", CatalogType.LIVE, "live", positionMs = 60_000, updatedAt = 4),
                WatchPlace("", film, "blank", positionMs = 60_000, updatedAt = 4),
                WatchPlace("p1", film, "", positionMs = 60_000, updatedAt = 4),
                WatchPlace("p1", film, "past", positionMs = 2 * hour, durationMs = hour, updatedAt = 2),
                WatchPlace("p1", film, "w", positionMs = 70_000, durationMs = hour, watched = true, updatedAt = 1),
            ),
        )
        val c = WatchProgress.clean(f)
        assertEquals(listOf("a", "past", "w"), c.places.map { it.id })
        assertEquals(90_000L, c.at("a")?.positionMs)
        // Past the film's end: watched. Watched: no place.
        assertTrue(c.at("past")!!.watched)
        assertEquals(0L, c.at("w")!!.positionMs)
    }

    @Test
    fun `the file reads back as written and ignores what it does not know`() {
        val f = WatchProgress.record(WatchFile(), "p1", film, "7", 60_000, hour, now = 1)
        val json = Json { encodeDefaults = true }
        assertEquals(f, Json { ignoreUnknownKeys = true }.decodeFromString(WatchFile.serializer(), json.encodeToString(WatchFile.serializer(), f)))
        val newer = """{"version":2,"places":[{"provider":"p1","type":"FILM","id":"7","positionMs":60000,"durationMs":1,"lang":"x"}],"other":1}"""
        assertEquals("7", Json { ignoreUnknownKeys = true }.decodeFromString(WatchFile.serializer(), newer).places.single().id)
    }
}
