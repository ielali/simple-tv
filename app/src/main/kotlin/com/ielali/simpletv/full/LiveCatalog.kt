package com.ielali.simpletv.full

import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogRepository
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.CategoryChoices
import com.ielali.simpletv.data.CategoryVisibility
import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.data.ChannelList
import com.ielali.simpletv.data.ChannelName
import com.ielali.simpletv.data.MyChannelsEdit
import com.ielali.simpletv.data.ProviderImport
import com.ielali.simpletv.data.M3uParser
import com.ielali.simpletv.data.ProviderRepository
import com.ielali.simpletv.data.SourceType
import com.ielali.simpletv.data.playsOnSimpleTv
import com.ielali.simpletv.data.db.CategoryCount
import com.ielali.simpletv.data.db.HiddenGroups
import com.ielali.simpletv.tv.SearchData
import com.ielali.simpletv.tv.SearchHit
import com.ielali.simpletv.tv.SearchPage
import com.ielali.simpletv.tv.CategoryKind
import com.ielali.simpletv.tv.LiveCategory
import com.ielali.simpletv.tv.LiveChannel
import com.ielali.simpletv.tv.LiveData
import com.ielali.simpletv.tv.LivePage
import com.ielali.simpletv.tv.LiveSource
import com.ielali.simpletv.tv.SourceKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Live TV's data (ADR-038): My channels from the lineup, everything else a page at a time from the
 * cache database, never with an address. [lineup] is My channels by number; [logo] finds a logo the
 * TV looked up for a lineup channel that has none (ADR-027). [save] changes My channels in one step
 * (ChannelRepository.update), the file the page and Simple mode use. [choices] are the page's
 * shown and hidden categories (F4); hidden ones are left out of counts and lists, and the source is
 * marked as hiding some, until [revealed] says the PIN has shown them for the session.
 *
 * It also answers Search (M4): every subscription's live channels, films and series by name, hidden
 * categories left out the same way.
 */
class LiveCatalog(
    private val lineup: () -> List<Channel>,
    private val save: suspend ((ChannelList) -> ChannelList) -> ChannelList = { error("read-only") },
    private val providers: ProviderRepository,
    private val catalogs: CatalogRepository,
    private val logo: (Channel) -> String? = { null },
    private val choices: () -> CategoryChoices = { CategoryChoices() },
    private val revealed: () -> Boolean = { false },
    /** Where films stopped (slice 3): a film result says how much of it was watched. */
    private val places: () -> com.ielali.simpletv.data.WatchFile = { com.ielali.simpletv.data.WatchFile() },
    /** A title TMDB marks adult while such titles are not played (Q8): its result shows no percent. */
    private val adultLocked: (provider: String, type: CatalogType, id: String) -> Boolean = { _, _, _ -> false },
) : LiveData, SearchData {

    private fun visible(provider: String, cats: List<CategoryCount>) =
        CategoryVisibility.visible(cats, { it.grp }, choices(), provider, CatalogType.LIVE, revealed())

    override suspend fun mine(): List<LiveChannel> = lineup().sortedBy { it.number }.map { mineView(it, numbered = true) }

    override suspend fun sources(): List<LiveSource> = withContext(Dispatchers.IO) {
        val channels = lineup()
        val store = catalogs.store()
        buildList {
            add(LiveSource(MINE, SourceKind.MINE, "", channels.size))
            for (p in providers.current().providers) {
                val (cats, anyHidden) = visible(p.id, store.liveCategories(p.id))
                add(
                    LiveSource(
                        p.id, SourceKind.SUBSCRIPTION, p.name, cats.sumOf { it.count }, cats.size,
                        offline = !catalogs.status(p.id).ok, hidden = anyHidden,
                    ),
                )
            }
            val yt = channels.count { it.type == SourceType.YOUTUBE }
            // Named on screen in the TV's language (A3).
            if (yt > 0) add(LiveSource(YOUTUBE, SourceKind.YOUTUBE, "", yt))
        }
    }

    override suspend fun categories(source: LiveSource): List<LiveCategory> = withContext(Dispatchers.IO) {
        val channels = lineup()
        val mine = LiveCategory(MINE, "", channels.size, CategoryKind.MINE)
        when (source.kind) {
            SourceKind.MINE -> listOf(mine)
            // The YouTube source opens on its own channels; My channels is a source of its own.
            SourceKind.YOUTUBE -> listOf(LiveCategory(YOUTUBE, "", channels.count { it.type == SourceType.YOUTUBE }, CategoryKind.YOUTUBE))
            SourceKind.SUBSCRIPTION ->
                listOf(mine) + visible(source.id, catalogs.store().liveCategories(source.id)).first.map { LiveCategory(it.grp, it.grp, it.count) }
        }
    }

    override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int): LivePage =
        withContext(Dispatchers.IO) {
            when (category.kind) {
                CategoryKind.MINE, CategoryKind.YOUTUBE -> {
                    val words = filter.lowercase().split(' ').filter { it.isNotEmpty() }
                    val list = lineup().sortedBy { it.number }
                        .filter { category.kind == CategoryKind.MINE || it.type == SourceType.YOUTUBE }
                        .filter { ch -> words.all { ch.name.lowercase().contains(it) } }
                    LivePage(list.size, offset, list.drop(offset).take(limit).map { mineView(it, numbered = category.kind == CategoryKind.MINE) })
                }
                // Search's live results, as full screen's up and down read them.
                CategoryKind.SEARCH -> {
                    val page = find(filter, CatalogType.LIVE, offset, limit)
                    LivePage(page.total, offset, page.items.map { LiveChannel(it.key, it.name, it.chips, logo = it.logo, providerId = it.providerId, itemId = it.itemId) })
                }
                CategoryKind.GROUP -> {
                    // A hidden category is never read, even asked for by name (F4).
                    if (!revealed() && CategoryVisibility.hidden(choices(), source.id, CatalogType.LIVE, category.id)) return@withContext LivePage(0, offset, emptyList())
                    val (total, items) = catalogs.store().livePage(source.id, category.id, filter, offset, limit)
                    val inLineup = lineup().filter { it.providerId == source.id && it.sourceId != null }.associateBy { it.sourceId!! }
                    LivePage(total, offset, items.map { item -> inLineup[item.id]?.let { mineView(it, numbered = false) } ?: itemView(source.id, item) })
                }
            }
        }

    private fun mineView(ch: Channel, numbered: Boolean): LiveChannel {
        val parts = ChannelName.split(ch.name)
        return LiveChannel(
            key = lineupKey(ch.id), name = parts.name, chips = parts.chips, number = ch.number.takeIf { numbered },
            logo = ch.logoUrl?.takeIf { it.isNotBlank() } ?: logo(ch), lineupId = ch.id, providerId = ch.providerId,
            itemId = ch.sourceId, youtube = ch.type == SourceType.YOUTUBE,
            queue = ch.playlist != null && ch.playsOnSimpleTv, rawName = ch.name, epgId = ch.epgId,
        )
    }

    private fun itemView(provider: String, item: CatalogItem): LiveChannel {
        val parts = ChannelName.split(item.name)
        return LiveChannel(
            key = "item:$provider:${item.id}", name = parts.name, chips = parts.chips,
            logo = item.logo?.takeIf { it.isNotBlank() }, providerId = provider, itemId = item.id,
            rawName = item.name, epgId = item.epgId,
        )
    }

    /**
     * Adds a subscription's channel as the page's "add to lineup" does (ProviderImport): the next free
     * number, the subscription's sign-in with every request. A channel already in My channels keeps its number.
     */
    override suspend fun shown(channel: LiveChannel): Boolean = withContext(Dispatchers.IO) {
        if (channel.lineupId != null || revealed()) return@withContext true
        val provider = channel.providerId ?: return@withContext true
        val id = channel.itemId ?: return@withContext true
        val item = catalogs.item(provider, CatalogType.LIVE, id) ?: return@withContext true
        !CategoryVisibility.hidden(choices(), provider, CatalogType.LIVE, item.group.orEmpty())
    }

    override suspend fun add(channel: LiveChannel): Int? = withContext(Dispatchers.IO) {
        channel.lineupId?.let { id -> return@withContext lineup().firstOrNull { it.id == id }?.number }
        val provider = channel.providerId?.let(providers::find) ?: return@withContext null
        val id = channel.itemId ?: return@withContext null
        if (!catalogs.isLoaded(provider.id)) return@withContext null
        val items = catalogs.store().live(provider.id, setOf(id), emptySet())
        if (items.isEmpty()) return@withContext null
        // Nothing from a hidden category joins My channels from the TV (F4); the page can still add it.
        if (!revealed() && items.any { CategoryVisibility.hidden(choices(), provider.id, CatalogType.LIVE, it.group.orEmpty()) }) return@withContext null
        var number: Int? = null
        save { list ->
            // No number past 9999: the page would refuse the list (ContentRoutes).
            if (!MyChannelsEdit.canAdd(list.channels.map { it.number })) return@save list
            val merged = ProviderImport.merge(list.channels, ProviderImport.fromCatalog(items), provider)
            number = merged.numbers.firstOrNull()
                ?: list.channels.firstOrNull { it.providerId == provider.id && it.sourceId == id }?.number
            list.copy(channels = merged.channels)
        }
        number
    }

    override suspend fun remove(channel: LiveChannel) {
        val id = channel.lineupId ?: return
        withContext(Dispatchers.IO) { save { it.copy(channels = MyChannelsEdit.remove(it.channels, id)) } }
    }

    override suspend fun move(channel: LiveChannel, after: LiveChannel?) {
        val id = channel.lineupId ?: return
        withContext(Dispatchers.IO) { save { it.copy(channels = MyChannelsEdit.moveAfter(it.channels, id, after?.lineupId)) } }
    }

    /**
     * The channel to play for [live]: the lineup's own, or a subscription's channel read with its address
     * (only playback reads addresses); null when it is gone.
     */
    suspend fun playable(live: LiveChannel): Channel? = withContext(Dispatchers.IO) {
        live.lineupId?.let { id -> lineup().firstOrNull { it.id == id } }
            ?: run {
                val provider = live.providerId?.let(providers::find) ?: return@run null
                val id = live.itemId ?: return@run null
                val item = catalogs.item(provider.id, CatalogType.LIVE, id) ?: return@run null
                // A hidden category's channel never plays from the TV's lists (F4).
                if (!revealed() && CategoryVisibility.hidden(choices(), provider.id, CatalogType.LIVE, item.group.orEmpty())) return@run null
                val url = item.url ?: return@run null
                // As the lineup and the page's Play on TV do: the subscription's sign-in goes with every
                // request, and a YouTube entry in a playlist is never played as a stream (A4).
                Channel(
                    id = live.key, number = 0, name = item.name, url = url, logoUrl = item.logo, group = item.group,
                    type = if (M3uParser.isYouTube(url)) SourceType.YOUTUBE else SourceType.STREAM,
                    headers = provider.authHeaders() + item.headers, providerId = provider.id, sourceId = item.id, epgId = item.epgId,
                )
            }
    }

    /** Each subscription's categories the TV hides now (F4): none once the PIN has shown them. */
    private suspend fun hiddenGroups(ids: List<String>): List<HiddenGroups> {
        if (revealed()) return emptyList()
        val store = catalogs.store()
        val choices = choices()
        return ids.flatMap { p ->
            CatalogType.entries.mapNotNull { type ->
                val groups = store.categoryCounts(p, type).map { it.grp }.filter { CategoryVisibility.hidden(choices, p, type, it) }
                groups.takeIf { it.isNotEmpty() }?.let { HiddenGroups(p, type, it) }
            }
        }
    }

    /**
     * Runs [block] with the hidden categories and checks they are the same afterwards: a refresh that
     * brings a new hidden category between the two reads would otherwise let its items through (F4).
     * A catalog lands in one transaction, so a query that saw it is followed by a read that sees it too.
     */
    private suspend fun <T> withHidden(ids: List<String>, block: suspend (List<HiddenGroups>) -> T): T {
        repeat(3) {
            val before = hiddenGroups(ids)
            val result = block(before)
            if (hiddenGroups(ids) == before) return result
        }
        error("the catalogs kept changing")
    }

    override suspend fun counts(query: String): Map<CatalogType, Int> = withContext(Dispatchers.IO) {
        val ids = providers.current().providers.map { it.id }
        withHidden(ids) { catalogs.store().searchCounts(query, ids, it) }
    }

    override suspend fun find(query: String, type: CatalogType?, offset: Int, limit: Int): SearchPage = withContext(Dispatchers.IO) {
        val ids = providers.current().providers.map { it.id }
        val (total, found) = withHidden(ids) { catalogs.store().search(query, ids, type?.let(::listOf) ?: CatalogType.entries, it, offset, limit) }
        val watched = places()
        SearchPage(
            total,
            found.map { (provider, item) ->
                val parts = ChannelName.split(item.name)
                SearchHit(
                    key = "item:$provider:${item.id}", type = item.type, name = parts.name, chips = parts.chips,
                    year = item.year?.takeIf { it.isNotBlank() }, logo = item.logo?.takeIf { it.isNotBlank() },
                    providerId = provider, itemId = item.id,
                    // A film's details show these at once, as they do opened from its poster.
                    minutes = item.minutes?.takeIf { it > 0 }, score = item.score,
                    percent = com.ielali.simpletv.data.WatchProgress.percent(
                        com.ielali.simpletv.data.WatchProgress.place(watched, provider, item.type, item.id),
                    )?.takeUnless { adultLocked(provider, item.type, item.id) }
                        // A series' place is one episode's: "% watched" is a film's alone.
                        ?.takeIf { item.type == CatalogType.FILM },
                )
            },
        )
    }

    companion object {
        const val MINE = "mine"
        const val YOUTUBE = "youtube"
        fun lineupKey(id: String) = "lineup:$id"
    }
}
