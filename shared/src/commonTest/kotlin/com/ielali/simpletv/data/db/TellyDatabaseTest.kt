package com.ielali.simpletv.data.db

import com.ielali.simpletv.data.Catalog
import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.Episode
import com.ielali.simpletv.data.GuideChannel
import com.ielali.simpletv.data.NowNext
import com.ielali.simpletv.data.Programme
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** The cache database on the bundled SQLite: the same tests run on the JVM and the Apple simulators. */
class TellyDatabaseTest {

    private val db = inMemoryTellyDatabase()
    private val catalog = db.catalog()
    private val guide = db.guide()

    @AfterTest
    fun close() = db.close()

    private fun cat(provider: String, items: List<CatalogItem>, guideUrl: String? = null) =
        Catalog(providerId = provider, loadedAt = 42, source = "xtream", items = items, guideUrl = guideUrl)

    private fun film(id: String, name: String, group: String? = "Action", url: String? = "http://h/$id.mp4") =
        CatalogItem(id = id, name = name, type = CatalogType.FILM, group = group, year = "2001", minutes = 95, ext = "mp4",
            url = url, headers = mapOf("User-Agent" to "x"), score = 7.5, added = 1_700_000_000_000)

    @Test
    fun `a catalog reads back as written with addresses kept apart`() = runTest {
        val items = listOf(
            film("1", "Zorro"),
            film("2", "الرسالة", group = null),
            CatalogItem(id = "1", name = "News 24", type = CatalogType.LIVE, group = "News", epgId = "news.24", url = "http://h/live/1.ts"),
        )
        catalog.replace(cat("p1", items))

        assertEquals(listOf("1", "2"), catalog.page("p1", CatalogType.FILM, null, "", 0, 10).map { it.id })
        assertEquals(items[0], catalog.item("p1", CatalogType.FILM, "1"))
        assertEquals(items[1], catalog.item("p1", CatalogType.FILM, "2"))
        assertEquals(items[2], catalog.item("p1", CatalogType.LIVE, "1"))
        // The page's rows carry no address.
        assertNull(catalog.page("p1", CatalogType.LIVE, null, "", 0, 10).single().toItem(source = null).url)
        assertEquals(2, catalog.count("p1", CatalogType.FILM))
        assertNull(catalog.item("p1", CatalogType.SERIES, "1"))
    }

    @Test
    fun `replacing a provider's catalog drops its old rows and leaves others alone`() = runTest {
        catalog.replace(cat("p1", listOf(film("1", "Old"), film("2", "Gone"))))
        catalog.replace(cat("p2", listOf(film("1", "Other"))))
        catalog.putEpisodes("p1", "s1", listOf(Episode("e1", 1, 1, "Pilot")))

        catalog.replace(cat("p1", listOf(film("1", "New"))))

        assertEquals(listOf("New"), catalog.page("p1", CatalogType.FILM, null, "", 0, 10).map { it.name })
        assertNull(catalog.item("p1", CatalogType.FILM, "2"))
        assertEquals(listOf("Other"), catalog.page("p2", CatalogType.FILM, null, "", 0, 10).map { it.name })
        assertEquals(listOf("p1", "p2"), catalog.providers().sorted())
        // Episodes belong to the series, which a refresh does not remove.
        assertEquals(1, catalog.episodes("p1", "s1").size)

        catalog.deleteProvider("p1")
        assertEquals(listOf("p2"), catalog.providers())
        assertEquals(0, catalog.episodes("p1", "s1").size)
        assertNull(catalog.item("p1", CatalogType.FILM, "1"))
    }

    @Test
    fun `pages keep the provider's order by category and search key`() = runTest {
        val items = (0 until 25).map { film("$it", "Film $it", group = if (it % 2 == 0) "Even" else null) }
        catalog.replace(cat("p1", items))

        assertEquals((10 until 20).map { "$it" }, catalog.page("p1", CatalogType.FILM, null, "", 10, 10).map { it.id })
        assertEquals(listOf("0", "2", "4"), catalog.page("p1", CatalogType.FILM, "Even", "", 0, 3).map { it.id })
        // "" is "No category": the items without a group.
        assertEquals(listOf("1", "3"), catalog.page("p1", CatalogType.FILM, "", "", 0, 2).map { it.id })
        assertEquals(listOf("1", "10", "11"), catalog.page("p1", CatalogType.FILM, null, CatalogRows.searchWord("Film 1"), 0, 3).map { it.id })
        // In the order each category first appears; sorting by size is CatalogQuery's job.
        assertEquals(listOf(CategoryCount("Even", 13, 0), CategoryCount("", 12, 1)), catalog.categories("p1", CatalogType.FILM))
    }

    @Test
    fun `the search key matches any case in Arabic too by name or category`() = runTest {
        catalog.replace(cat("p1", listOf(film("1", "THE Matrix", group = "Sci-Fi"), film("2", "الرسالة", group = "دراما"), film("3", "Ünïcode"))))
        assertEquals(listOf("1"), catalog.page("p1", CatalogType.FILM, null, CatalogRows.searchWord("matrix"), 0, 10).map { it.id })
        assertEquals(listOf("1"), catalog.page("p1", CatalogType.FILM, null, CatalogRows.searchWord("sci-"), 0, 10).map { it.id })
        assertEquals(listOf("2"), catalog.page("p1", CatalogType.FILM, null, CatalogRows.searchWord("رسال"), 0, 10).map { it.id })
        assertEquals(listOf("2"), catalog.page("p1", CatalogType.FILM, null, CatalogRows.searchWord("درام"), 0, 10).map { it.id })
        assertEquals(listOf("3"), catalog.page("p1", CatalogType.FILM, null, CatalogRows.searchWord("ÜNÏ"), 0, 10).map { it.id })
        // LIKE's wildcards are plain characters here.
        assertEquals(emptyList(), catalog.page("p1", CatalogType.FILM, null, CatalogRows.searchWord("%"), 0, 10).map { it.id })
    }

    @Test
    fun `an id listed twice keeps both items and looks up the first`() = runTest {
        // An M3U can list one address under two names and groups.
        catalog.replace(cat("p1", listOf(film("x", "News", group = "World", url = "http://h/a"), film("x", "News HD", group = "Local", url = "http://h/b"))))

        assertEquals(listOf("News", "News HD"), catalog.page("p1", CatalogType.FILM, null, "", 0, 10).map { it.name })
        assertEquals(listOf(CategoryCount("World", 1, 0), CategoryCount("Local", 1, 1)), catalog.categories("p1", CatalogType.FILM))
        val first = catalog.item("p1", CatalogType.FILM, "x")
        assertEquals("News" to "http://h/a", first?.name to first?.url)
    }

    @Test
    fun `no group and an empty group are one No category`() = runTest {
        catalog.replace(cat("p1", listOf(film("1", "A", group = null), film("2", "B", group = ""), film("3", "C"))))
        assertEquals(listOf(CategoryCount("", 2, 0), CategoryCount("Action", 1, 2)), catalog.categories("p1", CatalogType.FILM))
        assertEquals(listOf("1", "2"), catalog.page("p1", CatalogType.FILM, "", "", 0, 10).map { it.id })
    }

    @Test
    fun `a catalog keeps when and where it loaded and its guide link`() = runTest {
        catalog.replace(cat("p1", listOf(film("1", "A")), guideUrl = "http://h/epg.xml"))
        assertEquals(CatalogInfoRow("p1", 42, "xtream", "http://h/epg.xml"), catalog.info("p1"))
        catalog.deleteProvider("p1")
        assertNull(catalog.info("p1"))
    }

    @Test
    fun `a replace that fails part way keeps the previous catalog whole`() = runTest {
        catalog.replace(cat("p1", listOf(film("1", "Old", url = "http://h/old"))))
        // The addresses are written after the items; a list that fails on its second read stops the
        // replace between the two.
        val failing = object : AbstractList<CatalogItem>() {
            private var reads = 0
            private val items = listOf(film("1", "New", url = "http://h/new"))
            override val size get() = items.size
            override fun get(index: Int) = items[index]
            override fun iterator(): Iterator<CatalogItem> { check(++reads < 2) { "read twice" }; return items.iterator() }
        }
        assertFailsWith<IllegalStateException> { catalog.replace(cat("p1", failing)) }

        val item = catalog.item("p1", CatalogType.FILM, "1")
        assertEquals("Old" to "http://h/old", item?.name to item?.url)
    }

    @Test
    fun `episodes are kept per series in the order given with repeated ids`() = runTest {
        val eps = listOf(Episode("e2", 1, 2, "Two", "mkv", 40), Episode("e1", 1, 1, "One"), Episode("e3", 2, 1), Episode("e1", 2, 2, "Again"))
        catalog.putEpisodes("p1", "s1", eps)
        assertEquals(eps, catalog.episodes("p1", "s1"))
        catalog.putEpisodes("p1", "s1", eps.take(1))
        assertEquals(listOf("e2"), catalog.episodes("p1", "s1").map { it.id })
    }

    private fun p(start: Long, stop: Long, title: String = "P$start") = Programme(start, stop, title, desc = "d", category = "c", episode = "S1 E2")

    @Test
    fun `now and next agree with NowNext at the edges`() = runTest {
        val list = listOf(p(0, 100), p(100, 200), p(250, 300), p(280, 400))
        guide.replaceSource("free", listOf(GuideChannel("free|a", "a", listOf("A", "A HD"), "free", "http://i/a.png")), mapOf("free|a" to list))

        for (at in listOf(-5L, 0L, 50L, 99L, 100L, 199L, 200L, 225L, 250L, 285L, 300L, 399L, 400L, 500L)) {
            val expected = NowNext.of(list, at, source = null)
            assertEquals(expected.now, guide.now("free|a", at), "now at $at")
            assertEquals(expected.next, guide.next("free|a", at), "next at $at")
        }
        assertNull(guide.now("free|b", 50))
    }

    @Test
    fun `programmes starting together both stay and tie as in NowNext`() = runTest {
        val list = listOf(p(0, 100, "Long"), p(0, 50, "Short"), p(100, 150, "After"))
        guide.replaceSource("free", listOf(GuideChannel("free|a", "a", listOf("A"), "free")), mapOf("free|a" to list))
        for (at in listOf(-1L, 0L, 25L, 50L, 75L, 100L)) {
            val expected = NowNext.of(list, at, source = null)
            assertEquals(expected.now, guide.now("free|a", at), "now at $at")
            assertEquals(expected.next, guide.next("free|a", at), "next at $at")
        }
    }

    @Test
    fun `the grid reads every programme overlapping its window for several channels`() = runTest {
        guide.replaceSource(
            "free", listOf(GuideChannel("free|a", "a", listOf("A"), "free"), GuideChannel("free|b", "b", listOf("B"), "free")),
            mapOf(
                "free|a" to listOf(p(0, 100, "Ends at from"), p(100, 200, "Inside"), p(150, 300, "Over the end"), p(300, 400, "Starts at to")),
                "free|b" to listOf(p(50, 400, "Long"), p(120, 130, "Tie 1"), p(120, 130, "Tie 2")),
                "free|c" to listOf(p(100, 200, "Not asked for")),
            ),
        )
        // A guide being read under its staging key is never shown.
        guide.addProgrammes("~free|a", listOf(p(100, 200, "Staged")))

        val got = guide.programmesIn(listOf("free|a", "free|b", "free|none"), from = 100, to = 300)
        assertEquals(listOf("Inside", "Over the end"), got["free|a"]?.map { it.title })
        // Start order, and programmes starting together in the order they were written.
        assertEquals(listOf("Long", "Tie 1", "Tie 2"), got["free|b"]?.map { it.title })
        assertNull(got["free|none"])
        assertNull(got["free|c"])
        assertEquals(p(100, 200, "Inside"), got["free|a"]?.first())
    }

    @Test
    fun `a guide still being read is not shown even asked for by its staged key`() = runTest {
        guide.addProgrammes("~free|a", listOf(p(100, 200, "Staged")))
        assertEquals(emptyMap(), guide.programmesIn(listOf("~free|a"), from = 100, to = 300))
    }

    @Test
    fun `the grid's read takes more channels than SQLite takes in one query`() = runTest {
        val keys = (0 until 1200).map { "free|c$it" }
        guide.replaceSource("free", keys.map { GuideChannel(it, it.substringAfter('|'), listOf(it), "free") }, keys.associateWith { listOf(p(0, 100, it)) })
        val got = guide.programmesIn(keys, from = 0, to = 100)
        assertEquals(1200, got.size)
        assertEquals("free|c1199", got["free|c1199"]?.single()?.title)
    }

    @Test
    fun `a guide source is replaced whole and old programmes are pruned`() = runTest {
        guide.replaceSource("free", listOf(GuideChannel("free|a", "a", listOf("A"), "free")), mapOf("free|a" to listOf(p(0, 100), p(100, 200))))
        guide.replaceSource("xt", listOf(GuideChannel("xt|1", "1", listOf("One"), "xt")), mapOf("xt|1" to listOf(p(0, 100))))
        assertEquals(3, guide.programmeCount())

        guide.replaceSource("free", listOf(GuideChannel("free|b", "b", listOf("B"), "free")), mapOf("free|b" to listOf(p(0, 50))))
        assertNull(guide.now("free|a", 50))
        assertEquals("P0", guide.now("free|b", 10)?.title)
        assertEquals(listOf("free|b", "xt|1"), guide.channels().map { it.key }.sorted())
        assertEquals(GuideChannel("free|b", "b", listOf("B"), "free"), guide.channels().first { it.key == "free|b" })

        guide.prune(before = 60)
        assertNull(guide.now("free|b", 10))
        assertEquals("P0", guide.now("xt|1", 10)?.title)
        assertEquals(1, guide.programmeCount())
    }

    @Test
    fun `a refresh that keeps a kind replaces the others and leaves its rows as they were`() = runTest {
        val live = CatalogItem(id = "1", name = "News 24", type = CatalogType.LIVE, group = "News", url = "http://h/live/1.ts")
        val show = CatalogItem(id = "9", name = "Old show", type = CatalogType.SERIES, group = "Drama")
        catalog.replace(cat("p1", listOf(live, film("1", "Zorro", group = "Adults 18+"), film("2", "Heidi", group = "Family"), show)))

        val fresh = live.copy(name = "News 24 HD")
        catalog.replace(cat("p1", listOf(fresh)).copy(keep = setOf(CatalogType.FILM)))

        assertEquals(listOf("Zorro", "Heidi"), catalog.page("p1", CatalogType.FILM, null, "", 0, 10).map { it.name })
        assertEquals("Adults 18+", catalog.item("p1", CatalogType.FILM, "1")?.group, "the last good names stay")
        assertEquals("http://h/1.mp4", catalog.item("p1", CatalogType.FILM, "1")?.url, "with their addresses")
        assertEquals("News 24 HD", catalog.item("p1", CatalogType.LIVE, "1")?.name)
        assertNull(catalog.item("p1", CatalogType.SERIES, "9"), "series not kept were replaced (by none)")
    }
}
