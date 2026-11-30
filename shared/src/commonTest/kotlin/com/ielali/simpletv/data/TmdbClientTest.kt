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
}
