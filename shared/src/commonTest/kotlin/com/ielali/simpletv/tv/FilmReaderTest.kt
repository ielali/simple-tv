package com.ielali.simpletv.tv

import com.ielali.simpletv.data.Catalog
import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.CategoryChoices
import com.ielali.simpletv.data.FilmMeta
import com.ielali.simpletv.data.Provider
import com.ielali.simpletv.data.ProviderKind
import com.ielali.simpletv.data.XtreamApi
import com.ielali.simpletv.data.db.CatalogStore
import com.ielali.simpletv.data.db.inMemoryTellyDatabase
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A film's details and address read from the cache database (M5 slice 2), hidden categories and adult titles left out. */
class FilmReaderTest {

    private val db = inMemoryTellyDatabase()
    private val store = CatalogStore(db.catalog())

    @AfterTest
    fun close() = db.close()

    private var revealed = false
    private var hideAdult = true
    private var country = "AU"
    private val meta = HashMap<String, FilmMeta>()
    private var fetched: FilmMeta? = null
    private var fetches = 0
    private var providers = listOf(
        Provider("p1", "Harbour", ProviderKind.XTREAM, "http://harbour.example:8080", "user name", "p@ss/word"),
        Provider("p2", "Coast", ProviderKind.M3U, "http://coast.example/list.m3u", "viewer", "secret"),
    )
    private val reader = FilmReader(
        store, { id -> providers.firstOrNull { it.id == id } }, { CategoryChoices() }, { revealed }, { hideAdult }, { country },
        cached = { _, type, id -> meta[FilmMeta.key(type, id)] },
        details = { _, _, _ -> fetches++; fetched },
    )

    private val harbour = Catalog(
        "p1", 1, "xtream",
        listOf(
            CatalogItem(
                id = "f1", name = "The Lantern Road (2019)", type = CatalogType.FILM, group = "Drama", logo = "http://img/f1.jpg",
                year = "2019", minutes = 104, ext = "mkv", score = 6.1, headers = mapOf("User-Agent" to "Harbour/1"),
            ),
            CatalogItem(id = "f2", name = "Behind Doors", type = CatalogType.FILM, group = "Adults 18+", ext = "mp4"),
            CatalogItem(id = "f3", name = "Salt and Smoke", type = CatalogType.FILM, group = "Drama"),
            CatalogItem(id = "c1", name = "Harbour News", type = CatalogType.LIVE, group = "News", url = "http://harbour.example/live/1.ts"),
        ),
    )
    private val coast = Catalog(
        "p2", 1, "m3u",
        listOf(
            CatalogItem(id = "m1", name = "Low Tide", type = CatalogType.FILM, group = "Films", url = "http://coast.example/films/1.mp4"),
            CatalogItem(id = "m2", name = "A clip", type = CatalogType.FILM, group = "Films", url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"),
            CatalogItem(id = "m3", name = "No address", type = CatalogType.FILM, group = "Films"),
        ),
    )

    private suspend fun load() { db.catalog().replace(harbour); db.catalog().replace(coast) }

    private fun film(id: String, provider: String = "p1") = LibraryItem("item:$provider:f:$id", CatalogType.FILM, provider, id, id)

    @Test fun `a film is shown and one in a hidden category is not until the PIN shows them`() = runTest {
        load()
        assertTrue(reader.shown(film("f1")))
        assertFalse(reader.shown(film("f2")))
        assertNull(reader.held(film("f2")))
        assertNull(reader.source(film("f2")))
        revealed = true
        assertTrue(reader.shown(film("f2")))
        assertNotNull(reader.source(film("f2")))
    }

    @Test fun `a film that left the catalog or whose subscription has gone is not shown`() = runTest {
        load()
        assertFalse(reader.shown(film("f9")))
        assertNull(reader.source(film("f9")))
        // A live channel is no film, whatever its id.
        assertFalse(reader.shown(film("c1")))
        assertNull(reader.source(film("c1")))
        providers = providers.drop(1)
        assertFalse(reader.shown(film("f1")))
        assertNull(reader.source(film("f1")))
    }

    @Test fun `nothing is asked about a film that is not shown`() = runTest {
        load()
        fetched = FilmMeta("f2", CatalogType.FILM, plot = "Not for the TV.")
        assertNull(reader.fetch(film("f2")))
        assertEquals(0, fetches)
    }

    @Test fun `what the TV holds is the catalogs facts with the details it kept`() = runTest {
        load()
        // Nothing kept yet: the catalog's own facts, which a search result does not carry.
        val plain = assertNotNull(reader.held(film("f1")))
        assertEquals(2019, plain.year)
        assertEquals(104, plain.minutes)
        assertEquals(6.1, plain.score)
        assertEquals("http://img/f1.jpg", plain.poster)
        assertNull(plain.plot)
        assertFalse(plain.adult)
        meta["f:f1"] = FilmMeta(
            "f1", CatalogType.FILM, poster = "http://tmdb/p.jpg", backdrop = "http://tmdb/b.jpg", plot = " A courier &amp; a lantern. ",
            cast = listOf("A", "B"), director = "D", genres = listOf("Drama", "Road"), year = "2020", score = 7.4, minutes = 112,
        )
        val kept = assertNotNull(reader.held(film("f1")))
        assertEquals("A courier & a lantern.", kept.plot)
        assertEquals(listOf("Drama", "Road"), kept.genres)
        assertEquals(listOf("A", "B"), kept.cast)
        assertEquals("D", kept.director)
        assertEquals("http://tmdb/b.jpg", kept.backdrop)
        // The catalog's own facts win, as they do on the poster's row.
        assertEquals(2019, kept.year)
        assertEquals(104, kept.minutes)
        assertEquals(6.1, kept.score)
        assertEquals("http://img/f1.jpg", kept.poster)
        assertEquals(0, fetches)
    }

    @Test fun `a film the catalog knows little about takes its facts from its details`() = runTest {
        load()
        meta["f:f3"] = FilmMeta("f3", CatalogType.FILM, poster = "http://tmdb/p3.jpg", year = "2011", score = 5.5, minutes = 95)
        val info = assertNotNull(reader.held(film("f3")))
        assertEquals(2011, info.year)
        assertEquals(95, info.minutes)
        assertEquals(5.5, info.score)
        assertEquals("http://tmdb/p3.jpg", info.poster)
    }

    @Test fun `the rating is the household countrys official one or else the providers label`() = runTest {
        load()
        meta["f:f1"] = FilmMeta("f1", CatalogType.FILM, certs = mapOf("AU" to "M", "US" to "PG-13"), providerRating = "16+")
        assertEquals("M", reader.held(film("f1"))?.rating)
        country = "US"
        assertEquals("PG-13", reader.held(film("f1"))?.rating)
        country = "FR"
        assertEquals("16+", reader.held(film("f1"))?.rating)
        meta["f:f1"] = FilmMeta("f1", CatalogType.FILM, providerRating = " ")
        assertNull(reader.held(film("f1"))?.rating)
    }

    @Test fun `the details are asked for once per call and mapped the same way`() = runTest {
        load()
        fetched = FilmMeta("f1", CatalogType.FILM, plot = "Fetched.", adult = true)
        val info = assertNotNull(reader.fetch(film("f1")))
        assertEquals("Fetched.", info.plot)
        assertTrue(info.adult)
        assertEquals(2019, info.year)
        assertEquals(1, fetches)
        // None to be had: null, and what is on screen stays.
        fetched = null
        assertNull(reader.fetch(film("f1")))
    }

    @Test fun `adult titles are locked while they are never played and hidden categories are not shown`() = runTest {
        assertTrue(reader.adultLocked())
        revealed = true
        assertFalse(reader.adultLocked())
        revealed = false
        hideAdult = false
        assertFalse(reader.adultLocked())
    }

    @Test fun `an Xtream films address is built from the subscription when it is asked for`() = runTest {
        load()
        val source = assertNotNull(reader.source(film("f1")))
        assertEquals(XtreamApi.movieUrl("http://harbour.example:8080", "user name", "p@ss/word", "f1", "mkv"), source.url)
        // The name the provider accepted goes with the request.
        assertEquals(mapOf("User-Agent" to "Harbour/1"), source.headers)
        // No extension given: the provider's usual one.
        assertTrue(assertNotNull(reader.source(film("f3"))).url.endsWith("/f3.mp4"))
    }

    @Test fun `a playlist films own address is used with the subscriptions sign-in`() = runTest {
        load()
        val source = assertNotNull(reader.source(film("m1", "p2")))
        assertEquals("http://coast.example/films/1.mp4", source.url)
        assertTrue(source.headers.getValue("Authorization").startsWith("Basic "))
        // A playlist entry with no address has nothing to play.
        assertNull(reader.source(film("m3", "p2")))
    }

    @Test fun `a YouTube link in a playlist is never played as a film`() = runTest {
        load()
        assertTrue(reader.shown(film("m2", "p2")))
        assertNull(reader.source(film("m2", "p2")))
    }

    @Test fun `a title the TV knows is adult has no address while such titles are locked`() = runTest {
        load()
        meta["f:f1"] = FilmMeta("f1", CatalogType.FILM, adult = true)
        assertNull(reader.source(film("f1")))
        revealed = true
        assertNotNull(reader.source(film("f1")))
        revealed = false
        hideAdult = false
        assertNotNull(reader.source(film("f1")))
    }

    @Test fun `a source does not print its address or its headers`() = runTest {
        load()
        val text = assertNotNull(reader.source(film("m1", "p2"))).toString()
        assertFalse("coast" in text)
        assertFalse("Basic" in text)
    }
}
