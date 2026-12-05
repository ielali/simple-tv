package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.CategoryChoices
import com.ielali.simpletv.data.CategoryVisibility
import com.ielali.simpletv.data.ChannelName
import com.ielali.simpletv.data.FilmMeta
import com.ielali.simpletv.data.Years
import com.ielali.simpletv.data.db.CatalogStore

/**
 * Films' and Series' data from the cache database (M5, ADR-038): each subscription's titles a page at
 * a time, never with an address. [subscriptions] are the household's, id and name. [choices] are the
 * page's shown and hidden categories (F4): hidden ones are left out of the rows, of "Added recently"
 * and of every count until [revealed] says the PIN has shown them for the session. [details] is what
 * the TV already holds about a title; nothing here asks a provider or TMDB for anything (plan Q2).
 */
class LibraryReader(
    private val store: CatalogStore,
    private val subscriptions: () -> List<Pair<String, String>>,
    private val choices: () -> CategoryChoices = { CategoryChoices() },
    private val revealed: () -> Boolean = { false },
    private val details: (provider: String, type: CatalogType, id: String) -> FilmMeta? = { _, _, _ -> null },
) : LibraryData {

    override suspend fun sources(type: CatalogType): List<LibrarySource> = subscriptions().map { (id, name) ->
        val (shown, anyHidden) = CategoryVisibility.visible(store.categoryCounts(id, type), { it.grp }, choices(), id, type, revealed())
        LibrarySource(id, name, shown.sumOf { it.count }, loaded = store.isLoaded(id), hidden = anyHidden)
    }

    override suspend fun rows(source: LibrarySource, type: CatalogType): LibraryRows {
        val (shown, anyHidden) = CategoryVisibility.visible(store.categoryCounts(source.id, type), { it.grp }, choices(), source.id, type, revealed())
        val recent = withHidden(source.id, type) { store.recentCount(source.id, type, it) }.coerceAtMost(RECENT)
        val first = if (recent > 0) listOf(LibraryRow(LibraryRowKind.RECENT, "", recent)) else emptyList()
        return LibraryRows(first + shown.map { LibraryRow(LibraryRowKind.CATEGORY, it.grp, it.count) }, anyHidden)
    }

    override suspend fun page(source: LibrarySource, type: CatalogType, row: LibraryRow, offset: Int, limit: Int): LibraryPage =
        when (row.kind) {
            LibraryRowKind.RECENT -> {
                val items = withHidden(source.id, type) { store.recent(source.id, type, it, RECENT) }
                LibraryPage(items.size, offset, items.drop(offset).take(limit).map { view(source.id, it) })
            }
            // A hidden category is never read, even asked for by name (F4).
            LibraryRowKind.CATEGORY -> if (!revealed() && CategoryVisibility.hidden(choices(), source.id, type, row.id)) {
                LibraryPage(0, offset, emptyList())
            } else {
                val (total, items) = store.categoryPage(source.id, type, row.id, offset, limit)
                LibraryPage(total, offset, items.map { view(source.id, it) })
            }
        }

    /** The categories of [provider] the TV hides now (F4): none once the PIN has shown them. */
    private suspend fun hidden(provider: String, type: CatalogType): Set<String> {
        if (revealed()) return emptySet()
        val choices = choices()
        return store.categoryCounts(provider, type).map { it.grp }.filter { CategoryVisibility.hidden(choices, provider, type, it) }.toSet()
    }

    /**
     * Runs [block] with the hidden categories and checks they are the same afterwards: a refresh that
     * brings a new hidden category between the two reads would otherwise let its titles into "Added
     * recently" (F4). A catalog lands in one transaction, so a query that saw it is followed by a read
     * that sees it too (as Search does).
     */
    private suspend fun <T> withHidden(provider: String, type: CatalogType, block: suspend (Set<String>) -> T): T {
        repeat(3) {
            val before = hidden(provider, type)
            val result = block(before)
            if (hidden(provider, type) == before) return result
        }
        error("the catalog kept changing")
    }

    private fun view(provider: String, item: CatalogItem): LibraryItem {
        val meta = details(provider, item.type, item.id)
        return LibraryItem(
            key = "item:$provider:${FilmMeta.key(item.type, item.id)}",
            type = item.type,
            providerId = provider,
            itemId = item.id,
            name = ChannelName.split(item.name).name,
            poster = item.logo?.takeIf { it.isNotBlank() } ?: meta?.poster?.takeIf { it.isNotBlank() },
            year = Years.of(item, meta),
            minutes = item.minutes?.takeIf { it > 0 },
            score = item.score ?: meta?.score,
            genres = meta?.genres.orEmpty(),
            backdrop = meta?.backdrop?.takeIf { it.isNotBlank() },
        )
    }

    companion object {
        /** How many titles "Added recently" holds. */
        const val RECENT = 50
    }
}
