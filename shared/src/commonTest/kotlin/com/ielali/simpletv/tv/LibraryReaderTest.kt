package com.ielali.simpletv.tv

import com.ielali.simpletv.data.Catalog
import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.CategoryChoices
import com.ielali.simpletv.data.CategoryVisibility
import com.ielali.simpletv.data.FilmMeta
import com.ielali.simpletv.data.WatchFile
import com.ielali.simpletv.data.WatchProgress
import com.ielali.simpletv.data.db.CatalogStore
import com.ielali.simpletv.data.db.inMemoryTellyDatabase
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Films' and Series' rows read from the cache database (M5 slice 1), with hidden categories left out (F4). */
class LibraryReaderTest {

    private val db = inMemoryTellyDatabase()
    private val store = CatalogStore(db.catalog())

    @AfterTest
    fun close() = db.close()

    private var choices = CategoryChoices()
    private var revealed = false
    private var subscriptions = listOf("p1" to "Harbour", "p2" to "Coast")
    private val meta = HashMap<String, FilmMeta>()
    private var watch = WatchFile()
    private var adultLocked = false
    private val reader = LibraryReader(store, { subscriptions }, { choices }, { revealed }, { _, type, id -> meta[FilmMeta.key(type, id)] }, { watch }, { adultLocked })

    private val day = 86_400_000L

    /** Twelve films: Drama (5), Adults 18+ (3, the newest), no category (2), Comedy (2); the first two of Drama have no date. */
    private val films = listOf(
        "Drama", "Drama", "Drama", "Adults 18+", "Drama", null, "Comedy", "Adults 18+", "", "Drama", "Comedy", "Adults 18+",
    ).mapIndexed { i, group ->
        CatalogItem(
            id = "f$i", name = "Film $i", type = CatalogType.FILM, group = group, logo = "http://img/f$i.jpg",
            added = if (i < 2) null else (if (group == "Adults 18+") 900 else 100 + i) * day, url = "http://h/f$i.mp4",
        )
    }
    private val series = (0 until 3).map { CatalogItem(id = "s$it", name = "Series $it", type = CatalogType.SERIES, group = "Shows") }
    private val catalog = Catalog("p1", 1, "xtream", films + series)

    private val harbour = LibrarySource("p1", "Harbour", 0)

    private suspend fun load() = db.catalog().replace(catalog)

    private fun shown(group: String?) = group != "Adults 18+"

    @Test fun `rows are added recently then each category in the providers order`() = runTest {
        load()
        val rows = reader.rows(harbour, CatalogType.FILM)
        assertEquals(
            listOf(LibraryRowKind.RECENT to "", LibraryRowKind.CATEGORY to "Drama", LibraryRowKind.CATEGORY to "", LibraryRowKind.CATEGORY to "Comedy"),
            rows.rows.map { it.kind to it.id },
        )
        // Seven shown films carry a date; Drama holds five, "No category" two.
        assertEquals(listOf(7, 5, 2, 2), rows.rows.map { it.count })
    }

    @Test fun `hidden categories are left out of the rows the counts and added recently`() = runTest {
        load()
        val source = reader.sources(CatalogType.FILM).first()
        assertEquals(9, source.count)
        assertTrue(source.hidden)
        val rows = reader.rows(source, CatalogType.FILM)
        assertTrue(rows.hidden)
        assertFalse(rows.rows.any { it.id == "Adults 18+" })
        // The hidden films are the newest, and still none of them is "added recently".
        val recent = reader.page(source, CatalogType.FILM, rows.rows.first(), 0, 50)
        val expected = films.filter { it.added != null && shown(it.group) }.sortedByDescending { it.added }.map { it.id }
        assertEquals(expected, recent.items.map { it.itemId })
        assertEquals(expected.size, recent.total)
    }

    @Test fun `a category the page hides goes too and one it shows comes back`() = runTest {
        load()
        choices = CategoryVisibility.choose(choices, "p1", CatalogType.FILM, listOf("Comedy"), shown = false)
        choices = CategoryVisibility.choose(choices, "p1", CatalogType.FILM, listOf("Adults 18+"), shown = true)
        val rows = reader.rows(harbour, CatalogType.FILM)
        assertEquals(listOf("", "Drama", "Adults 18+", ""), rows.rows.map { it.id })
        assertTrue(rows.hidden)
        val recent = reader.page(harbour, CatalogType.FILM, rows.rows.first(), 0, 50).items.map { it.itemId }
        // The category shown again leads "added recently"; the one hidden has left it.
        assertEquals(setOf("f3", "f7", "f11"), recent.take(3).toSet())
        assertFalse(recent.any { it == "f6" || it == "f10" })
    }

    @Test fun `the PIN shows every category`() = runTest {
        load()
        revealed = true
        val source = reader.sources(CatalogType.FILM).first()
        assertEquals(12, source.count)
        assertFalse(source.hidden)
        val rows = reader.rows(source, CatalogType.FILM)
        assertFalse(rows.hidden)
        assertEquals(listOf("", "Drama", "Adults 18+", "", "Comedy"), rows.rows.map { it.id })
        assertEquals(10, rows.rows.first().count)
        assertEquals(setOf("f3", "f7", "f11"), reader.page(source, CatalogType.FILM, rows.rows.first(), 0, 3).items.map { it.itemId }.toSet())
    }

    @Test fun `a hidden category is not read even when asked for by name`() = runTest {
        load()
        val adults = LibraryRow(LibraryRowKind.CATEGORY, "Adults 18+", 3)
        val refused = reader.page(harbour, CatalogType.FILM, adults, 0, 50)
        assertEquals(0, refused.total)
        assertEquals(emptyList(), refused.items)
        revealed = true
        assertEquals(listOf("f3", "f7", "f11"), reader.page(harbour, CatalogType.FILM, adults, 0, 50).items.map { it.itemId })
    }

    @Test fun `a category pages in the providers order and says how many it holds`() = runTest {
        load()
        val drama = LibraryRow(LibraryRowKind.CATEGORY, "Drama", 5)
        val page = reader.page(harbour, CatalogType.FILM, drama, 1, 3)
        assertEquals(5, page.total)
        assertEquals(1, page.offset)
        assertEquals(listOf("f1", "f2", "f4"), page.items.map { it.itemId })
        // No category: films with no group and with an empty one.
        assertEquals(listOf("f5", "f8"), reader.page(harbour, CatalogType.FILM, LibraryRow(LibraryRowKind.CATEGORY, "", 2), 0, 50).items.map { it.itemId })
        // Added recently pages too.
        val recent = LibraryRow(LibraryRowKind.RECENT, "", 7)
        assertEquals(listOf("f10", "f9"), reader.page(harbour, CatalogType.FILM, recent, 0, 2).items.map { it.itemId })
        assertEquals(listOf("f8", "f6"), reader.page(harbour, CatalogType.FILM, recent, 2, 2).items.map { it.itemId })
    }

    @Test fun `a films length comes from its details when the list has none`() = runTest {
        load()
        meta[FilmMeta.key(CatalogType.FILM, "f0")] = FilmMeta("f0", CatalogType.FILM, minutes = 112)
        val drama = reader.page(harbour, CatalogType.FILM, LibraryRow(LibraryRowKind.CATEGORY, "Drama", 5), 0, 50).items
        assertEquals(112, drama.first().minutes)
        assertNull(drama[1].minutes)
    }

    @Test fun `a category hidden while added recently is read is still left out`() = runTest {
        load()
        // The page's choice lands between the look at what is hidden and the read of the titles.
        var asked = 0
        val hiding = CategoryVisibility.choose(CategoryChoices(), "p1", CatalogType.FILM, listOf("Drama"), shown = false)
        val racing = LibraryReader(store, { subscriptions }, { if (asked++ == 0) CategoryChoices() else hiding }, { false })
        val recent = racing.page(harbour, CatalogType.FILM, LibraryRow(LibraryRowKind.RECENT, "", 7), 0, 50)
        val drama = films.filter { it.group == "Drama" }.map { it.id }.toSet()
        assertTrue(recent.items.isNotEmpty())
        assertFalse(recent.items.any { it.itemId in drama })
        assertEquals(recent.items.size, recent.total)
    }

    @Test fun `series are rows of their own and have no added recently without dates`() = runTest {
        load()
        val rows = reader.rows(harbour, CatalogType.SERIES)
        assertEquals(listOf(LibraryRowKind.CATEGORY to "Shows"), rows.rows.map { it.kind to it.id })
        assertFalse(rows.hidden)
        val page = reader.page(harbour, CatalogType.SERIES, rows.rows.first(), 0, 50)
        assertEquals(listOf("s0", "s1", "s2"), page.items.map { it.itemId })
        assertTrue(page.items.all { it.type == CatalogType.SERIES })
    }

    @Test fun `every subscription is listed and one whose catalog has not come is not loaded`() = runTest {
        load()
        val sources = reader.sources(CatalogType.FILM)
        assertEquals(listOf("p1" to "Harbour", "p2" to "Coast"), sources.map { it.id to it.name })
        assertEquals(listOf(true, false), sources.map { it.loaded })
        assertEquals(0, sources[1].count)
        assertEquals(3, reader.sources(CatalogType.SERIES).first().count)
        subscriptions = emptyList()
        assertEquals(emptyList(), reader.sources(CatalogType.FILM))
    }

    @Test fun `a title shows without its tags and with what the TV already holds about it`() = runTest {
        db.catalog().replace(
            Catalog(
                "p1", 1, "xtream",
                listOf(
                    CatalogItem("a", "EN | Heat 4K", CatalogType.FILM, group = "Drama", year = "1995", minutes = 170, score = 8.3, logo = "http://img/heat.jpg"),
                    CatalogItem("b", "Ronin (1998)", CatalogType.FILM, group = "Drama", logo = " ", minutes = 0),
                ),
            ),
        )
        meta[FilmMeta.key(CatalogType.FILM, "b")] =
            FilmMeta("b", CatalogType.FILM, poster = "http://img/ronin.jpg", backdrop = "http://img/ronin-wide.jpg", genres = listOf("Thriller"), score = 7.2)
        val (heat, ronin) = reader.page(harbour, CatalogType.FILM, LibraryRow(LibraryRowKind.CATEGORY, "Drama", 2), 0, 50).items
        assertEquals("Heat", heat.name)
        assertEquals(1995, heat.year)
        assertEquals(170, heat.minutes)
        assertEquals(8.3, heat.score)
        assertEquals("http://img/heat.jpg", heat.poster)
        assertEquals(emptyList(), heat.genres)
        assertNull(heat.backdrop)
        // Nothing from the provider: the poster, picture and genre the TV fetched before, the year from the name.
        assertEquals("http://img/ronin.jpg", ronin.poster)
        assertEquals("http://img/ronin-wide.jpg", ronin.backdrop)
        assertEquals(listOf("Thriller"), ronin.genres)
        assertEquals(1998, ronin.year)
        assertNull(ronin.minutes)
        assertEquals(7.2, ronin.score)
        assertTrue(heat.key != ronin.key)
        assertEquals("p1", ronin.providerId)
    }

    @Test fun `a film and a series with one id have keys of their own`() = runTest {
        db.catalog().replace(
            Catalog("p1", 1, "xtream", listOf(CatalogItem("7", "Film", CatalogType.FILM, group = "G"), CatalogItem("7", "Series", CatalogType.SERIES, group = "G"))),
        )
        val row = LibraryRow(LibraryRowKind.CATEGORY, "G", 1)
        val film = reader.page(harbour, CatalogType.FILM, row, 0, 50).items.single()
        val show = reader.page(harbour, CatalogType.SERIES, row, 0, 50).items.single()
        assertTrue(film.key != show.key)
    }

    // Continue watching (slice 3): every subscription's places, newest first, hidden ones left out (F4).

    private fun stopped(provider: String, id: String, at: Long, now: Long, length: Long = 6_000_000) {
        watch = WatchProgress.record(watch, provider, CatalogType.FILM, id, at, length, now)
    }

    @Test fun `continue watching comes first with the places newest first`() = runTest {
        load()
        stopped("p1", "f2", 600_000, now = 1)
        stopped("p1", "f6", 1_200_000, now = 2)
        val rows = reader.rows(harbour, CatalogType.FILM)
        assertEquals(LibraryRowKind.CONTINUE to 2, rows.rows.first().let { it.kind to it.count })
        val page = reader.page(harbour, CatalogType.FILM, rows.rows.first(), 0, 50)
        assertEquals(listOf("f6", "f2"), page.items.map { it.itemId })
        assertEquals(1_200_000L, page.items.first().resumeMs)
        assertEquals(20, page.items.first().percent)
        assertEquals(2, page.total)
    }

    @Test fun `continue watching leaves out what may not be shown or is gone`() = runTest {
        load()
        stopped("p1", "f2", 600_000, now = 1)
        // Adults 18+, hidden by name.
        stopped("p1", "f3", 600_000, now = 2)
        // Gone from the catalog, and from a subscription no longer on the TV.
        stopped("p1", "gone", 600_000, now = 3)
        stopped("p9", "f2", 600_000, now = 4)
        // Watched to the end.
        stopped("p1", "f4", 6_000_000, now = 5)
        val rows = reader.rows(harbour, CatalogType.FILM)
        val row = rows.rows.first()
        assertEquals(LibraryRowKind.CONTINUE, row.kind)
        assertEquals(listOf("f2"), reader.page(harbour, CatalogType.FILM, row, 0, 50).items.map { it.itemId })
        revealed = true
        assertEquals(listOf("f3", "f2"), reader.page(harbour, CatalogType.FILM, reader.rows(harbour, CatalogType.FILM).rows.first(), 0, 50).items.map { it.itemId })
    }

    @Test fun `with no place there is no continue watching row`() = runTest {
        load()
        stopped("p1", "f3", 600_000, now = 1)
        assertEquals(LibraryRowKind.RECENT, reader.rows(harbour, CatalogType.FILM).rows.first().kind)
        assertFalse(reader.rows(harbour, CatalogType.SERIES).rows.any { it.kind == LibraryRowKind.CONTINUE })
    }

    @Test fun `continue watching covers every subscription`() = runTest {
        load()
        db.catalog().replace(Catalog("p2", 1, "xtream", listOf(CatalogItem(id = "c1", name = "Coast film", type = CatalogType.FILM, group = "Drama"))))
        stopped("p1", "f2", 600_000, now = 1)
        stopped("p2", "c1", 600_000, now = 2)
        val row = reader.rows(harbour, CatalogType.FILM).rows.first()
        val items = reader.page(harbour, CatalogType.FILM, row, 0, 50).items
        assertEquals(listOf("p2" to "c1", "p1" to "f2"), items.map { it.providerId to it.itemId })
        assertEquals("item:p2:f:c1", items.first().key)
    }

    @Test fun `a poster in any row carries its place`() = runTest {
        load()
        stopped("p1", "f2", 3_000_000, now = 1)
        val drama = reader.rows(harbour, CatalogType.FILM).rows.first { it.id == "Drama" }
        val f2 = reader.page(harbour, CatalogType.FILM, drama, 0, 50).items.first { it.itemId == "f2" }
        assertEquals(50, f2.percent)
        assertEquals(3_000_000L, f2.resumeMs)
        assertNull(reader.page(harbour, CatalogType.FILM, drama, 0, 50).items.first { it.itemId == "f0" }.percent)
    }

    @Test fun `titles left out of continue watching do not take its seats`() = runTest {
        load()
        db.catalog().replace(Catalog("p2", 1, "xtream", (1..25).map { CatalogItem(id = "c$it", name = "Coast $it", type = CatalogType.FILM, group = "Drama") }))
        for (i in 1..25) stopped("p2", "c$i", 600_000, now = i.toLong())
        // The newest places: hidden, gone, of a subscription no longer on the TV.
        stopped("p1", "f3", 600_000, now = 30)
        stopped("p1", "f7", 600_000, now = 31)
        stopped("p1", "gone", 600_000, now = 32)
        stopped("p9", "c1", 600_000, now = 33)
        val row = reader.rows(harbour, CatalogType.FILM).rows.first()
        assertEquals(LibraryRowKind.CONTINUE to WatchProgress.ROW, row.kind to row.count)
        val items = reader.page(harbour, CatalogType.FILM, row, 0, 50).items
        assertEquals((25 downTo 6).map { "c$it" }, items.map { it.itemId })
    }

    @Test fun `a title locked as adult shows no place`() = runTest {
        load()
        meta[FilmMeta.key(CatalogType.FILM, "f2")] = FilmMeta("f2", CatalogType.FILM, adult = true)
        stopped("p1", "f5", 600_000, now = 1)
        stopped("p1", "f2", 600_000, now = 2)
        adultLocked = true
        val rows = reader.rows(harbour, CatalogType.FILM)
        assertEquals(listOf("f5"), reader.page(harbour, CatalogType.FILM, rows.rows.first(), 0, 50).items.map { it.itemId })
        val drama = rows.rows.first { it.id == "Drama" }
        val f2 = reader.page(harbour, CatalogType.FILM, drama, 0, 50).items.first { it.itemId == "f2" }
        assertNull(f2.percent)
        assertNull(f2.resumeMs)
        adultLocked = false
        assertEquals(listOf("f2", "f5"), reader.page(harbour, CatalogType.FILM, reader.rows(harbour, CatalogType.FILM).rows.first(), 0, 50).items.map { it.itemId })
    }

    @Test fun `continue watching reads past many places it may not show`() = runTest {
        load()
        db.catalog().replace(Catalog("p2", 1, "xtream", (1..25).map { CatalogItem(id = "c$it", name = "Coast $it", type = CatalogType.FILM, group = "Drama") }))
        for (i in 1..25) stopped("p2", "c$i", 600_000, now = i.toLong())
        // Newer than all of them: 90 places gone from the catalogs, in both subscriptions.
        for (i in 1..90) stopped(if (i % 2 == 0) "p1" else "p2", "gone$i", 600_000, now = 100L + i)
        val row = reader.rows(harbour, CatalogType.FILM).rows.first()
        assertEquals(LibraryRowKind.CONTINUE to WatchProgress.ROW, row.kind to row.count)
        assertEquals((25 downTo 6).map { "c$it" }, reader.page(harbour, CatalogType.FILM, row, 0, 50).items.map { it.itemId })
    }

    @Test fun `a series is in continue watching once on the episode it is on`() = runTest {
        load()
        fun ep(series: String, episode: String, at: Long, now: Long) {
            watch = WatchProgress.record(watch, "p1", CatalogType.SERIES, series, at, 3_000_000, now, episode = episode)
        }
        ep("s0", "e1", 600_000, now = 1)
        ep("s1", "x1", 900_000, now = 2)
        ep("s0", "e2", 300_000, now = 3)
        val rows = reader.rows(harbour, CatalogType.SERIES)
        assertEquals(LibraryRowKind.CONTINUE to 2, rows.rows.first().let { it.kind to it.count })
        val page = reader.page(harbour, CatalogType.SERIES, rows.rows.first(), 0, 50)
        assertEquals(listOf("s0", "s1"), page.items.map { it.itemId })
        // The hero's Resume is the episode it is on.
        assertEquals(300_000L, page.items.first().resumeMs)
        assertEquals(10, page.items.first().percent)
        // Films have no row of their own from it.
        assertFalse(reader.rows(harbour, CatalogType.FILM).rows.any { it.kind == LibraryRowKind.CONTINUE })
    }
}
