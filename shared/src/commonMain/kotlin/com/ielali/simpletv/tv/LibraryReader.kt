package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.CategoryChoices
import com.ielali.simpletv.data.CategoryVisibility
import com.ielali.simpletv.data.ChannelName
import com.ielali.simpletv.data.FilmMeta
import com.ielali.simpletv.data.WatchFile
import com.ielali.simpletv.data.WatchProgress
import com.ielali.simpletv.data.Years
import com.ielali.simpletv.data.db.CatalogStore

/**
 * Films' and Series' data from the cache database (M5, ADR-038): each subscription's titles a page at
 * a time, never with an address. [subscriptions] are the household's, id and name. [choices] are the
 * page's shown and hidden categories (F4): hidden ones are left out of the rows, of "Added recently"
 * and of every count until [revealed] says the PIN has shown them for the session. [details] is what
 * the TV already holds about a title; nothing here asks a provider or TMDB for anything (plan Q2).
 * [places] is where titles stopped (slice 3): Continue watching, across every subscription (Q1).
 * [adultLocked] says titles TMDB marks adult are not played now (Q8): theirs leave Continue watching
 * and show no place.
 */
class LibraryReader(
    private val store: CatalogStore,
    private val subscriptions: () -> List<Pair<String, String>>,
    private val choices: () -> CategoryChoices = { CategoryChoices() },
    private val revealed: () -> Boolean = { false },
    private val details: (provider: String, type: CatalogType, id: String) -> FilmMeta? = { _, _, _ -> null },
    private val places: () -> WatchFile = { WatchFile() },
    private val adultLocked: () -> Boolean = { false },
) : LibraryData {

    override suspend fun sources(type: CatalogType): List<LibrarySource> = subscriptions().map { (id, name) ->
        val (shown, anyHidden) = CategoryVisibility.visible(store.categoryCounts(id, type), { it.grp }, choices(), id, type, revealed())
        LibrarySource(id, name, shown.sumOf { it.count }, loaded = store.isLoaded(id), hidden = anyHidden)
    }

    override suspend fun rows(source: LibrarySource, type: CatalogType): LibraryRows {
        val all = store.categoryCounts(source.id, type)
        val (shown, anyHidden) = CategoryVisibility.visible(all, { it.grp }, choices(), source.id, type, revealed())
        // A refresh landing between the two reads can only make this count too high for a moment,
        // never show a title: the row's page says how many there really are.
        val recent = store.recentCount(source.id, type, all.map { it.grp } - shown.map { it.grp }.toSet()).coerceAtMost(RECENT)
        val going = continuing(type).size
        val first = listOfNotNull(
            LibraryRow(LibraryRowKind.CONTINUE, "", going).takeIf { going > 0 },
            LibraryRow(LibraryRowKind.RECENT, "", recent).takeIf { recent > 0 },
        )
        return LibraryRows(first + shown.map { LibraryRow(LibraryRowKind.CATEGORY, it.grp, it.count) }, anyHidden)
    }

    override suspend fun page(source: LibrarySource, type: CatalogType, row: LibraryRow, offset: Int, limit: Int): LibraryPage =
        when (row.kind) {
            LibraryRowKind.CONTINUE -> {
                val items = continuing(type)
                LibraryPage(items.size, offset, items.drop(offset).take(limit))
            }
            LibraryRowKind.RECENT -> {
                val without = store.categoryCounts(source.id, type).map { it.grp }.filter { concealed(source.id, type, it) }
                // Left out in the query, so the row still fills with shown titles, and again by each
                // title's own category once read: a refresh or a choice on the page may hide a
                // category between the two reads, and its titles must not get in (F4).
                val items = store.recent(source.id, type, without, RECENT).filterNot { concealed(source.id, type, it.group.orEmpty()) }
                LibraryPage(items.size, offset, items.drop(offset).take(limit).map { view(source.id, it) })
            }
            // A hidden category is never read, even asked for by name (F4).
            LibraryRowKind.CATEGORY -> if (concealed(source.id, type, row.id)) {
                LibraryPage(0, offset, emptyList())
            } else {
                val (total, items) = store.categoryPage(source.id, type, row.id, offset, limit)
                LibraryPage(total, offset, items.map { view(source.id, it) })
            }
        }

    /**
     * The first [WatchProgress.ROW] titles of [type] stopped part way, newest first, in any subscription
     * still on the TV: each as listed in a category the TV shows now (F4), none that has left its
     * catalog and none locked as adult. Those left out do not take a seat: the row fills from older ones.
     */
    private suspend fun continuing(type: CatalogType): List<LibraryItem> {
        val subscriptions = subscriptions().map { it.first }.toSet()
        val out = ArrayList<LibraryItem>()
        for (p in WatchProgress.resumable(places(), type)) {
            if (out.size >= WatchProgress.ROW) break
            if (p.provider !in subscriptions || locked(p.provider, type, p.id)) continue
            val item = store.listings(p.provider, type, p.id).firstOrNull { !concealed(p.provider, type, it.group.orEmpty()) } ?: continue
            out += view(p.provider, item)
        }
        return out
    }

    /** TMDB marks the title adult and such titles are not played now (Q8): its place is not shown. */
    private fun locked(provider: String, type: CatalogType, id: String): Boolean =
        adultLocked() && details(provider, type, id)?.adult == true

    /** Whether the TV hides category [group] now (F4): never once the PIN has shown hidden ones. */
    private fun concealed(provider: String, type: CatalogType, group: String): Boolean =
        !revealed() && CategoryVisibility.hidden(choices(), provider, type, group)

    private fun view(provider: String, item: CatalogItem): LibraryItem {
        val meta = details(provider, item.type, item.id)
        val place = WatchProgress.place(places(), provider, item.type, item.id).takeUnless { meta?.adult == true && adultLocked() }
        return LibraryItem(
            key = "item:$provider:${FilmMeta.key(item.type, item.id)}",
            type = item.type,
            providerId = provider,
            itemId = item.id,
            name = ChannelName.split(item.name).name,
            poster = item.logo?.takeIf { it.isNotBlank() } ?: meta?.poster?.takeIf { it.isNotBlank() },
            year = Years.of(item, meta),
            minutes = (item.minutes ?: meta?.minutes)?.takeIf { it > 0 },
            score = item.score ?: meta?.score,
            genres = meta?.genres.orEmpty(),
            backdrop = meta?.backdrop?.takeIf { it.isNotBlank() },
            resumeMs = WatchProgress.resumeAt(place),
            percent = WatchProgress.percent(place),
        )
    }

    companion object {
        /** How many titles "Added recently" holds. */
        const val RECENT = 50
    }
}
