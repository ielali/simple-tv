package com.ielali.simpletv.full

import com.ielali.simpletv.data.CatalogRepository
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.CategoryChoices
import com.ielali.simpletv.data.FilmMeta
import com.ielali.simpletv.data.ProviderRepository
import com.ielali.simpletv.data.WatchFile
import com.ielali.simpletv.tv.LibraryData
import com.ielali.simpletv.tv.LibraryPage
import com.ielali.simpletv.tv.LibraryReader
import com.ielali.simpletv.tv.LibraryRow
import com.ielali.simpletv.tv.LibraryRows
import com.ielali.simpletv.tv.LibrarySource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Films' and Series' data on this TV (M5): LibraryReader over the cache database once it is ready,
 * off the main thread. [details] is what the TV already holds about a title (MetadataService.cached,
 * which reads its file the first time).
 */
class LibraryCatalog(
    private val providers: ProviderRepository,
    private val catalogs: CatalogRepository,
    private val choices: () -> CategoryChoices,
    private val revealed: () -> Boolean,
    private val details: (provider: String, type: CatalogType, id: String) -> FilmMeta?,
    /** Where films stopped (slice 3): Continue watching and the posters' bars. */
    private val places: () -> WatchFile,
    /** Titles TMDB marks adult are not played now (Q8): their places are not shown. */
    private val adultLocked: () -> Boolean,
    /** Try again on State-expired (M7b): refreshes a subscription, or waits for the refresh already running. */
    private val refresh: suspend (providerId: String) -> Unit = {},
) : LibraryData {

    private suspend fun reader() =
        LibraryReader(
            catalogs.store(), { providers.current().providers.map { it.id to it.name } }, choices, revealed, details, places, adultLocked,
            problems = { catalogs.status(it).problem() },
        )

    override suspend fun retry(source: LibrarySource) = refresh(source.id)

    override suspend fun sources(type: CatalogType): List<LibrarySource> = withContext(Dispatchers.IO) { reader().sources(type) }

    override suspend fun rows(source: LibrarySource, type: CatalogType): LibraryRows = withContext(Dispatchers.IO) { reader().rows(source, type) }

    override suspend fun page(source: LibrarySource, type: CatalogType, row: LibraryRow, offset: Int, limit: Int): LibraryPage =
        withContext(Dispatchers.IO) { reader().page(source, type, row, offset, limit) }
}
