package com.ielali.simpletv.data.db

import com.ielali.simpletv.data.Catalog
import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogQuery
import com.ielali.simpletv.data.CatalogSort
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.Episode
import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.data.FilmMeta
import com.ielali.simpletv.data.PlaylistSpec
import com.ielali.simpletv.data.SearchText

/**
 * The page's and the film channels' catalog questions, answered from the database (ADR-038) with the
 * same answers CatalogQuery and PlaylistQueue give for a whole catalog in memory. SQL picks the rows a
 * question can concern; the existing Kotlin rules then run on just those, so the rules live in one place.
 */
class CatalogStore(private val dao: CatalogDao) {

    suspend fun isLoaded(provider: String): Boolean = dao.info(provider) != null

    /** As CatalogQuery.categories; null when the catalog was never loaded. */
    suspend fun categories(provider: String, type: CatalogType): List<CatalogQuery.Category>? {
        if (!isLoaded(provider)) return null
        return CatalogQuery.fromCounts(dao.categories(provider, type).associate { it.grp to it.count })
    }

    /** As CatalogQuery.items over the whole catalog. */
    suspend fun items(
        provider: String,
        type: CatalogType,
        category: String?,
        q: String?,
        offset: Int,
        limit: Int,
        lineup: List<Channel>,
        details: (CatalogItem) -> FilmMeta? = { null },
        country: String = "",
        minYear: Int? = null,
        maxYear: Int? = null,
        sort: CatalogSort.Key? = null,
        certOrder: (CatalogItem, FilmMeta?) -> Int? = { _, _ -> null },
    ): CatalogQuery.Page {
        val filter = CatalogFilter(type, group = category, words = CatalogQuery.words(q))
        val order = sqlOrder(sort)
        if (order != null && minYear == null && maxYear == null) {
            // Nothing to work out from film details: SQL counts, sorts and pages.
            val (total, page) = dao.page(provider, filter, offset, limit.coerceIn(1, CatalogQuery.MAX_LIMIT), order)
            val inLineup = CatalogQuery.lineupNumbers(lineup, provider)
            return CatalogQuery.Page(total = total, offset = page.first, items = page.second.map { CatalogQuery.view(it, inLineup, details(it), country) })
        }
        // Years, scores and ratings can come from film details the TV fetched (MetadataService, kept
        // as JSON), so those sorts and the year range still run in Kotlin over the matching rows.
        val rows = dao.find(provider, filter)
        return CatalogQuery.items(
            Catalog(provider, 0, "", rows), type, category, q, offset, limit, lineup, provider,
            details, country, minYear, maxYear, sort, certOrder,
        )
    }

    private fun sqlOrder(sort: CatalogSort.Key?): CatalogOrder? = when (sort) {
        null -> CatalogOrder.PROVIDER
        CatalogSort.Key.NAME -> CatalogOrder.NAME
        CatalogSort.Key.ADDED -> CatalogOrder.ADDED
        else -> null
    }

    /**
     * The films a film channel can draw from, with their addresses, as a catalog PlaylistQueue reads
     * as it read the whole one; null when the catalog was never loaded.
     */
    suspend fun filmsFor(spec: PlaylistSpec, withSources: Boolean = true): Catalog? {
        val info = dao.info(spec.providerId) ?: return null
        val filter = if (spec.titles.isNotEmpty()) {
            CatalogFilter(CatalogType.FILM, ids = spec.titles.toSet())
        } else {
            CatalogFilter(CatalogType.FILM, groups = spec.categories.toSet())
        }
        val items = if (withSources) dao.findPlayable(spec.providerId, filter) else dao.find(spec.providerId, filter)
        return Catalog(info.provider, info.loadedAt, info.source, items, info.guideUrl)
    }

    /** Live channels of [provider] with one of [ids] or in one of [groups], with addresses, in the provider's order. */
    suspend fun live(provider: String, ids: Set<String>, groups: Set<String>): List<CatalogItem> =
        dao.findPlayable(provider, CatalogFilter(CatalogType.LIVE, groups = groups, ids = ids))

    suspend fun item(provider: String, type: CatalogType, id: String): CatalogItem? = dao.item(provider, type, id)

    /**
     * Every listing of [id], in the provider's order, without addresses: one title can be listed in
     * several categories, and which of them the TV shows is the caller's to say (F4).
     */
    suspend fun listings(provider: String, type: CatalogType, id: String): List<CatalogItem> =
        dao.rows(provider, type, id).map { it.toItem(null) }

    /** [listings] of several titles in one read, by id; a title not in the catalog has none. */
    suspend fun listings(provider: String, type: CatalogType, ids: List<String>): Map<String, List<CatalogItem>> =
        if (ids.isEmpty()) emptyMap() else dao.rowsOf(provider, type, ids).map { it.toItem(null) }.groupBy { it.id }

    /**
     * The headers [id]'s first listing is asked for with, without its address: what the provider's
     * details call needs of a title's source (the User-Agent the provider accepted).
     */
    suspend fun headers(provider: String, type: CatalogType, id: String): Map<String, String> =
        CatalogRows.headers(dao.headersOf(provider, type, id))

    /** A series' episodes as the TV keeps them, in the provider's order; none when never fetched. */
    suspend fun episodes(provider: String, series: String): List<Episode> = dao.episodes(provider, series)

    /** As [listings], each with its address: for playback only (ADR-038). */
    suspend fun playableListings(provider: String, type: CatalogType, id: String): List<CatalogItem> = dao.playable(provider, type, id)

    /**
     * Live TV's categories in the provider's own order (not by size, as the page lists them); "" is "No
     * category". Then the ones the provider lists with no channels, with a count of 0 (State-empty).
     */
    suspend fun liveCategories(provider: String): List<CategoryCount> {
        val counted = dao.categories(provider, CatalogType.LIVE)
        val names = counted.mapTo(HashSet()) { it.grp }
        val empty = dao.emptyCategories(provider, CatalogType.LIVE).filter { names.add(it.name) }
        if (empty.isEmpty()) return counted
        // Each goes back after the category it follows in the provider's list, the first ones first.
        val after = empty.groupBy { it.after?.takeIf { a -> a in names } }
        fun zero(rows: List<EmptyCategoryRow>?) = rows.orEmpty().map { CategoryCount(it.name, 0, Int.MAX_VALUE) }
        return zero(after[null]) + counted.flatMap { listOf(it) + zero(after[it.grp]) }
    }

    /** One page of a live category ([group] "" is "No category") whose names hold every word of [q], without addresses. */
    suspend fun livePage(provider: String, group: String, q: String, offset: Int, limit: Int): Pair<Int, List<CatalogItem>> {
        val (total, page) = dao.page(provider, CatalogFilter(CatalogType.LIVE, group = group, words = CatalogQuery.words(q)), offset, limit, CatalogOrder.PROVIDER)
        return total to page.second
    }

    /**
     * Full mode's Search: one page of items whose names hold every word of [q], across [providers]
     * and [types], leaving out [hidden] categories; the total and the page, without addresses.
     */
    suspend fun search(
        q: String,
        providers: Collection<String>,
        types: Collection<CatalogType>,
        hidden: List<HiddenGroups>,
        offset: Int,
        limit: Int,
    ): Pair<Int, List<Found>> {
        val words = CatalogQuery.words(q).map(SearchText::fold).filter { it.isNotEmpty() }
        if (words.isEmpty()) return 0 to emptyList()
        val (total, rows) = dao.search(SearchFilter(words, providers, types, hidden), offset, limit.coerceIn(1, CatalogQuery.MAX_LIMIT))
        return total to rows.map { Found(it.provider, it.toItem(null)) }
    }

    /** How many items of each type [search] finds over every type. */
    suspend fun searchCounts(q: String, providers: Collection<String>, hidden: List<HiddenGroups>): Map<CatalogType, Int> {
        val words = CatalogQuery.words(q).map(SearchText::fold).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyMap()
        return dao.searchCounts(SearchFilter(words, providers, CatalogType.entries, hidden)).associate { it.type to it.count }
    }

    /**
     * Films' and Series' rows (M5): one page of a category ([group] "" is "No category") in the
     * provider's order and the total it comes from, without addresses.
     */
    suspend fun categoryPage(provider: String, type: CatalogType, group: String, offset: Int, limit: Int): Pair<Int, List<CatalogItem>> {
        val (total, page) = dao.page(provider, CatalogFilter(type, group = group), offset, limit, CatalogOrder.PROVIDER)
        return total to page.second
    }

    /**
     * "Added recently": the [limit] items of [type] the provider added last, newest first, leaving out
     * the categories in [without] and items it gave no date. Without addresses.
     */
    suspend fun recent(provider: String, type: CatalogType, without: Collection<String>, limit: Int): List<CatalogItem> =
        dao.find(provider, CatalogFilter(type, without = without, dated = true), 0, limit, CatalogOrder.ADDED)

    /** How many items [recent] chooses from. */
    suspend fun recentCount(provider: String, type: CatalogType, without: Collection<String>): Int =
        dao.count(provider, CatalogFilter(type, without = without, dated = true))

    /** Every category of [provider]'s catalog of [type], with its count; "" is "No category". */
    suspend fun categoryCounts(provider: String, type: CatalogType): List<CategoryCount> = dao.categories(provider, type)

    suspend fun liveIds(provider: String): Set<String>? = if (isLoaded(provider)) dao.liveIds(provider).toHashSet() else null
}
