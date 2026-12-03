package com.ielali.simpletv.full

import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogRepository
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.data.ChannelName
import com.ielali.simpletv.data.ProviderRepository
import com.ielali.simpletv.data.SourceType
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
 * TV looked up for a lineup channel that has none (ADR-027).
 */
class LiveCatalog(
    private val lineup: () -> List<Channel>,
    private val providers: ProviderRepository,
    private val catalogs: CatalogRepository,
    private val logo: (Channel) -> String? = { null },
) : LiveData {

    override suspend fun mine(): List<LiveChannel> = lineup().sortedBy { it.number }.map { mineView(it, numbered = true) }

    override suspend fun sources(): List<LiveSource> = withContext(Dispatchers.IO) {
        val channels = lineup()
        val store = catalogs.store()
        buildList {
            add(LiveSource(MINE, SourceKind.MINE, "", channels.size))
            for (p in providers.current().providers) {
                val cats = store.liveCategories(p.id)
                add(
                    LiveSource(
                        p.id, SourceKind.SUBSCRIPTION, p.name, cats.sumOf { it.count }, cats.size,
                        offline = !catalogs.status(p.id).ok,
                    ),
                )
            }
            val yt = channels.count { it.type == SourceType.YOUTUBE }
            if (yt > 0) add(LiveSource(YOUTUBE, SourceKind.YOUTUBE, "YouTube", yt))
        }
    }

    override suspend fun categories(source: LiveSource): List<LiveCategory> = withContext(Dispatchers.IO) {
        val channels = lineup()
        val mine = LiveCategory(MINE, "", channels.size, CategoryKind.MINE)
        when (source.kind) {
            SourceKind.MINE -> listOf(mine)
            SourceKind.YOUTUBE -> listOf(mine, LiveCategory(YOUTUBE, "YouTube", channels.count { it.type == SourceType.YOUTUBE }, CategoryKind.YOUTUBE))
            SourceKind.SUBSCRIPTION -> listOf(mine) + catalogs.store().liveCategories(source.id).map { LiveCategory(it.grp, it.grp, it.count) }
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
                CategoryKind.GROUP -> {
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
        )
    }

    private fun itemView(provider: String, item: CatalogItem): LiveChannel {
        val parts = ChannelName.split(item.name)
        return LiveChannel(
            key = "item:$provider:${item.id}", name = parts.name, chips = parts.chips,
            logo = item.logo?.takeIf { it.isNotBlank() }, providerId = provider, itemId = item.id,
        )
    }

    /**
     * The channel to play for [live]: the lineup's own, or a subscription's channel read with its address
     * (only playback reads addresses); null when it is gone.
     */
    suspend fun playable(live: LiveChannel): Channel? = withContext(Dispatchers.IO) {
        live.lineupId?.let { id -> lineup().firstOrNull { it.id == id } }
            ?: run {
                val provider = live.providerId ?: return@run null
                val id = live.itemId ?: return@run null
                val item = catalogs.item(provider, CatalogType.LIVE, id) ?: return@run null
                val url = item.url ?: return@run null
                Channel(
                    id = live.key, number = 0, name = item.name, url = url, logoUrl = item.logo, group = item.group,
                    headers = item.headers, providerId = provider, sourceId = item.id, epgId = item.epgId,
                )
            }
    }

    companion object {
        const val MINE = "mine"
        const val YOUTUBE = "youtube"
        fun lineupKey(id: String) = "lineup:$id"
    }
}
