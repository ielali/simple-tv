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
    fun `stopping before 30 seconds changes nothing`() {
        val f = WatchProgress.record(WatchFile(), "p1", film, "7", 600_000, hour, now = 1)
        val g = WatchProgress.record(WatchProgress.record(f, "p1", film, "8", 60_000, hour, now = 2), "p1", film, "7", 5_000, hour, now = 3)
        assertEquals(600_000L, g.at("7")?.positionMs)
        // It keeps its place in the list too.
        assertEquals(listOf("8", "7"), g.places.map { it.id })
        assertEquals(f, WatchProgress.record(f, "p1", film, "7", 0, 0, now = 4))
    }

    @Test
    fun `from 95 percent the film counts as watched and has no place`() {
        val f = WatchProgress.record(WatchFile(), "p1", film, "7", 3_420_000, hour, now = 1)
        val p = f.at("7")
        assertTrue(p!!.watched)
        assertEquals(0L, p.positionMs)
        assertNull(WatchProgress.resumeAt(p))
        assertTrue(WatchProgress.resumable(f, film).none())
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
    fun `places to resume come newest first and only of the type asked`() {
        var f = WatchFile()
        for (i in 1..25) f = WatchProgress.record(f, "p${i % 2}", film, "$i", 60_000, hour, now = i.toLong())
        f = WatchProgress.record(f, "p1", film, "w", hour, hour, now = 100)
        f = WatchProgress.record(f, "p1", CatalogType.SERIES, "s", 60_000, hour, now = 101, episode = "e1")
        val row = WatchProgress.resumable(f, film).toList()
        assertEquals((25 downTo 1).map { "$it" }, row.map { it.id })
    }

    @Test
    fun `recording a title again moves it to the front`() {
        var f = WatchProgress.record(WatchFile(), "p1", film, "a", 60_000, hour, now = 1)
        f = WatchProgress.record(f, "p1", film, "b", 60_000, hour, now = 2)
        f = WatchProgress.record(f, "p1", film, "a", 90_000, hour, now = 3)
        assertEquals(listOf("a", "b"), WatchProgress.resumable(f, film).map { it.id }.toList())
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
                WatchPlace("p1", film, "a", positionMs = 90_000, durationMs = hour, updatedAt = 9),
                WatchPlace("p1", film, "a", positionMs = 60_000, durationMs = hour, updatedAt = 50),
                WatchPlace("p1", film, "neg", positionMs = -5, durationMs = -1, updatedAt = 3),
                WatchPlace("p1", CatalogType.LIVE, "live", positionMs = 60_000, updatedAt = 4),
                WatchPlace("", film, "blank", positionMs = 60_000, updatedAt = 4),
                WatchPlace("p1", film, "", positionMs = 60_000, updatedAt = 4),
                WatchPlace("p1", film, "past", positionMs = 2 * hour, durationMs = hour, updatedAt = 2),
                WatchPlace("p1", film, "w", positionMs = 70_000, durationMs = hour, watched = true, updatedAt = 1),
            ),
        )
        val c = WatchProgress.clean(f, now = 100)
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

    @Test
    fun `huge numbers neither overflow nor outrank what is watched later`() {
        val f = WatchFile(
            places = listOf(
                WatchPlace("p1", film, "far", positionMs = Long.MAX_VALUE / 100 + 1, durationMs = 3_600_000_000, updatedAt = Long.MAX_VALUE),
                WatchPlace("p1", film, "long", positionMs = 60_000, durationMs = 97_088_126_703_734_483),
                WatchPlace("p1", film, "nolength", positionMs = Long.MAX_VALUE, durationMs = 0),
            ),
        )
        val c = WatchProgress.clean(f, now = 1_000)
        // Held to 48 hours: past the 48-hour length, so watched; never a negative product.
        assertTrue(c.at("far")!!.watched)
        assertEquals(1_000L, c.at("far")!!.updatedAt)
        assertFalse(c.at("long")!!.watched)
        assertEquals(WatchProgress.MAX_TIME_MS, c.at("long")!!.durationMs)
        assertEquals(1, WatchProgress.percent(c.at("long")))
        assertEquals(WatchProgress.MAX_TIME_MS, c.at("nolength")!!.positionMs)
        assertEquals(99, WatchProgress.percent(WatchPlace("p1", film, "x", positionMs = Long.MAX_VALUE, durationMs = Long.MAX_VALUE / 2)))
        val r = WatchProgress.record(WatchFile(), "p1", film, "7", Long.MAX_VALUE, Long.MAX_VALUE, now = 1)
        assertTrue(r.at("7")!!.watched)
        assertEquals(WatchProgress.MAX_TIME_MS, r.at("7")!!.durationMs)
    }

    @Test
    fun `names that are not ids are never kept`() {
        val bad = listOf("http://host/x", "a b", "a\nb", "x".repeat(WatchProgress.MAX_NAME + 1), "")
        for (name in bad) {
            assertTrue(WatchProgress.record(WatchFile(), name, film, "7", 60_000, hour, now = 1).places.isEmpty(), name)
            assertTrue(WatchProgress.record(WatchFile(), "p1", film, name, 60_000, hour, now = 1).places.isEmpty(), name)
        }
        assertTrue(WatchProgress.record(WatchFile(), "p1", CatalogType.LIVE, "7", 60_000, hour, now = 1).places.isEmpty())
        val ok = "x".repeat(WatchProgress.MAX_NAME)
        assertEquals(1, WatchProgress.record(WatchFile(), ok, film, "u0123456789abcdef", 60_000, hour, now = 1).places.size)
        val c = WatchProgress.clean(WatchFile(places = bad.map { WatchPlace("p1", film, it, positionMs = 60_000) }), now = 1)
        assertTrue(c.places.isEmpty())
    }

    @Test
    fun `a file of many places is cleaned to the first 500`() {
        // Read no further than it needs: a place past the 600th is never looked at.
        val many = object : AbstractList<WatchPlace>() {
            override val size = 20_000
            override fun get(index: Int): WatchPlace {
                check(index < 600) { "read place $index" }
                return WatchPlace("p1", film, "${index + 1}", positionMs = 60_000, updatedAt = index.toLong())
            }
        }
        val f = WatchFile(places = many)
        val c = WatchProgress.clean(f, now = 100_000)
        assertEquals(WatchProgress.MAX, c.places.size)
        assertEquals("1", c.places.first().id)
        assertEquals("500", c.places.last().id)
    }

    @Test
    fun `a save that changes nothing leaves the file as it was`() {
        val f = WatchProgress.record(WatchFile(), "p1", film, "7", 600_000, hour, now = 1)
        assertTrue(f === WatchProgress.record(f, "p1", film, "7", 600_000, hour, now = 2))
        val watched = WatchProgress.record(f, "p1", film, "7", hour, hour, now = 3)
        assertTrue(watched === WatchProgress.record(watched, "p1", film, "7", hour, hour, now = 4, ended = true))
        // Not at the front: it moves there, and its time with it.
        val g = WatchProgress.record(f, "p1", film, "8", 60_000, hour, now = 5)
        val h = WatchProgress.record(g, "p1", film, "7", 600_000, hour, now = 6)
        assertEquals(listOf("7", "8"), h.places.map { it.id })
        assertEquals(6L, h.at("7")!!.updatedAt)
        // Another place or length is a change.
        assertEquals(660_000L, WatchProgress.record(f, "p1", film, "7", 660_000, hour, now = 7).at("7")!!.positionMs)
    }

    // Series (M5 slice 4): a place per episode, the newest the series' own.

    private val series = CatalogType.SERIES

    private fun WatchFile.ep(series: String, episode: String, provider: String = "p1", at: Long = 600_000, length: Long = hour, now: Long = 1) =
        WatchProgress.record(this, provider, this@WatchProgressTest.series, series, at, length, now, episode = episode)

    @Test
    fun `each episode keeps its own place and the newest is the series place`() {
        val f = WatchFile().ep("s", "e1", at = hour).ep("s", "e2", at = 120_000, now = 2).ep("t", "x", now = 3)
        val marks = WatchProgress.episodes(f, "p1", "s")
        assertTrue(marks.getValue("e1").watched)
        assertEquals(120_000L, WatchProgress.resumeAt(marks.getValue("e2")))
        assertEquals("e2", WatchProgress.place(f, "p1", series, "s")?.episode)
        assertEquals(setOf("e1", "e2"), marks.keys)
        // Watching an episode again moves it, and with it the series, to the front.
        val g = f.ep("s", "e1", at = 300_000, now = 4)
        assertEquals("e1", WatchProgress.place(g, "p1", series, "s")?.episode)
        assertEquals(3, g.places.size)
    }

    @Test
    fun `a series is in Continue watching once while the episode it is on stopped part way`() {
        val f = WatchFile().ep("s", "e1", at = 300_000).ep("s", "e2", at = 400_000, now = 2).ep("t", "x", now = 3)
        assertEquals(listOf("t" to "x", "s" to "e2"), WatchProgress.resumable(f, series).map { it.id to it.episode }.toList())
        // Its newest episode watched to the end: the series leaves the row, though an older one stopped part way.
        val g = f.ep("s", "e2", at = hour, now = 4)
        assertEquals(listOf("t"), WatchProgress.resumable(g, series).map { it.id }.toList())
        assertTrue(WatchProgress.resumable(g, film).none())
    }

    @Test
    fun `an episode needs a name and a film has none`() {
        assertTrue(WatchProgress.record(WatchFile(), "p1", series, "s", 60_000, hour, now = 1).places.isEmpty())
        assertTrue(WatchProgress.record(WatchFile(), "p1", film, "7", 60_000, hour, now = 1, episode = "e1").places.isEmpty())
        assertTrue(WatchFile().ep("s", "a b").places.isEmpty())
        assertTrue(WatchFile().ep("s", "http://x/1").places.isEmpty())
        val c = WatchProgress.clean(
            WatchFile(
                places = listOf(
                    WatchPlace("p1", series, "s", positionMs = 60_000, episode = "e1"),
                    WatchPlace("p1", series, "s", positionMs = 90_000, episode = "e1"),
                    WatchPlace("p1", series, "s", positionMs = 60_000, episode = "e2"),
                    WatchPlace("p1", series, "s", positionMs = 60_000),
                    WatchPlace("p1", film, "7", positionMs = 60_000, episode = "e3"),
                ),
            ),
            now = 10,
        )
        assertEquals(listOf("e1" to 60_000L, "e2" to 60_000L), c.places.map { it.episode to it.positionMs })
    }

    @Test
    fun `an episode and a film with the same id are two places`() {
        val f = WatchProgress.record(WatchFile(), "p1", film, "7", 60_000, hour, now = 1).ep("7", "7", at = 90_000, now = 2)
        assertEquals(60_000L, f.at("7")?.positionMs)
        assertEquals(90_000L, WatchProgress.episodes(f, "p1", "7")["7"]?.positionMs)
        assertEquals(listOf("7"), WatchProgress.forget(f, "p2").places.map { it.id }.distinct())
    }
}
