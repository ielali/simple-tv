package com.ielali.simpletv.data.db

import com.ielali.simpletv.data.Catalog
import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogQuery
import com.ielali.simpletv.data.CatalogSort
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.data.FilmMeta
import com.ielali.simpletv.data.PlaylistMode
import com.ielali.simpletv.data.PlaylistQueue
import com.ielali.simpletv.data.PlaylistSpec
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The database answers exactly as CatalogQuery and PlaylistQueue do over the whole catalog in memory. */
class CatalogStoreParityTest {

    private val db = inMemoryTellyDatabase()
    private val store = CatalogStore(db.catalog())

    @AfterTest
    fun close() = db.close()

    private val films = listOf(
        "The Matrix" to "Action", "THE MATRIX Reloaded" to "Action", "الرسالة" to "دراما", "عمر المختار" to "دراما",
        "AR | Al Risala" to "AR | Films", "Zorro (1998)" to null, "Amélie" to "", "Ünïcode Story" to "Drama",
        "matrix" to "Sci-Fi", "Heat 1995" to "Action", "Old Film" to null, "Sci Fi Night" to "Sci-Fi",
        "Ad Astra" to "Sci-Fi", "  Spaced  Name " to "Comedy", "Zebra" to "Comedy", "abc" to "abc",
        // Same name but for case, and tied categories that differ only in case.
        "ABC" to "news", "Abc" to "News", "ÉCOLE" to "Comedy", "école" to "Comedy",
    ).mapIndexed { i, (name, group) ->
        CatalogItem(
            id = "f$i", name = name, type = CatalogType.FILM, group = group,
            year = listOf(null, "1999", "2005", "1976", "")[i % 5], score = if (i % 3 == 0) null else i / 2.0,
            added = if (i % 4 == 0) null else 1_700_000_000_000 + i * 1000L, url = "http://h/f$i.mp4",
        )
    } + CatalogItem(id = "f2", name = "Duplicate id", type = CatalogType.FILM, group = "Action", url = "http://h/dup")

    private val live = (0 until 12).map {
        CatalogItem(id = "l$it", name = "Channel $it", type = CatalogType.LIVE, group = listOf("News", "Sport", null)[it % 3], url = "http://h/l$it")
    }

    private val catalog = Catalog("p1", 1, "xtream", films + live + CatalogItem("s1", "Series", CatalogType.SERIES, group = "Drama"))

    private val meta = mapOf(
        "f1" to FilmMeta("f1", CatalogType.FILM, year = "2003", score = 7.0),
        "f4" to FilmMeta("f4", CatalogType.FILM, score = 9.0),
        "f7" to FilmMeta("f7", CatalogType.FILM, year = "1985"),
    )
    private val details: (CatalogItem) -> FilmMeta? = { meta[it.id] }
    private val certOrder: (CatalogItem, FilmMeta?) -> Int? = { item, m -> if (m == null) null else item.id.drop(1).toInt() % 3 }
    private val lineup = listOf(Channel(id = "c1", number = 7, name = "x", url = "", providerId = "p1", sourceId = "l3"),
        Channel(id = "c2", number = 9, name = "y", url = "", providerId = "other", sourceId = "l4"))

    @Test
    fun `live TV reads categories in provider order and pages without addresses`() = runTest {
        db.catalog().replace(catalog)
        assertEquals(listOf("News" to 4, "Sport" to 4, "" to 4), store.liveCategories("p1").map { it.grp to it.count })
        val (total, page) = store.livePage("p1", "News", "", 1, 2)
        assertEquals(4, total)
        assertEquals(listOf("Channel 3", "Channel 6"), page.map { it.name })
        assertEquals(listOf(null, null), page.map { it.url })
        assertEquals(listOf("Channel 9"), store.livePage("p1", "News", "channel 9", 0, 50).second.map { it.name })
        assertEquals(listOf("Channel 2", "Channel 5", "Channel 8", "Channel 11"), store.livePage("p1", "", "", 0, 50).second.map { it.name })
    }

    @Test
    fun `a film category pages in provider order without addresses`() = runTest {
        db.catalog().replace(catalog)
        for (group in listOf("Action", "", "دراما", "Comedy", "Missing")) {
            val all = films.filter { it.group.orEmpty() == group }
            for ((offset, limit) in listOf(0 to 50, 1 to 2, 3 to 50, 99 to 5)) {
                val (total, page) = store.categoryPage("p1", CatalogType.FILM, group, offset, limit)
                assertEquals(all.size, total, group)
                assertEquals(all.drop(offset).take(limit).map { it.id }, page.map { it.id }, "$group from $offset")
                assertTrue(page.all { it.url == null && it.headers.isEmpty() }, group)
            }
        }
        // Series are a list of their own.
        assertEquals(1 to listOf("s1"), store.categoryPage("p1", CatalogType.SERIES, "Drama", 0, 50).let { it.first to it.second.map { i -> i.id } })
        assertEquals(0, store.categoryPage("p1", CatalogType.SERIES, "Action", 0, 50).first)
    }

    @Test
    fun `added recently is the newest first without undated titles or left out categories`() = runTest {
        assertEquals(0, store.recentCount("p1", CatalogType.FILM, emptySet()))
        db.catalog().replace(catalog)
        for (without in listOf(emptySet(), setOf("Action"), setOf("", "Comedy", "دراما"), setOf("Missing"), films.map { it.group.orEmpty() }.toSet())) {
            val expected = films.filter { it.added != null && it.group.orEmpty() !in without }.sortedByDescending { it.added }
            assertEquals(expected.size, store.recentCount("p1", CatalogType.FILM, without), "$without")
            for (limit in listOf(3, 50)) {
                val got = store.recent("p1", CatalogType.FILM, without, limit)
                assertEquals(expected.take(limit).map { it.id }, got.map { it.id }, "$without first $limit")
                assertTrue(got.all { it.url == null }, "$without")
            }
        }
        // A series has no date here: it is not "added recently".
        assertEquals(emptyList(), store.recent("p1", CatalogType.SERIES, emptySet(), 50))
    }

    @Test
    fun `categories match`() = runTest {
        assertNull(store.categories("p1", CatalogType.FILM))
        db.catalog().replace(catalog)
        for (type in CatalogType.entries) assertEquals(CatalogQuery.categories(catalog, type), store.categories("p1", type), "$type")
    }

    @Test
    fun `items match for every category search sort page and year range`() = runTest {
        db.catalog().replace(catalog)
        val categories = listOf(null, "", "Action", "دراما", "AR | Films", "Missing")
        val searches = listOf(null, "", "the", "THE matrix", "رسالة", "ar |", "zzz", "  a  ", "sci fi", "É", "abc\u0001news", "abc")
        val pages = listOf(0 to 5, 3 to 2, 1000 to 10, -5 to 0, 0 to 500)
        val sorts = listOf(null) + CatalogSort.Key.entries
        val years = listOf<Pair<Int?, Int?>>(null to null, 1990 to 2005, null to 1999)
        for (c in categories) for (q in searches) for ((off, lim) in pages) for (s in sorts) for ((from, to) in years) {
            val expected = CatalogQuery.items(catalog, CatalogType.FILM, c, q, off, lim, lineup, "p1", details, "AU", from, to, s, certOrder)
            val actual = store.items("p1", CatalogType.FILM, c, q, off, lim, lineup, details, "AU", from, to, s, certOrder)
            assertEquals(expected, actual, "category=$c q=$q page=$off/$lim sort=$s years=$from-$to")
        }
        for (c in listOf(null, "", "News")) for (q in listOf(null, "channel 1")) for ((off, lim) in pages) {
            assertEquals(
                CatalogQuery.items(catalog, CatalogType.LIVE, c, q, off, lim, lineup, "p1"),
                store.items("p1", CatalogType.LIVE, c, q, off, lim, lineup),
                "live category=$c q=$q page=$off/$lim",
            )
        }
    }

    @Test
    fun `film channels draw the same films`() = runTest {
        assertNull(store.filmsFor(PlaylistSpec(PlaylistMode.FILM, "p1", categories = listOf("Action"))))
        db.catalog().replace(catalog)
        val specs = listOf(
            PlaylistSpec(PlaylistMode.FILM, "p1", categories = listOf("Action")),
            PlaylistSpec(PlaylistMode.FILM, "p1", categories = listOf("", "دراما"), minYear = 1990),
            PlaylistSpec(PlaylistMode.FILM, "p1", categories = emptyList()),
            PlaylistSpec(PlaylistMode.FILM, "p1", titles = listOf("f9", "f2", "nope", "f0")),
            PlaylistSpec(PlaylistMode.FILM, "p1", categories = listOf("Action", "Sci-Fi"), sort = "score"),
            PlaylistSpec(PlaylistMode.FILM, "p1", categories = listOf("Comedy"), shuffle = true, seed = 4),
        )
        for (spec in specs) {
            assertEquals(PlaylistQueue.candidates(catalog, spec), PlaylistQueue.candidates(store.filmsFor(spec), spec), "$spec")
            assertEquals(
                PlaylistQueue.films(catalog, spec, details, certOrder),
                PlaylistQueue.films(store.filmsFor(spec), spec, details, certOrder),
                "$spec",
            )
        }
    }

    @Test
    fun `adding live channels by id or category picks the same channels`() = runTest {
        db.catalog().replace(catalog)
        for ((ids, groups) in listOf(setOf("l1", "l5") to setOf("News"), emptySet<String>() to setOf(""), setOf("l11") to emptySet(), emptySet<String>() to emptySet())) {
            assertEquals(catalog.of(CatalogType.LIVE).filter { it.id in ids || it.group.orEmpty() in groups }, store.live("p1", ids, groups), "$ids $groups")
        }
        assertEquals(catalog.of(CatalogType.LIVE).map { it.id }.toSet(), store.liveIds("p1"))
        assertNull(store.liveIds("p2"))
        assertEquals(catalog.items.first { it.type == CatalogType.FILM && it.id == "f2" }, store.item("p1", CatalogType.FILM, "f2"))
    }
}
