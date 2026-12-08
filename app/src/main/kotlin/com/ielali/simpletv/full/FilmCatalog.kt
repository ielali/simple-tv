package com.ielali.simpletv.full

import com.ielali.simpletv.data.CatalogRepository
import com.ielali.simpletv.data.CatalogService
import com.ielali.simpletv.data.Episode
import com.ielali.simpletv.data.CategoryChoices
import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.data.MetadataService
import com.ielali.simpletv.data.ProviderRepository
import com.ielali.simpletv.data.SourceType
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.WatchFile
import com.ielali.simpletv.data.WatchPlace
import com.ielali.simpletv.data.WatchProgress
import com.ielali.simpletv.tv.SeriesData
import com.ielali.simpletv.tv.FilmInfo
import com.ielali.simpletv.tv.FilmReader
import com.ielali.simpletv.tv.LibraryItem
import com.ielali.simpletv.tv.playKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlin.coroutines.ContinuationInterceptor

/**
 * A film's or a series' details and a film's or an episode's address on this TV (M5 slices 2 and 4):
 * FilmReader over the cache database, off the main thread, with MetadataService for what the provider
 * and TMDB say (one call per title opened, kept 30 days, ADR-018). A series' episodes are read from
 * the database and asked of the provider through CatalogService, which keeps them.
 */
class FilmCatalog(
    private val providers: ProviderRepository,
    private val catalogs: CatalogRepository,
    private val meta: MetadataService,
    private val catalog: CatalogService,
    private val choices: () -> CategoryChoices,
    private val revealed: () -> Boolean,
    private val hideAdult: () -> Boolean,
    /** Where films and episodes stopped (slices 3 and 4). */
    private val places: () -> WatchFile,
) : SeriesData {

    private suspend fun reader() = FilmReader(
        catalogs.store(), providers::find, choices, revealed, hideAdult, meta::country,
        cached = meta::cached,
        details = { provider, type, id, early -> meta.details(provider, type, id, early) },
        // Nothing of a subscription its provider has ended plays (M7b, plan Q8).
        ended = { catalogs.status(it).problem()?.kind == com.ielali.simpletv.data.RefreshFailure.ENDED },
    )

    override suspend fun shown(film: LibraryItem): Boolean = withContext(Dispatchers.IO) { reader().shown(film) }

    override fun hiddenShown(): Boolean = revealed()

    override suspend fun held(film: LibraryItem): FilmInfo? = withContext(Dispatchers.IO) { reader().held(film) }

    override suspend fun fetch(film: LibraryItem, early: suspend (FilmInfo) -> Unit): FilmInfo? {
        // The provider's details are handed on where the caller runs (the screen's thread), not on this one.
        val caller = currentCoroutineContext()[ContinuationInterceptor]
        return withContext(Dispatchers.IO) {
            reader().fetch(film) { part -> if (caller != null) withContext(caller) { early(part) } else early(part) }
        }
    }

    override fun adultLocked(): Boolean = hideAdult() && !revealed()

    override fun place(film: LibraryItem): WatchPlace? = WatchProgress.place(places(), film.providerId, film.type, film.itemId)

    override suspend fun storedEpisodes(series: LibraryItem): List<Episode> = withContext(Dispatchers.IO) { reader().episodes(series) }

    override suspend fun fetchEpisodes(series: LibraryItem): List<Episode>? = catalog.fetchEpisodes(series.providerId, series.itemId)

    override fun episodePlaces(series: LibraryItem): Map<String, WatchPlace> = WatchProgress.episodes(places(), series.providerId, series.itemId)

    /**
     * The film as the engine plays it, its address built now that Play was pressed (only playback
     * reads addresses); null when the TV may not play it. It is handed to the engine and kept nowhere.
     */
    suspend fun playable(film: LibraryItem): Channel? = withContext(Dispatchers.IO) {
        reader().source(film)?.let { Channel(id = film.playKey, number = 0, name = film.name, url = it.url, type = SourceType.STREAM, headers = it.headers) }
    }
}
