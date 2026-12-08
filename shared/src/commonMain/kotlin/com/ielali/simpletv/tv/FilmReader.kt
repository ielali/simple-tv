package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogStatus
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.RefreshFailure
import com.ielali.simpletv.data.CategoryChoices
import com.ielali.simpletv.data.CategoryVisibility
import com.ielali.simpletv.data.Episode
import com.ielali.simpletv.data.FilmMeta
import com.ielali.simpletv.data.M3uParser
import com.ielali.simpletv.data.Provider
import com.ielali.simpletv.data.ProviderKind
import com.ielali.simpletv.data.RatingRules
import com.ielali.simpletv.data.TextClean
import com.ielali.simpletv.data.XtreamApi
import com.ielali.simpletv.data.Years
import com.ielali.simpletv.data.db.CatalogStore
import com.ielali.simpletv.youtube.YouTubeEmbed

/**
 * A film's address and the headers to ask for it with. Built when Play is pressed and handed to the
 * player: never kept, logged or sent to the page. Not a data class, so printing one prints neither.
 */
class FilmSource(val url: String, val headers: Map<String, String>) {
    override fun toString() = "FilmSource"
}

/**
 * A film's or a series' details, and a film's or an episode's address, read from the cache database
 * (M5 slices 2 and 4, ADR-038). A title in a hidden category is neither shown nor played until the PIN
 * shows hidden categories (F4), and a title TMDB marks adult is not played while "never play adult
 * titles" is on (plan Q8). An episode goes by its series'.
 *
 * A provider may list one film in several categories: the film is the TV's to show when any of its
 * listings is in a category it shows, and that listing is the one read and played. Its details are
 * read without its address, which only Play reads.
 *
 * [cached] is what the TV already holds about a title, [details] the call that asks the provider and
 * TMDB (MetadataService: one call per title, kept 30 days); its last argument hears the provider's
 * own details while TMDB is still to answer.
 */
class FilmReader(
    private val store: CatalogStore,
    private val provider: (String) -> Provider?,
    private val choices: () -> CategoryChoices = { CategoryChoices() },
    private val revealed: () -> Boolean = { false },
    private val hideAdult: () -> Boolean = { true },
    /** The household's rating country (RatingRules.country). */
    private val country: () -> String = { "US" },
    private val cached: (provider: String, type: CatalogType, id: String) -> FilmMeta? = { _, _, _ -> null },
    private val details: suspend (provider: String, type: CatalogType, id: String, early: suspend (FilmMeta) -> Unit) -> FilmMeta? =
        { _, _, _, _ -> null },
    /**
     * Each subscription's refresh status (M7b, plan Q8): nothing of one its provider has ended plays,
     * opened from Films, Series, Continue watching or Search alike.
     */
    private val status: (provider: String) -> CatalogStatus,
) : FilmDetailsData {

    private fun ended(provider: String): Boolean = status(provider).problem()?.kind == RefreshFailure.ENDED

    /** Whether the TV hides category [group] of [provider]'s [type] now (F4): never once the PIN has shown hidden ones. */
    private fun concealed(provider: String, type: CatalogType, group: String): Boolean =
        !revealed() && CategoryVisibility.hidden(choices(), provider, type, group)

    /**
     * The film or series as the catalog lists it now, in a category the TV shows, without its address;
     * null when the TV may not show it.
     */
    private suspend fun listing(film: LibraryItem): CatalogItem? {
        if (provider(film.providerId) == null || !titled(film.type)) return null
        return store.listings(film.providerId, film.type, film.itemId).firstOrNull { !concealed(film.providerId, film.type, it.group.orEmpty()) }
    }

    private fun titled(type: CatalogType) = type == CatalogType.FILM || type == CatalogType.SERIES

    override suspend fun shown(film: LibraryItem): Boolean = listing(film) != null

    override fun hiddenShown(): Boolean = revealed()

    override suspend fun held(film: LibraryItem): FilmInfo? =
        listing(film)?.let { info(it, cached(film.providerId, film.type, film.itemId)) }

    override suspend fun fetch(film: LibraryItem, early: suspend (FilmInfo) -> Unit): FilmInfo? {
        val item = listing(film) ?: return null
        return details(film.providerId, film.type, film.itemId) { part -> early(info(item, part)) }?.let { info(item, it) }
    }

    /** A series' episodes the TV holds, while it may show the series; none otherwise. */
    suspend fun episodes(series: LibraryItem): List<Episode> =
        if (series.type == CatalogType.SERIES && listing(series) != null) store.episodes(series.providerId, series.itemId) else emptyList()

    override fun adultLocked(): Boolean = hideAdult() && !revealed()

    /**
     * The film's address, built now: its own (a playlist's film), else the subscription's (Xtream).
     * Null when there is nothing the TV may play: gone, hidden, locked as adult, or no film address.
     */
    suspend fun source(film: LibraryItem): FilmSource? {
        if (film.episode != null) return episodeSource(film)
        if (film.type != CatalogType.FILM) return null
        val from = provider(film.providerId)?.takeIf { !ended(it.id) } ?: return null
        // The same listing the details showed, now with its address.
        val item = store.playableListings(from.id, CatalogType.FILM, film.itemId).firstOrNull { !concealed(from.id, CatalogType.FILM, it.group.orEmpty()) } ?: return null
        if (adultLocked() && cached(from.id, CatalogType.FILM, item.id)?.adult == true) return null
        val url = item.url?.takeIf { it.isNotBlank() } ?: when (from.kind) {
            ProviderKind.XTREAM -> XtreamApi.movieUrl(from.url, from.username.orEmpty(), from.password.orEmpty(), item.id, item.ext.orEmpty())
            ProviderKind.M3U -> return null
        }
        // A YouTube entry in a playlist is never played as a stream (A4).
        if (M3uParser.isYouTube(url)) return null
        return FilmSource(url, from.authHeaders() + item.headers)
    }

    /**
     * An episode's address (an Xtream subscription's), built now: null when its series may not be shown
     * or played now, or the TV no longer holds the episode. Asked with the series' headers, as Simple
     * mode's series channels are.
     */
    private suspend fun episodeSource(ep: LibraryItem): FilmSource? {
        val tag = ep.episode ?: return null
        val from = provider(ep.providerId)?.takeIf { !ended(it.id) } ?: return null
        if (ep.type != CatalogType.SERIES || from.kind != ProviderKind.XTREAM) return null
        if (listing(ep) == null) return null
        if (adultLocked() && cached(from.id, CatalogType.SERIES, ep.itemId)?.adult == true) return null
        val e = store.episodes(from.id, ep.itemId).firstOrNull { it.id == tag.id } ?: return null
        val url = XtreamApi.episodeUrl(from.url, from.username.orEmpty(), from.password.orEmpty(), e.id, e.ext.orEmpty())
        return FilmSource(url, from.authHeaders() + store.headers(from.id, CatalogType.SERIES, ep.itemId))
    }

    /** The catalog's own facts first, as on the poster's row (LibraryReader); the details fill the rest. */
    private fun info(item: CatalogItem, meta: FilmMeta?) = FilmInfo(
        plot = TextClean.guideText(meta?.plot),
        genres = meta?.genres.orEmpty().map(TextClean::name).filter { it.isNotEmpty() },
        cast = meta?.cast.orEmpty().map(TextClean::name).filter { it.isNotEmpty() },
        director = meta?.director?.let(TextClean::name)?.takeIf { it.isNotEmpty() },
        rating = RatingRules.certOf(meta, country()) ?: meta?.providerRating?.trim()?.takeIf { it.isNotEmpty() },
        year = Years.of(item, meta),
        minutes = (item.minutes ?: meta?.minutes)?.takeIf { it > 0 },
        score = item.score ?: meta?.score,
        poster = item.logo?.takeIf { it.isNotBlank() } ?: meta?.poster?.takeIf { it.isNotBlank() },
        backdrop = meta?.backdrop?.takeIf { it.isNotBlank() },
        adult = meta?.adult == true,
        // A YouTube video id only: anything else never becomes a Trailer button (A4).
        trailer = meta?.trailer?.let { (YouTubeEmbed.parse(it) as? YouTubeEmbed.Target.Video)?.id },
    )
}
