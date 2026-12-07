package com.ielali.simpletv.data

import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test

/** TMDB client tests; they move to the shared core with the HTTP code (M1b slice 3). */
class TmdbClientTest {

    private val movieJson = """{"id":1234,"imdb_id":"tt0042546","title":"Harvey","adult":false,"overview":"Elwood and his friend.","poster_path":"/p.jpg","backdrop_path":"/b.jpg",
        "release_date":"1950-10-13","vote_average":7.9,"vote_count":900,"genres":[{"id":35,"name":"Comedy"}],
        "release_dates":{"results":[{"iso_3166_1":"AU","release_dates":[{"certification":"","type":1},{"certification":"PG","type":3}]},
          {"iso_3166_1":"US","release_dates":[{"certification":"NR","type":4}]}]},
        "videos":{"results":[{"site":"YouTube","key":"teaserkey01","type":"Teaser","official":true},{"site":"YouTube","key":"trailerkey1","type":"Trailer","official":true}]},
        "credits":{"cast":[{"name":"James Stewart"}],"crew":[{"job":"Director","name":"Henry Koster"}]}}"""

    @Test
    fun `read access tokens go in the header older keys in the query and never in logs`() = runTest {
        val token = "eyJhbGciOiJIUzI1NiJ9.abc.def"
        assertEquals("Bearer $token", TmdbApi.headers(token)["Authorization"])
        assertFalse(TmdbApi.movieUrl(1, token).contains("api_key"))
        val url = TmdbApi.movieUrl(1, "0123456789abcdef0123456789abcdef")
        assertTrue(url.contains("api_key=0123456789abcdef0123456789abcdef"))
        assertFalse(FetchErrors.redact("failed $url").contains("0123456789abcdef"))
    }

    @Test
    fun `client finds the film by title when the provider gave no TMDB id`() = runTest {
        val seen = mutableListOf<String>()
        val tmdb = TmdbClient(TextFetcher { url, _ ->
            seen += url
            when {
                url.contains("/search/movie") -> HttpResult(200, """{"results":[{"id":1234,"title":"Harvey","release_date":"1950-10-13"}]}""")
                url.contains("/movie/1234") -> HttpResult(200, movieJson)
                url.contains("/configuration") -> HttpResult(401, "{}")
                else -> HttpResult(404, "{}")
            }
        })
        val m = tmdb.enrich(FilmMeta("77", CatalogType.FILM, year = "1950"), "EN - Harvey (1950)", "eyJkey", 3L)
        assertEquals(1234L, m.tmdbId)
        assertEquals("title", m.matched)
        assertEquals("PG", m.certs["AU"])
        assertTrue(seen.first().contains("query=Harvey"))
        assertTrue(tmdb.check("eyJkey") is TmdbClient.Check.Problem)
    }

    @Test
    fun `a title search asks for adult entries too so the adult mark is found`() = runTest {
        // TMDB leaves adult entries out of a search unless asked: without them the mark is never seen (Q8).
        val tmdb = TmdbClient(TextFetcher { url, _ ->
            when {
                url.contains("/search/tv") && url.contains("include_adult=true") ->
                    HttpResult(200, """{"results":[{"id":88,"name":"Night Desk","first_air_date":"2021-01-01","adult":true}]}""")
                url.contains("/search/tv") -> HttpResult(200, """{"results":[]}""")
                url.contains("/tv/88") -> HttpResult(200, """{"id":88,"name":"Night Desk","adult":true,"first_air_date":"2021-01-01"}""")
                else -> HttpResult(404, "{}")
            }
        })
        val m = tmdb.enrich(FilmMeta("41", CatalogType.SERIES, year = "2021"), "Night Desk", "eyJkey", 3L)
        assertEquals(88L, m.tmdbId)
        assertTrue(m.adult)
    }

    /** TMDB marked the film adult a month ago; the provider's details, fetched again now, know nothing of that. */
    private val marked = FilmMeta("77", CatalogType.FILM, tmdbId = 1234, matched = "title", adult = true, fetchedAt = 1L, tmdbAt = 1L)
    private val again = FilmMeta("77", CatalogType.FILM, year = "1950", plot = "The provider's plot.", fetchedAt = 90L)

    @Test
    fun `a record fetched again keeps the adult mark of the one it replaces`() {
        assertTrue(again.replacing(marked).adult)
        // With the mark comes the TMDB entry that set it, to be asked again; everything else is the new record's.
        assertEquals(again.copy(adult = true, adultBy = 1234, tmdbId = 1234, matched = "title"), again.replacing(marked))
        // An entry the provider names now is asked for the details, and the mark still names its own.
        assertEquals(again.copy(adult = true, adultBy = 1234, tmdbId = 55), again.copy(tmdbId = 55).replacing(marked))
        // The last answer came from another entry than the one that set the mark, and the provider
        // names none now: the one that set it is asked, the only one that can take it off.
        assertEquals(
            again.copy(adult = true, adultBy = 1234, tmdbId = 1234, matched = "kept"),
            again.replacing(marked.copy(adultBy = 1234, tmdbId = 55, matched = "id")),
        )
        // Nothing to keep: the new record as it is.
        assertEquals(again, again.replacing(null))
        assertEquals(again, again.replacing(marked.copy(adult = false)))
    }

    @Test
    fun `an adult mark stays when TMDB cannot be reached`() = runTest {
        val offline = TmdbClient(TextFetcher { _, _ -> throw okio.IOException("offline") })
        val m = offline.enrich(again.replacing(marked), "Harvey", "eyJkey", 90L)
        assertTrue(m.adult)
        // Not asked: the TV asks again the next time the film is opened.
        assertEquals(0L, m.tmdbAt)
    }

    @Test
    fun `an adult mark stays when TMDB is busy or refuses the key or finds no such title`() = runTest {
        for (code in listOf(429, 401, 500, 404)) {
            val refusing = TmdbClient(TextFetcher { _, _ -> HttpResult(code, "{}") })
            assertTrue(refusing.enrich(again.replacing(marked), "Harvey", "eyJkey", 90L).adult, "HTTP $code")
        }
    }

    @Test
    fun `another film of the same name does not take the adult mark off`() = runTest {
        // Searched by name today, TMDB would find a family film called Harvey first.
        val seen = mutableListOf<String>()
        val tmdb = TmdbClient(TextFetcher { url, _ ->
            seen += url
            when {
                url.contains("/search/movie") -> HttpResult(200, """{"results":[{"id":999,"title":"Harvey","release_date":"1950-01-01"}]}""")
                url.contains("/movie/999") -> HttpResult(200, movieJson)
                url.contains("/movie/1234") -> HttpResult(200, movieJson.replace("\"adult\":false", "\"adult\":true"))
                else -> HttpResult(404, "{}")
            }
        })
        val m = tmdb.enrich(again.replacing(marked), "Harvey (1950)", "eyJkey", 90L)
        // TMDB is asked about the title that was marked, by its id, and still marks it.
        assertTrue(m.adult)
        assertEquals(1234L, m.tmdbId)
        assertEquals(1234L, m.adultBy)
        assertEquals("title", m.matched)
        assertTrue(seen.none { it.contains("/search/") })
        assertTrue(seen.any { it.contains("/movie/1234") })
    }

    private val other = movieJson.replace("\"id\":1234", "\"id\":55")

    @Test
    fun `an entry the provider names does not take off a mark another entry set`() = runTest {
        // The provider says the title is TMDB's entry 55, which TMDB does not mark.
        val tmdb = TmdbClient(TextFetcher { url, _ -> if (url.contains("/movie/55")) HttpResult(200, other) else HttpResult(404, "{}") })
        val m = tmdb.enrich(again.copy(tmdbId = 55).replacing(marked), "Harvey (1950)", "eyJkey", 90L)
        assertTrue(m.adult)
        assertEquals(1234L, m.adultBy)
        // Its details are the ones shown.
        assertEquals(55L, m.tmdbId)
        assertEquals("id", m.matched)
        assertEquals(90L, m.tmdbAt)
    }

    @Test
    fun `an entry TMDB did not have and the provider then leaves out does not take the mark off`() = runTest {
        // The provider names entry 55, which TMDB does not have that day.
        val none = TmdbClient(TextFetcher { _, _ -> HttpResult(404, "{}") })
        val second = none.enrich(again.copy(tmdbId = 55).replacing(marked), "Harvey (1950)", "eyJkey", 90L)
        assertTrue(second.adult)
        assertEquals(55L, second.tmdbId)
        // A month on the provider names none. Searched by name, TMDB would find 55, unmarked: it is
        // the entry that set the mark that is asked, and it still marks the title.
        val seen = mutableListOf<String>()
        val tmdb = TmdbClient(TextFetcher { url, _ ->
            seen += url
            when {
                url.contains("/search/movie") -> HttpResult(200, """{"results":[{"id":55,"title":"Harvey","release_date":"1950-10-13"}]}""")
                url.contains("/movie/55") -> HttpResult(200, other)
                url.contains("/movie/1234") -> HttpResult(200, movieJson.replace("\"adult\":false", "\"adult\":true"))
                else -> HttpResult(404, "{}")
            }
        })
        val third = tmdb.enrich(again.replacing(second), "Harvey (1950)", "eyJkey", 180L)
        assertTrue(seen.none { it.contains("/search/") || it.contains("/movie/55") })
        assertTrue(third.adult)
        assertEquals(1234L, third.adultBy)
        assertEquals("kept", third.matched)
    }

    @Test
    fun `the entry that set the mark is asked again and takes it off after another was named`() = runTest {
        // 1234 marked the title; the provider then named 55, which TMDB did not have; now it names
        // none, TMDB no longer marks 1234, and a search by name would only ever find 55.
        val seen = mutableListOf<String>()
        val tmdb = TmdbClient(TextFetcher { url, _ ->
            seen += url
            when {
                url.contains("/search/movie") -> HttpResult(200, """{"results":[{"id":55,"title":"Harvey","release_date":"1950-10-13"}]}""")
                url.contains("/movie/55") -> HttpResult(200, other)
                url.contains("/movie/1234") -> HttpResult(200, movieJson)
                else -> HttpResult(404, "{}")
            }
        })
        val m = tmdb.enrich(again.replacing(marked.copy(adultBy = 1234, tmdbId = 55, matched = "id")), "Harvey (1950)", "eyJkey", 90L)
        assertTrue(seen.none { it.contains("/search/") })
        assertFalse(m.adult)
        assertNull(m.adultBy)
        assertEquals(1234L, m.tmdbId)
    }

    @Test
    fun `TMDBs own answer about the title replaces the mark`() = runTest {
        val tmdb = TmdbClient(TextFetcher { url, _ ->
            when {
                url.contains("/search/movie") -> HttpResult(200, """{"results":[{"id":1234,"title":"Harvey","release_date":"1950-10-13"}]}""")
                url.contains("/movie/1234") -> HttpResult(200, movieJson)
                else -> HttpResult(404, "{}")
            }
        })
        val m = tmdb.enrich(again.replacing(marked), "Harvey (1950)", "eyJkey", 90L)
        assertFalse(m.adult)
        assertNull(m.adultBy)
        assertEquals(90L, m.tmdbAt)
        // And TMDB marking a title that was not marked still does, and the mark names its entry.
        val adult = TmdbClient(TextFetcher { url, _ ->
            when {
                url.contains("/search/movie") -> HttpResult(200, """{"results":[{"id":1234,"title":"Harvey","release_date":"1950-10-13"}]}""")
                else -> HttpResult(200, movieJson.replace("\"adult\":false", "\"adult\":true"))
            }
        })
        val now = adult.enrich(again, "Harvey (1950)", "eyJkey", 90L)
        assertTrue(now.adult)
        assertEquals(1234L, now.adultBy)
    }
}
