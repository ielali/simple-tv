package com.ielali.simpletv.data

import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

/**
 * Runs ProviderLoader against an in-memory fake Xtream panel. (Android unit tests compile against
 * android.jar, which has no com.sun.net.httpserver; HttpFetcherTest covers the real HTTP class.)
 */
class ProviderLoaderTest {

    private val requests = mutableListOf<Pair<String, String?>>() // path?query to User-Agent

    // Panel behaviour, changed per test
    private var accountBody = """{"user_info":{"auth":1,"status":"Active","exp_date":"4102444800","max_connections":"1","active_cons":"0","allowed_output_formats":["m3u8","ts"]}}"""
    private var apiEnabled = true
    private var playlistEnabled = true
    private var refuseUserAgent: String? = null
    /** What each category list answers: null the panel's own list, else this code and body. */
    private var liveCategories: Pair<Int, String>? = null
    private var vodCategories: Pair<Int, String>? = null
    private var seriesCategories: Pair<Int, String>? = null
    /** The film list's answer: null the panel's own list. */
    private var vodStreams: Pair<Int, String>? = null
    /** A request whose target contains this times out. */
    private var timeoutOn: String? = null

    private val streams = """[
        {"num":2,"name":"Sport 1","stream_id":202,"stream_icon":"http://logo/s1.png","category_id":"7"},
        {"num":1,"name":"News 24","stream_id":"101","stream_icon":"","category_id":5},
        {"num":3,"name":"Mystery","stream_id":303,"category_id":null}
    ]"""
    private val categories = """[{"category_id":"5","category_name":"UK | News"},{"category_id":7,"category_name":"UK | Sport"}]"""
    private val vod = """[
        {"num":2,"name":"Harvey (1950)","stream_id":51,"category_id":"3","container_extension":"mkv"},
        {"num":1,"name":"The Apartment","stream_id":"50","category_id":"3","container_extension":"mp4","year":"1960"}
    ]"""
    private val seriesList = """[{"num":1,"name":"Fawlty Towers","series_id":77,"category_id":"9","cover":"http://c/ft.jpg","releaseDate":"1975-09-19"}]"""
    private val seriesInfo = """{"episodes":{
        "2":[{"id":"902","episode_num":1,"title":"Communication Problems","container_extension":"mp4","season":2}],
        "1":[{"id":"802","episode_num":2,"title":"The Builders","container_extension":"mp4","info":{"duration_secs":1800}},
             {"id":"801","episode_num":1,"title":"A Touch of Class","container_extension":"mp4","info":{"duration_secs":1790}}]
    }}"""
    private val playlist = "#EXTM3U\n#EXTINF:-1 group-title=\"Films\",Film 1\nhttp://panel/live/u/p/1.ts\n"

    private val base = "http://panel.test:8080"

    /** Routes like the real panel; "unreachable" host throws like a refused connection. */
    private val panel = TextFetcher { url, headers ->
        val uri = requireNotNull(UriParts.parse(url))
        if (uri.host == "unreachable.test") throw okio.IOException("Connection refused")
        val target = (uri.path ?: "") + (uri.rawQuery?.let { "?$it" } ?: "")
        val ua = headers["User-Agent"]
        requests += target to ua
        if (timeoutOn != null && target.contains(timeoutOn!!)) throw okio.IOException("timeout")
        val (code, body) = when {
            refuseUserAgent != null && ua == refuseUserAgent -> 403 to "blocked"
            target.startsWith("/player_api.php") && !apiEnabled -> 404 to "no api"
            target.contains("action=get_live_streams") -> 200 to streams
            target.contains("action=get_live_categories") -> liveCategories ?: (200 to categories)
            target.contains("action=get_vod_streams") -> vodStreams ?: (200 to vod)
            target.contains("action=get_vod_categories") -> vodCategories ?: (200 to """[{"category_id":"3","category_name":"Comedy"}]""")
            target.contains("action=get_series_categories") -> seriesCategories ?: (200 to """[{"category_id":"9","category_name":"British"}]""")
            target.contains("action=get_series_info") -> 200 to seriesInfo
            target.contains("action=get_series") -> 200 to seriesList
            target.startsWith("/player_api.php") -> 200 to accountBody
            target.startsWith("/get.php") && playlistEnabled -> 200 to playlist
            target.startsWith("/list.m3u") -> 200 to playlist
            else -> 404 to "not found"
        }
        HttpResult(code, body)
    }

    private fun xtream(password: String = "s3cret!") =
        Provider(id = "p", name = "P", kind = ProviderKind.XTREAM, url = base, username = "user", password = password)

    private suspend fun load(p: Provider) = ProviderLoader(panel).load(p)

    @Test
    fun `xtream api import names groups and orders channels`() = runTest {
        val r = load(xtream()) as ProviderLoader.Result.Loaded
        assertEquals("Xtream API", r.source)
        assertEquals(listOf("News 24", "Sport 1", "Mystery"), r.channels.map { it.name })
        assertEquals(listOf("UK | News", "UK | Sport", null), r.channels.map { it.group })
        assertTrue(r.channels[0].url.endsWith("/live/user/s3cret%21/101.m3u8"))
        assertEquals("http://logo/s1.png", r.channels[1].logoUrl)
        assertEquals(null, r.channels[0].logoUrl)
        assertEquals(4102444800L, r.account?.expiresAt)
        assertTrue(r.channels.all { it.headers.isEmpty() }) // default User-Agent was accepted
    }

    @Test
    fun `ts is used when the account does not allow hls`() = runTest {
        accountBody = """{"user_info":{"auth":"1","status":"Active","allowed_output_formats":["ts"]}}"""
        val r = load(xtream()) as ProviderLoader.Result.Loaded
        assertTrue(r.channels[0].url.endsWith(".ts"))
    }

    @Test
    fun `wrong login is explained without trying further`() = runTest {
        accountBody = """{"user_info":{"auth":0}}"""
        val r = load(xtream()) as ProviderLoader.Result.Failed
        assertTrue(r.message.contains("did not accept this username and password"), r.message)
        assertFalse(requests.any { it.first.startsWith("/get.php") })
    }

    @Test
    fun `expired or disabled accounts are explained`() = runTest {
        accountBody = """{"user_info":{"auth":1,"status":"Active","exp_date":"1000"}}"""
        assertTrue((load(xtream()) as ProviderLoader.Result.Failed).message.contains("expired"))
        accountBody = """{"user_info":{"auth":1,"status":"Banned"}}"""
        assertTrue((load(xtream()) as ProviderLoader.Result.Failed).message.contains("Banned"))
    }

    @Test
    fun `a failure says whether the subscription ended - was refused - or did not answer`() = runTest {
        accountBody = """{"user_info":{"auth":1,"status":"Expired","exp_date":"1000"}}"""
        val expired = load(xtream()) as ProviderLoader.Result.Failed
        assertEquals(RefreshFailure.ENDED, expired.kind)
        assertEquals(1000L, expired.account?.expiresAt)
        assertEquals("Expired", expired.account?.status)

        accountBody = """{"user_info":{"auth":1,"status":"Active","exp_date":"1000"}}"""
        assertEquals(RefreshFailure.ENDED, (load(xtream()) as ProviderLoader.Result.Failed).kind)
        for (word in listOf("Banned", "disabled")) {
            accountBody = """{"user_info":{"auth":1,"status":"$word"}}"""
            val r = load(xtream()) as ProviderLoader.Result.Failed
            assertEquals(RefreshFailure.ENDED, r.kind, word)
            assertEquals(null, r.account?.expiresAt)
        }
        accountBody = """{"user_info":{"auth":0}}"""
        assertEquals(RefreshFailure.REFUSED, (load(xtream()) as ProviderLoader.Result.Failed).kind)
        // A status the TV does not know is not taken for an end.
        accountBody = """{"user_info":{"auth":1,"status":"Pending"}}"""
        assertEquals(RefreshFailure.REFUSED, (load(xtream()) as ProviderLoader.Result.Failed).kind)

        refuseUserAgent = null
        val gone = ProviderLoader(panel).load(xtream().copy(url = "http://unreachable.test"))
        assertEquals(RefreshFailure.UNREACHABLE, (gone as ProviderLoader.Result.Failed).kind)
    }

    @Test
    fun `a panel that answers 401 or 403 refuses - other errors do not answer`() = runTest {
        apiEnabled = false
        playlistEnabled = false
        refuseUserAgent = null
        val missing = load(xtream()) as ProviderLoader.Result.Failed
        assertEquals(RefreshFailure.UNREACHABLE, missing.kind)
        assertEquals(null, missing.account)
        // Every User-Agent turned away with 403: the panel answered, and said no.
        apiEnabled = true
        playlistEnabled = true
        val refusing = ProviderLoader { _, _ -> HttpResult(403, "no") }
        assertEquals(RefreshFailure.REFUSED, (refusing.load(xtream()) as ProviderLoader.Result.Failed).kind)
    }

    @Test
    fun `the provider's word that the account ended wins over a refusal or another status`() = runTest {
        for (body in listOf(
            """{"user_info":{"auth":0,"status":"Expired"}}""",
            """{"user_info":{"auth":0,"status":"Active","exp_date":"1000"}}""",
            """{"user_info":{"auth":1,"status":"Pending","exp_date":"1000"}}""",
            """{"user_info":{"auth":0,"status":"Banned"}}""",
        )) {
            accountBody = body
            assertEquals(RefreshFailure.ENDED, (load(xtream()) as ProviderLoader.Result.Failed).kind, body)
        }
        assertEquals(RefreshFailure.ENDED, ProviderLoader.failureOf(XtreamApi.Account(false, "Disabled", null, null, null, emptyList())))
        assertEquals(RefreshFailure.REFUSED, ProviderLoader.failureOf(XtreamApi.Account(false, null, 9_999_999_999L, null, null, emptyList()), 1_000))
    }

    @Test
    fun `the account read is kept when the channels and the playlist then fail`() = runTest {
        // Renewed with no end date: the account answers, but neither channel list comes.
        val loader = ProviderLoader { url, _ ->
            when {
                url.contains("action=") -> HttpResult(500, "busy")
                url.contains("player_api.php") -> HttpResult(200, """{"user_info":{"auth":1,"status":"Active"}}""")
                else -> HttpResult(404, "no")
            }
        }
        val r = loader.load(xtream()) as ProviderLoader.Result.Failed
        assertEquals(RefreshFailure.UNREACHABLE, r.kind)
        assertEquals("Active", r.account?.status)
        assertEquals(null, r.account?.expiresAt)
        val c = loader.loadCatalog(xtream(), hasSaved = true) as ProviderLoader.CatalogResult.Failed
        assertEquals("Active", c.account?.status)
    }

    @Test
    fun `an account turned away with 401 and then a missing playlist is refused`() = runTest {
        val loader = ProviderLoader { url, _ -> if (url.contains("player_api.php")) HttpResult(401, "no") else HttpResult(404, "no") }
        assertEquals(RefreshFailure.REFUSED, (loader.load(xtream()) as ProviderLoader.Result.Failed).kind)
    }

    @Test
    fun `the catalog's failure carries the kind and the account`() = runTest {
        accountBody = """{"user_info":{"auth":1,"status":"Expired","exp_date":"1000"}}"""
        val r = ProviderLoader(panel).loadCatalog(xtream(), hasSaved = true) as ProviderLoader.CatalogResult.Failed
        assertEquals(RefreshFailure.ENDED, r.kind)
        assertEquals(1000L, r.account?.expiresAt)
    }

    @Test
    fun `falls back to the playlist when the api is disabled`() = runTest {
        apiEnabled = false
        val r = load(xtream()) as ProviderLoader.Result.Loaded
        assertEquals("M3U playlist", r.source)
        assertEquals(listOf("Film 1"), r.channels.map { it.name })
    }

    @Test
    fun `retries with a player user agent and keeps it for playback`() = runTest {
        refuseUserAgent = ProviderLoader.DEFAULT_USER_AGENT
        val r = load(xtream()) as ProviderLoader.Result.Loaded
        assertEquals("Xtream API", r.source)
        assertTrue(r.channels.all { it.headers["User-Agent"] == ProviderLoader.PLAYER_USER_AGENT })
    }

    @Test
    fun `nothing available gives a clear message with no credentials in it`() = runTest {
        apiEnabled = false; playlistEnabled = false
        val r = load(xtream()) as ProviderLoader.Result.Failed
        assertTrue(r.message.contains("HTTP 404"), r.message)
        assertFalse(r.message.contains("s3cret"))
        assertFalse(r.message.contains("user"))
    }

    @Test
    fun `unreachable server is reported as such`() = runTest {
        val closed = Provider(id = "p", name = "P", url = "http://unreachable.test:8080", username = "user", password = "pw")
        val r = load(closed) as ProviderLoader.Result.Failed
        assertTrue(r.message.contains("could not be reached"), r.message)
    }

    @Test
    fun `m3u provider link works`() = runTest {
        val m3u = Provider(id = "m", name = "M", kind = ProviderKind.M3U, url = "$base/list.m3u")
        val r = load(m3u) as ProviderLoader.Result.Loaded
        assertEquals(1, r.channels.size)
    }

    @Test
    fun `groups are counted largest first with uncategorised last among equals`() = runTest {
        val chs = listOf("A", "B", "B", null).mapIndexed { i, g -> Channel(id = "$i", number = 0, name = "$i", url = "u", group = g) }
        assertEquals(listOf("B" to 2, "" to 1, "A" to 1), ProviderLoader.groups(chs))
    }

    @Test
    fun `catalog holds live channels films and series with ids and categories`() = runTest {
        val r = ProviderLoader(panel).loadCatalog(xtream(), now = 1000, hasSaved = false) as ProviderLoader.CatalogResult.Loaded
        val c = r.catalog
        assertEquals(listOf("101", "202", "303"), c.of(CatalogType.LIVE).map { it.id })
        assertTrue(c.of(CatalogType.LIVE).all { it.url != null })
        assertEquals(listOf("The Apartment", "Harvey (1950)"), c.of(CatalogType.FILM).map { it.name })
        assertEquals(listOf("1960", "1950"), c.of(CatalogType.FILM).map { it.year })
        assertEquals(listOf("mp4", "mkv"), c.of(CatalogType.FILM).map { it.ext })
        assertEquals("Comedy", c.of(CatalogType.FILM).first().group)
        val series = c.of(CatalogType.SERIES).single()
        assertEquals("77" to "1975", series.id to series.year)
        assertEquals("British", series.group)
        assertEquals(1000L, c.loadedAt)
    }

    @Test
    fun `episodes come back in season and episode order`() = runTest {
        val eps = ProviderLoader(panel).loadEpisodes(xtream(), "77")!!
        assertEquals(listOf("801", "802", "902"), eps.map { it.id })
        assertEquals(30, eps.first().minutes)
    }

    @Test
    fun `playlist-only providers get live channels and no films`() = runTest {
        apiEnabled = false
        val r = ProviderLoader(panel).loadCatalog(xtream(), hasSaved = false) as ProviderLoader.CatalogResult.Loaded
        assertEquals(1, r.catalog.of(CatalogType.LIVE).size)
        assertTrue(r.catalog.of(CatalogType.FILM).isEmpty())
        assertTrue(r.catalog.of(CatalogType.LIVE).single().id.startsWith("u"))
    }

    @Test
    fun `identify-as override is tried first`() = runTest {
        val p = xtream().copy(userAgent = "MyPlayer/1.0")
        ProviderLoader(panel).load(p)
        assertEquals("MyPlayer/1.0", requests.first().second)
    }

    @Test
    fun `test connection reports the account or the problem`() = runTest {
        val ok = ProviderLoader(panel).test(xtream()) as ProviderLoader.Result.Loaded
        assertEquals(4102444800L, ok.account?.expiresAt)
        accountBody = """{"user_info":{"auth":0}}"""
        assertTrue((ProviderLoader(panel).test(xtream()) as ProviderLoader.Result.Failed).message.contains("did not accept"))
    }

    // A category list that fails while its titles load (M5 slice 6, F4): a category the TV hides by
    // its name must not come back under a made-up one.

    @Test
    fun `a failed film category list keeps the films saved last time`() = runTest {
        vodCategories = 500 to "error"
        val r = ProviderLoader(panel).loadCatalog(xtream(), hasSaved = true) as ProviderLoader.CatalogResult.Loaded
        assertEquals(setOf(CatalogType.FILM), r.catalog.keep)
        assertTrue(r.catalog.of(CatalogType.FILM).isEmpty(), "the saved films stay instead")
        assertEquals("British", r.catalog.of(CatalogType.SERIES).single().group, "series refresh as usual")
        assertEquals(3, r.catalog.of(CatalogType.LIVE).size)
    }

    @Test
    fun `a failed series category list keeps the series saved last time`() = runTest {
        seriesCategories = 200 to "<html>busy</html>"
        val r = ProviderLoader(panel).loadCatalog(xtream(), hasSaved = true) as ProviderLoader.CatalogResult.Loaded
        assertEquals(setOf(CatalogType.SERIES), r.catalog.keep)
        assertTrue(r.catalog.of(CatalogType.SERIES).isEmpty())
        assertEquals("Comedy", r.catalog.of(CatalogType.FILM).first().group)
    }

    @Test
    fun `with nothing saved the titles load under made up names`() = runTest {
        vodCategories = 500 to "error"
        val r = ProviderLoader(panel).loadCatalog(xtream(), hasSaved = false) as ProviderLoader.CatalogResult.Loaded
        assertTrue(r.catalog.keep.isEmpty())
        assertEquals(listOf("Category 3", "Category 3"), r.catalog.of(CatalogType.FILM).map { it.group })
    }

    @Test
    fun `an empty category list is an answer`() = runTest {
        vodCategories = 200 to "[]"
        val r = ProviderLoader(panel).loadCatalog(xtream(), hasSaved = true) as ProviderLoader.CatalogResult.Loaded
        assertTrue(r.catalog.keep.isEmpty())
        assertEquals(2, r.catalog.of(CatalogType.FILM).size)
    }

    @Test
    fun `a failed live category list fails the refresh so the saved catalog stays`() = runTest {
        liveCategories = 503 to "busy"
        val failed = ProviderLoader(panel).loadCatalog(xtream(), hasSaved = true)
        assertTrue(failed is ProviderLoader.CatalogResult.Failed)
        assertTrue((failed as ProviderLoader.CatalogResult.Failed).message.contains("categories"))
        // My channels' addresses are still repaired from the channels that loaded (S8).
        assertEquals(listOf("101", "202", "303"), failed.live.map { it.id }.sorted())
        assertTrue(failed.live.all { it.url != null && it.type == CatalogType.LIVE })
        val first = ProviderLoader(panel).loadCatalog(xtream(), hasSaved = false) as ProviderLoader.CatalogResult.Loaded
        assertEquals(listOf("Category 5", "Category 7", null), first.catalog.of(CatalogType.LIVE).map { it.group })
    }

    @Test
    fun `a live category list that times out fails the refresh instead of falling back to the playlist`() = runTest {
        timeoutOn = "action=get_live_categories"
        val failed = ProviderLoader(panel).loadCatalog(xtream(), hasSaved = true)
        assertTrue(failed is ProviderLoader.CatalogResult.Failed, "the playlist would have replaced the saved catalog")
        assertEquals(3, (failed as ProviderLoader.CatalogResult.Failed).live.size)
        assertFalse(requests.any { it.first.startsWith("/get.php") })
    }

    @Test
    fun `an empty film list with a failed category list keeps the films saved last time`() = runTest {
        vodStreams = 200 to "[]"
        vodCategories = 503 to "busy"
        val r = ProviderLoader(panel).loadCatalog(xtream(), hasSaved = true) as ProviderLoader.CatalogResult.Loaded
        assertEquals(setOf(CatalogType.FILM), r.catalog.keep)
    }

    @Test
    fun `an empty film list with its categories is an empty offer`() = runTest {
        vodStreams = 200 to "[]"
        val r = ProviderLoader(panel).loadCatalog(xtream(), hasSaved = true) as ProviderLoader.CatalogResult.Loaded
        assertTrue(r.catalog.keep.isEmpty())
        assertTrue(r.catalog.of(CatalogType.FILM).isEmpty())
    }

    @Test
    fun `the channel list alone still names its groups as before`() = runTest {
        liveCategories = 503 to "busy"
        val r = load(xtream()) as ProviderLoader.Result.Loaded
        assertEquals(listOf("Category 5", "Category 7", null), r.channels.map { it.group })
    }

    @Test
    fun `a catalog keeps provider numbers and the live categories that hold no channels`() = runTest {
        liveCategories = 200 to """[{"category_id":"5","category_name":"UK | News"},{"category_id":"9","category_name":"Kids"},{"category_id":7,"category_name":"UK | Sport"},{"category_id":"11","category_name":"Empty Two"}]"""
        val r = ProviderLoader(panel).loadCatalog(xtream(), hasSaved = false) as ProviderLoader.CatalogResult.Loaded
        assertEquals(mapOf("News 24" to 1, "Sport 1" to 2, "Mystery" to 3), r.catalog.of(CatalogType.LIVE).associate { it.name to it.num })
        assertEquals(listOf("Kids", "Empty Two"), r.catalog.emptyGroups)
        assertEquals(listOf("UK | News", "Kids", "UK | Sport", "Empty Two"), r.catalog.groupOrder)
    }

    @Test
    fun `a playlist catalog has no empty categories`() = runTest {
        apiEnabled = false
        val r = ProviderLoader(panel).loadCatalog(xtream(), hasSaved = false) as ProviderLoader.CatalogResult.Loaded
        assertEquals(emptyList<String>(), r.catalog.emptyGroups)
    }

    @Test
    fun `a film or series list that fails is reported as missing`() = runTest {
        vodStreams = 503 to "busy"
        val r = ProviderLoader(panel).loadCatalog(xtream(), hasSaved = false) as ProviderLoader.CatalogResult.Loaded
        assertEquals(setOf(CatalogType.FILM), r.missing)
        vodStreams = null
        val ok = ProviderLoader(panel).loadCatalog(xtream(), hasSaved = false) as ProviderLoader.CatalogResult.Loaded
        assertEquals(emptySet<CatalogType>(), ok.missing)
    }
}

