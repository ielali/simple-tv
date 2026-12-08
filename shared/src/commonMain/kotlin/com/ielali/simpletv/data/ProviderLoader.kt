package com.ielali.simpletv.data

import okio.IOException

/**
 * Downloads a provider's channel list, trying in order:
 *  1. Xtream `player_api.php` (XTREAM providers): also tells us if the login is wrong or the
 *     account has expired, which a playlist download cannot.
 *  2. The M3U playlist (`get.php` for XTREAM, the link itself for M3U providers).
 * Each step is tried with Simple TV's own User-Agent, then with a widely accepted player one,
 * because some providers turn away apps they do not recognise. The winning User-Agent is stored on
 * the imported channels so playback sends the same one.
 *
 * Messages are caregiver-readable and never contain a URL (see [FetchErrors]).
 */
class ProviderLoader(private val fetcher: TextFetcher) {

    sealed interface Result {
        data class Loaded(
            val channels: List<Channel>,
            val source: String,
            val account: XtreamApi.Account?,
            val guideUrl: String? = null,
            /** The live category list could not be read, so the channels' groups are made up ("Category 5"). */
            val categoriesFailed: Boolean = false,
            /** Every live category the provider lists, in its order, with channels or not (Xtream API only). */
            val categoryNames: List<String> = emptyList(),
        ) : Result

        /** [kind]: why (M7b); [account]: what the provider said of the account, when it answered. */
        data class Failed(
            val message: String,
            val kind: RefreshFailure = RefreshFailure.UNREACHABLE,
            val account: XtreamApi.Account? = null,
        ) : Result
    }

    suspend fun load(provider: Provider): Result = when (provider.kind) {
        ProviderKind.XTREAM -> loadXtream(provider)
        ProviderKind.M3U -> loadPlaylist(provider, provider.playlistUrl(), provider.authHeaders())
            .let { it.result ?: Result.Failed(it.failure ?: GENERIC, it.kind) }
    }

    sealed interface CatalogResult {
        /** [missing]: film or series kinds whose list could not be downloaded this time. */
        data class Loaded(val catalog: Catalog, val account: XtreamApi.Account?, val missing: Set<CatalogType> = emptySet()) : CatalogResult
        /**
         * [live]: the live channels that did load, when only their category list failed. Their names are
         * made up, so they are not saved, but My channels' addresses are repaired from them.
         */
        data class Failed(
            val message: String,
            val live: List<CatalogItem> = emptyList(),
            val kind: RefreshFailure = RefreshFailure.UNREACHABLE,
            val account: XtreamApi.Account? = null,
        ) : CatalogResult
    }

    /**
     * The whole offer for the catalog cache: live channels (as [load]) plus, when the provider has the
     * Xtream API, its films and series. Films or series failing to load never fails the refresh.
     *
     * A category list that cannot be read while its titles load would save them under made-up names,
     * and a category the TV hides by its name (F4) would show (M5 slice 6). With a catalog already
     * saved ([hasSaved]) the live channels' failing fails the refresh, so the saved catalog stays; a
     * film's or series' keeps that kind as saved ([Catalog.keep]). With nothing saved the made-up
     * names stay: there is nothing better to keep.
     */
    suspend fun loadCatalog(provider: Provider, now: Long = Portable.nowMillis(), hasSaved: Boolean): CatalogResult {
        val live = when (val r = load(provider)) {
            is Result.Failed -> return CatalogResult.Failed(r.message, kind = r.kind, account = r.account)
            is Result.Loaded -> r
        }
        val liveItems = live.channels.map { ch ->
            CatalogItem(
                id = ch.sourceId ?: M3uParser.sourceIdFor(ch.url),
                name = ch.name,
                type = CatalogType.LIVE,
                group = ch.group,
                logo = ch.logoUrl,
                url = ch.url,
                headers = ch.headers,
                epgId = ch.epgId,
                num = ch.providerNumber,
            )
        }
        val used = live.channels.mapNotNullTo(HashSet()) { it.group }
        val emptyGroups = live.categoryNames.filter { it !in used }.distinct()
        if (live.categoriesFailed && hasSaved) return CatalogResult.Failed(CATEGORIES_FAILED, liveItems, account = live.account)
        val missing = mutableSetOf<CatalogType>()
        val (extra, failed) = if (provider.kind == ProviderKind.XTREAM && live.source == SOURCE_API) {
            val ua = live.channels.firstOrNull()?.headers?.get("User-Agent") ?: agentsFor(provider).first()
            loadVodAndSeries(provider, ua, missing)
        } else emptyList<CatalogItem>() to emptySet()
        val keep = if (hasSaved) failed else emptySet()
        return CatalogResult.Loaded(
            Catalog(
                provider.id, now, live.source, liveItems + extra.filter { it.type !in keep }, live.guideUrl, emptyGroups,
                groupOrder = live.categoryNames.distinct(), keep = keep,
            ),
            live.account,
            missing,
        )
    }

    /** Films and series, and the kinds whose titles loaded while their category list could not be read. */
    private suspend fun loadVodAndSeries(provider: Provider, ua: String, missing: MutableSet<CatalogType>): Pair<List<CatalogItem>, Set<CatalogType>> {
        val server = provider.url
        val user = provider.username.orEmpty()
        val pass = provider.password.orEmpty()
        val headers = mapOf("User-Agent" to ua)
        suspend fun get(url: String): String? = try {
            fetcher.get(url, headers).takeIf { it.ok }?.body
        } catch (e: IOException) { null }
        val failed = mutableSetOf<CatalogType>()
        val films = get(XtreamApi.vodStreamsUrl(server, user, pass)).also { if (it == null) missing += CatalogType.FILM }?.let { body ->
            val cats = get(XtreamApi.vodCategoriesUrl(server, user, pass))?.let(XtreamApi::parseCategoriesOrNull)
            XtreamApi.parseVodStreams(body, cats.orEmpty()).also { if (cats == null) failed += CatalogType.FILM }
        }.orEmpty()
        val series = get(XtreamApi.seriesListUrl(server, user, pass)).also { if (it == null) missing += CatalogType.SERIES }?.let { body ->
            val cats = get(XtreamApi.seriesCategoriesUrl(server, user, pass))?.let(XtreamApi::parseCategoriesOrNull)
            XtreamApi.parseSeriesList(body, cats.orEmpty()).also { if (cats == null) failed += CatalogType.SERIES }
        }.orEmpty()
        val keepUa = ua.takeIf { it != DEFAULT_USER_AGENT }?.let { mapOf("User-Agent" to it) }.orEmpty()
        return (films + series).map { it.copy(headers = keepUa) } to failed
    }

    /** Episodes of a series, fetched on demand when a series channel is created or played. */
    suspend fun loadEpisodes(provider: Provider, seriesId: String, ua: String? = null): List<Episode>? {
        val agent = ua ?: agentsFor(provider).first()
        return try {
            fetcher.get(
                XtreamApi.seriesInfoUrl(provider.url, provider.username.orEmpty(), provider.password.orEmpty(), seriesId),
                mapOf("User-Agent" to agent),
            ).takeIf { it.ok }?.let { XtreamApi.parseSeriesEpisodes(it.body) }
        } catch (e: IOException) {
            null
        }
    }

    /** The provider's own details for a film or series (Xtream only); null when it has none. */
    suspend fun loadInfo(provider: Provider, type: CatalogType, itemId: String, ua: String? = null, now: Long = Portable.nowMillis()): FilmMeta? {
        if (provider.kind != ProviderKind.XTREAM) return null
        val user = provider.username.orEmpty(); val pass = provider.password.orEmpty()
        val url = if (type == CatalogType.SERIES) XtreamApi.seriesInfoUrl(provider.url, user, pass, itemId)
        else XtreamApi.vodInfoUrl(provider.url, user, pass, itemId)
        return try {
            fetcher.get(url, mapOf("User-Agent" to (ua ?: agentsFor(provider).first())))
                .takeIf { it.ok }?.let { XtreamApi.parseInfoMeta(it.body, itemId, type, now) }
        } catch (e: IOException) {
            null
        }
    }

    /** "Test connection": the account check alone, in plain words. */
    suspend fun test(provider: Provider): Result = when (provider.kind) {
        ProviderKind.M3U -> load(provider)
        ProviderKind.XTREAM -> {
            val user = provider.username.orEmpty()
            val pass = provider.password.orEmpty()
            if (user.isBlank() || pass.isEmpty()) Result.Failed("Enter the username and password from your provider.")
            else {
                var outcome: Result = Result.Failed(GENERIC)
                for (ua in agentsFor(provider)) {
                    val r = try {
                        fetcher.get(XtreamApi.accountUrl(provider.url, user, pass), mapOf("User-Agent" to ua))
                    } catch (e: IOException) {
                        outcome = Result.Failed(FetchErrors.forNetwork(e)); break
                    }
                    if (!r.ok) { outcome = Result.Failed(FetchErrors.forHttp(r.code), kindOf(r.code)); continue }
                    val account = XtreamApi.parseAccount(r.body)
                    if (account == null) {
                        // No API on this server: fall back to whether the playlist downloads.
                        outcome = load(provider); break
                    }
                    outcome = accountProblem(account)?.let { Result.Failed(it, failureOf(account) ?: RefreshFailure.REFUSED, account) }
                        ?: Result.Loaded(emptyList(), SOURCE_API, account)
                    break
                }
                outcome
            }
        }
    }

    private suspend fun loadXtream(provider: Provider): Result {
        val server = provider.url
        val user = provider.username.orEmpty()
        val pass = provider.password.orEmpty()
        if (user.isBlank() || pass.isEmpty()) return Result.Failed("Enter the username and password from your provider.", RefreshFailure.REFUSED)

        var failure: String? = null
        var kind = RefreshFailure.UNREACHABLE
        // The account as last read: it goes with the failure even when the channels then fail, so a
        // renewal (in use, no end date) is known though nothing else came.
        var read: XtreamApi.Account? = null
        for (ua in agentsFor(provider)) {
            val headers = mapOf("User-Agent" to ua)
            val auth = try {
                fetcher.get(XtreamApi.accountUrl(server, user, pass), headers)
            } catch (e: IOException) {
                return Result.Failed(FetchErrors.forNetwork(e), account = read) // unreachable server: a new User-Agent won't help
            }
            if (auth.ok) {
                val account = XtreamApi.parseAccount(auth.body)
                if (account != null) {
                    read = account
                    accountProblem(account)?.let { return Result.Failed(it, failureOf(account) ?: RefreshFailure.REFUSED, account) }
                    loadApiStreams(server, user, pass, account, ua)?.let { return it }
                }
            } else {
                failure = FetchErrors.forHttp(auth.code)
                kind = kindOf(auth.code)
            }
            val playlist = loadPlaylist(provider, provider.playlistUrl(), headers, ua)
            playlist.result?.let { return it }
            if (playlist.failure != null) {
                failure = playlist.failure
                // A panel that turned the TV away is not taken for one that did not answer by a playlist missing after.
                if (kind != RefreshFailure.REFUSED || playlist.kind == RefreshFailure.REFUSED) kind = playlist.kind
            }
        }
        return Result.Failed(failure ?: GENERIC, kind, read)
    }

    private suspend fun loadApiStreams(server: String, user: String, pass: String, account: XtreamApi.Account, ua: String): Result? {
        val headers = mapOf("User-Agent" to ua)
        return try {
            val streams = fetcher.get(XtreamApi.liveStreamsUrl(server, user, pass), headers)
            if (!streams.ok) return null
            // A category list that times out is a failed list, not a reason to fall back to the playlist.
            val categories = try {
                fetcher.get(XtreamApi.liveCategoriesUrl(server, user, pass), headers)
                    .takeIf { it.ok }?.let { XtreamApi.parseCategoriesOrNull(it.body) }
            } catch (e: IOException) { null }
            val channels = XtreamApi.parseLiveStreams(streams.body, server, user, pass, categories.orEmpty(), account.formats)
            if (channels.isEmpty()) null
            else Result.Loaded(
                withUserAgent(channels, ua), SOURCE_API, account, categoriesFailed = categories == null,
                categoryNames = categories?.values?.toList().orEmpty(),
            )
        } catch (e: IOException) {
            null
        }
    }

    private data class Attempt(val result: Result.Loaded?, val failure: String?, val kind: RefreshFailure = RefreshFailure.UNREACHABLE)

    private suspend fun loadPlaylist(provider: Provider, url: String, headers: Map<String, String>, ua: String? = null): Attempt {
        val agents = if (ua != null) listOf(ua) else agentsFor(provider)
        var failure: String? = null
        var kind = RefreshFailure.UNREACHABLE
        for (agent in agents) {
            val response = try {
                fetcher.get(url, headers + ("User-Agent" to agent))
            } catch (e: IOException) {
                return Attempt(null, FetchErrors.forNetwork(e))
            }
            if (!response.ok) {
                failure = FetchErrors.forHttp(response.code)
                kind = kindOf(response.code)
                continue
            }
            val channels = M3uParser.parse(response.body)
            if (channels.isEmpty()) {
                failure = "The provider answered, but not with a channel list. " +
                    if (provider.kind == ProviderKind.XTREAM) "Check the username and password." else "Check the playlist link."
                kind = RefreshFailure.UNREACHABLE
                continue
            }
            return Attempt(Result.Loaded(withUserAgent(channels, agent), "M3U playlist", null, M3uParser.guideUrl(response.body)), null)
        }
        return Attempt(null, failure, kind)
    }

    private fun withUserAgent(channels: List<Channel>, ua: String): List<Channel> =
        if (ua == DEFAULT_USER_AGENT) channels
        else channels.map { it.copy(headers = mapOf("User-Agent" to ua) + it.headers) }

    companion object {
        const val DEFAULT_USER_AGENT = "SimpleTV/0.1 (Android TV)"
        /** Recognised by most IPTV panels; used only when the provider refuses Simple TV's own name. */
        const val PLAYER_USER_AGENT = "VLC/3.0.20 LibVLC/3.0.20"
        val USER_AGENTS = listOf(DEFAULT_USER_AGENT, PLAYER_USER_AGENT)
        const val SOURCE_API = "Xtream API"

        /** A refresh whose live category list could not be read, while a catalog is saved (M5 slice 6). */
        const val CATEGORIES_FAILED = "The provider did not send its list of categories. The channels saved last time stay; the TV tries again at the next refresh."

        /** The caregiver's "Identify as" override first, then Simple TV's own name, then a player's. */
        fun agentsFor(provider: Provider): List<String> =
            (listOfNotNull(provider.userAgent?.trim()?.takeIf { it.isNotEmpty() }) + USER_AGENTS).distinct()
        private const val GENERIC = "The channel list could not be downloaded."

        /** What [failureOf] found, in the caregiver's words; the provider's word of an end comes first. */
        fun accountProblem(account: XtreamApi.Account, nowEpochSeconds: Long = Portable.nowMillis() / 1000): String? = when {
            endedStatus(account) -> "The provider says this account is ${account.status}. Contact the provider."
            pastEnd(account, nowEpochSeconds) -> "This subscription has expired. Renew it with the provider."
            !account.authenticated -> "The provider did not accept this username and password."
            !account.active -> "The provider says this account is ${account.status}. Contact the provider."
            else -> null
        }

        /** Statuses that mean the provider has ended the account (M7b, plan Q3); any other inactive one refuses. */
        private val ENDED_STATUSES = setOf("expired", "banned", "disabled")

        /** Why [account] cannot be used, by the provider's own word; null when it can. */
        fun failureOf(account: XtreamApi.Account, nowEpochSeconds: Long = Portable.nowMillis() / 1000): RefreshFailure? = when {
            // The provider's word that the account ended wins over a refusal or another status.
            endedStatus(account) || pastEnd(account, nowEpochSeconds) -> RefreshFailure.ENDED
            !account.authenticated || !account.active -> RefreshFailure.REFUSED
            else -> null
        }

        private fun endedStatus(account: XtreamApi.Account) = account.status?.trim()?.lowercase() in ENDED_STATUSES
        private fun pastEnd(account: XtreamApi.Account, now: Long) = (account.expiresAt ?: Long.MAX_VALUE) < now

        /** A panel that says 401 or 403 answered and turned the TV away; any other error did not answer. */
        private fun kindOf(code: Int) = if (code == 401 || code == 403) RefreshFailure.REFUSED else RefreshFailure.UNREACHABLE

        /** Category name -> channel count, largest first; channels without a category under "". */
        fun groups(channels: List<Channel>): List<Pair<String, Int>> =
            channels.groupingBy { it.group.orEmpty() }.eachCount().toList()
                .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
    }
}
