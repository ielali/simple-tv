package com.ielali.simpletv.tv

import com.ielali.simpletv.data.Catalog
import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogStatus
import com.ielali.simpletv.data.RefreshFailure
import com.ielali.simpletv.data.RefreshRun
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
    /** The provider's own details, in before TMDB's. */
    private var part: FilmMeta? = null
    private var fetches = 0
    private var providers = listOf(
        Provider("p1", "Harbour", ProviderKind.XTREAM, "http://harbour.example:8080", "user name", "p@ss/word"),
        Provider("p2", "Coast", ProviderKind.M3U, "http://coast.example/list.m3u", "viewer", "secret"),
    )
    /** Subscriptions their provider has ended (M7b), as their refresh status says. */
    private var endedSubs = emptySet<String>()
    private val endedStatus = CatalogStatus().record(
        RefreshRun(5_000_000, ok = false), null, XtreamApi.Account(true, "Expired", 1_000L, null, null, emptyList()), failure = RefreshFailure.ENDED,
    )
    /** Statuses set by a test, by subscription; else [endedSubs] decides. */
    private val statuses = HashMap<String, CatalogStatus>()
    private val reader = FilmReader(
        store, { id -> providers.firstOrNull { it.id == id } }, { CategoryChoices() }, { revealed }, { hideAdult }, { country },
        cached = { _, type, id -> meta[FilmMeta.key(type, id)] },
        details = { _, _, _, early -> fetches++; part?.let { early(it) }; fetched },
        status = { statuses[it] ?: if (it in endedSubs) endedStatus else CatalogStatus() },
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
            // One film listed twice: first in a hidden category, then in a shown one.
            CatalogItem(id = "f4", name = "Night Shift", type = CatalogType.FILM, group = "Adults 18+", year = "1999", ext = "avi"),
            CatalogItem(id = "f4", name = "Night Shift", type = CatalogType.FILM, group = "Thrillers", year = "2001", ext = "mkv"),
            CatalogItem(id = "c1", name = "Harbour News", type = CatalogType.LIVE, group = "News", url = "http://harbour.example/live/1.ts"),
        ),
    )
    private val coast = Catalog(
        "p2", 1, "m3u",
        listOf(
            CatalogItem(id = "m1", name = "Low Tide", type = CatalogType.FILM, group = "Films", url = "http://coast.example/films/1.mp4"),
            CatalogItem(id = "m2", name = "A clip", type = CatalogType.FILM, group = "Films", url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"),
            CatalogItem(id = "m3", name = "No address", type = CatalogType.FILM, group = "Films"),
            CatalogItem(id = "m4", name = "Twice", type = CatalogType.FILM, group = "XXX", url = "http://coast.example/films/hidden.mp4"),
            CatalogItem(id = "m4", name = "Twice", type = CatalogType.FILM, group = "Films", url = "http://coast.example/films/shown.mp4"),
        ),
    )

    private suspend fun load() { db.catalog().replace(harbour); db.catalog().replace(coast) }

    private fun film(id: String, provider: String = "p1") = LibraryItem("item:$provider:f:$id", CatalogType.FILM, provider, id, id)

    @Test fun `a film is shown and one in a hidden category is not until the PIN shows them`() = runTest {
        load()
        assertTrue(reader.shown(film("f1")))
        assertFalse(reader.shown(film("f2")))
        assertFalse(reader.hiddenShown())
        assertNull(reader.held(film("f2")))
        assertNull(reader.source(film("f2")))
        revealed = true
        assertTrue(reader.shown(film("f2")))
        assertTrue(reader.shown(film("f1")))
        assertTrue(reader.hiddenShown())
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

    @Test fun `a film listed again in a shown category opens though its first listing is hidden`() = runTest {
        load()
        // Its poster is on the Thrillers row: it opens, with that listing's facts and address.
        assertTrue(reader.shown(film("f4")))
        assertEquals(2001, reader.held(film("f4"))?.year)
        fetched = FilmMeta("f4", CatalogType.FILM, plot = "Fetched.")
        assertEquals(2001, reader.fetch(film("f4"))?.year)
        assertTrue(assertNotNull(reader.source(film("f4"))).url.endsWith("/f4.mkv"))
        // A playlist's film has an address of its own for each listing.
        assertEquals("http://coast.example/films/shown.mp4", reader.source(film("m4", "p2"))?.url)
        // Shown with the PIN, the first listing is as good as any.
        revealed = true
        assertEquals(1999, reader.held(film("f4"))?.year)
        assertTrue(assertNotNull(reader.source(film("f4"))).url.endsWith("/f4.avi"))
        assertEquals("http://coast.example/films/hidden.mp4", reader.source(film("m4", "p2"))?.url)
    }

    @Test fun `a films listings are read without their addresses until it plays`() = runTest {
        load()
        // What the details screen reads (ADR-038): no address and no header.
        val listed = store.listings("p2", CatalogType.FILM, "m4")
        assertEquals(listOf("XXX", "Films"), listed.map { it.group })
        assertTrue(listed.all { it.url == null && it.headers.isEmpty() })
        assertTrue(store.listings("p1", CatalogType.FILM, "f1").single().headers.isEmpty())
        // What Play reads.
        assertEquals(
            listOf("http://coast.example/films/hidden.mp4", "http://coast.example/films/shown.mp4"),
            store.playableListings("p2", CatalogType.FILM, "m4").map { it.url },
        )
        assertTrue(store.listings("p1", CatalogType.FILM, "f9").isEmpty())
        // A live channel with the same id is no film's listing.
        assertTrue(store.listings("p1", CatalogType.FILM, "c1").isEmpty())
        assertTrue(store.playableListings("p1", CatalogType.FILM, "c1").isEmpty())
    }

    @Test fun `the providers details are handed on before TMDBs and mapped the same way`() = runTest {
        load()
        part = FilmMeta("f1", CatalogType.FILM, plot = " The provider&#39;s plot. ", genres = listOf("Drama"))
        fetched = FilmMeta("f1", CatalogType.FILM, plot = "TMDB's plot.", certs = mapOf("AU" to "M"))
        val early = mutableListOf<FilmInfo>()
        val info = assertNotNull(reader.fetch(film("f1")) { early += it })
        assertEquals("The provider's plot.", early.single().plot)
        assertEquals(listOf("Drama"), early.single().genres)
        // The catalog's own facts are in the early part too.
        assertEquals(2019, early.single().year)
        assertEquals("TMDB's plot.", info.plot)
        assertEquals("M", info.rating)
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

    @Test fun `the name the provider accepted is read without the films address`() = runTest {
        load()
        assertEquals(mapOf("User-Agent" to "Harbour/1"), store.headers("p1", CatalogType.FILM, "f1"))
        // A title with no headers of its own, and one that is not there.
        assertEquals(emptyMap(), store.headers("p1", CatalogType.FILM, "f2"))
        assertEquals(emptyMap(), store.headers("p1", CatalogType.FILM, "f9"))
        assertEquals(emptyMap(), store.headers("p1", CatalogType.SERIES, "f1"))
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

    // Series (M5 slice 4): its details by the same rules, its episodes, and an episode's address.

    private val shows = Catalog(
        "p1", 1, "xtream",
        listOf(
            CatalogItem(id = "s1", name = "Cedar Hill", type = CatalogType.SERIES, group = "Drama", headers = mapOf("User-Agent" to "Harbour/1")),
            CatalogItem(id = "s2", name = "After Dark", type = CatalogType.SERIES, group = "Adults 18+"),
        ),
    )
    private val episodes = listOf(
        com.ielali.simpletv.data.Episode("101", 1, 1, "Pilot", ext = "mkv"),
        com.ielali.simpletv.data.Episode("102", 1, 2, "Second", ext = ""),
    )

    private fun show(id: String, provider: String = "p1") = LibraryItem("item:$provider:s:$id", CatalogType.SERIES, provider, id, id)
    private fun LibraryItem.ep(id: String) = copy(episode = EpisodeTag(id, 1, 1))

    private suspend fun loadShows() {
        db.catalog().replace(shows)
        db.catalog().putEpisodes("p1", "s1", episodes)
        db.catalog().putEpisodes("p1", "s2", episodes)
    }

    @Test fun `a series is shown and its episodes read unless its category is hidden`() = runTest {
        loadShows()
        assertTrue(reader.shown(show("s1")))
        assertEquals(listOf("101", "102"), reader.episodes(show("s1")).map { it.id })
        assertFalse(reader.shown(show("s2")))
        assertTrue(reader.episodes(show("s2")).isEmpty())
        revealed = true
        assertTrue(reader.shown(show("s2")))
        assertEquals(2, reader.episodes(show("s2")).size)
        // A series is not a film: the film's id in the series' list finds nothing.
        assertFalse(reader.shown(film("s1")))
    }

    @Test fun `an episode plays at its series address with the series headers`() = runTest {
        loadShows()
        val src = assertNotNull(reader.source(show("s1").ep("101")))
        assertEquals(XtreamApi.episodeUrl("http://harbour.example:8080", "user name", "p@ss/word", "101", "mkv"), src.url)
        assertTrue(src.url.contains("/series/"))
        assertEquals("Harbour/1", src.headers["User-Agent"])
        // No container named: mp4, as Simple mode's series channels ask.
        assertTrue(assertNotNull(reader.source(show("s1").ep("102"))).url.endsWith("/102.mp4"))
        // An episode the TV no longer holds, or a series' own item, plays nothing.
        assertNull(reader.source(show("s1").ep("999")))
        assertNull(reader.source(show("s1")))
    }

    @Test fun `an episode of a hidden or adult series does not play`() = runTest {
        loadShows()
        assertNull(reader.source(show("s2").ep("101")))
        meta[FilmMeta.key(CatalogType.SERIES, "s1")] = FilmMeta("s1", CatalogType.SERIES, adult = true)
        assertNull(reader.source(show("s1").ep("101")))
        revealed = true
        assertNotNull(reader.source(show("s1").ep("101")))
        assertNotNull(reader.source(show("s2").ep("101")))
    }

    @Test fun `nothing from a subscription its provider has ended plays - its details still show`() = runTest {
        load()
        endedSubs = setOf("p1")
        assertNull(reader.source(film("f1")))
        assertTrue(reader.shown(film("f1")))
        assertNotNull(reader.source(film("m1", "p2")))
        endedSubs = emptySet()
        assertNotNull(reader.source(film("f1")))
        loadShows()
        assertNotNull(reader.source(show("s1").ep("101")))
        endedSubs = setOf("p1")
        assertNull(reader.source(show("s1").ep("101")))
    }

    @Test fun `a trailer from TMDB or the provider reaches the details and nothing else does`() = runTest {
        load()
        // TMDB's or the provider's youtube_trailer: both are kept as FilmMeta's trailer (M7b slice 5).
        meta[FilmMeta.key(CatalogType.FILM, "f1")] = FilmMeta("f1", CatalogType.FILM, trailer = "dQw4w9WgXcQ")
        assertEquals("dQw4w9WgXcQ", reader.held(film("f1"))?.trailer)
        fetched = FilmMeta("f3", CatalogType.FILM, trailer = "M7lc1UVf-VE")
        assertEquals("M7lc1UVf-VE", reader.fetch(film("f3"))?.trailer)
        // Something that is not a YouTube video id never becomes a Trailer button.
        fetched = FilmMeta("f3", CatalogType.FILM, trailer = "javascript:alert(1)")
        assertNull(reader.fetch(film("f3"))?.trailer)
        fetched = FilmMeta("f3", CatalogType.FILM)
        assertNull(reader.fetch(film("f3"))?.trailer)
    }

    @Test fun `an outage after the end still plays nothing of it`() = runTest {
        load()
        statuses["p1"] = endedStatus.record(RefreshRun(6_000_000, ok = false), null, null, failure = RefreshFailure.UNREACHABLE)
        assertNull(reader.source(film("f1")))
        // Renewed: the account answered as in use, though the channels did not come.
        val renewed = XtreamApi.Account(true, "Active", null, null, null, emptyList())
        statuses["p1"] = statuses.getValue("p1").record(RefreshRun(7_000_000, ok = false), null, renewed, failure = RefreshFailure.UNREACHABLE)
        assertNotNull(reader.source(film("f1")))
    }
}
