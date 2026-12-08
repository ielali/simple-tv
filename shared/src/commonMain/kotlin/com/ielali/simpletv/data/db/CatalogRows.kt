package com.ielali.simpletv.data.db

import com.ielali.simpletv.data.SearchText

import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.Episode
import com.ielali.simpletv.data.GuideChannel
import com.ielali.simpletv.data.Programme
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** Between the app's models and the database's rows (pure). */
object CatalogRows {
    private val json = Json { ignoreUnknownKeys = true }
    private val headersSerializer = MapSerializer(String.serializer(), String.serializer())
    private val namesSerializer = ListSerializer(String.serializer())

    /** Keeps a search word from matching across the name and the category. */
    const val SEPARATOR = '\u0001'

    /** What a search word is looked for in: the name and the category, lower-cased as CatalogQuery does. */
    fun searchKey(name: String, group: String?): String = name.lowercase() + SEPARATOR + group.orEmpty().lowercase()

    /** A search word as the database compares it with [searchKey]. */
    fun searchWord(word: String): String = word.lowercase()

    fun row(provider: String, position: Int, item: CatalogItem) = CatalogItemRow(
        provider = provider, type = item.type, position = position, id = item.id, name = item.name,
        search = searchKey(item.name, item.group), sortName = item.name.lowercase(), matchName = SearchText.fold(item.name), grp = item.group, logo = item.logo, year = item.year,
        minutes = item.minutes, ext = item.ext, epgId = item.epgId, score = item.score, added = item.added, num = item.num,
    )

    /**
     * The provider's categories with no channels, each with the category it follows in [order] (the
     * provider's list) among those that have channels: Live TV puts it back there.
     */
    fun emptyCategories(provider: String, empty: List<String>, order: List<String>): List<EmptyCategoryRow> {
        val emptySet = empty.toSet()
        val anchors = HashMap<String, String?>()
        var last: String? = null
        for (name in order) if (name in emptySet) anchors.getOrPut(name) { last } else last = name
        return empty.mapIndexed { i, name -> EmptyCategoryRow(provider, CatalogType.LIVE, i, name, anchors[name] ?: last.takeIf { name !in anchors }) }
    }

    fun source(provider: String, position: Int, item: CatalogItem) = ItemSourceRow(
        provider = provider, type = item.type, position = position, url = item.url,
        headers = item.headers.takeIf { it.isNotEmpty() }?.let { json.encodeToString(headersSerializer, it) },
    )

    fun headers(source: ItemSourceRow?): Map<String, String> = headers(source?.headers)

    /** The headers of a source as the database keeps them. */
    fun headers(stored: String?): Map<String, String> =
        stored?.let { runCatching { json.decodeFromString(headersSerializer, it) }.getOrNull() }.orEmpty()

    fun episode(provider: String, series: String, position: Int, e: Episode) =
        EpisodeRow(provider, series, position, e.id, e.season, e.episode, e.title, e.ext, e.minutes)

    fun channel(c: GuideChannel) = GuideChannelRow(c.key, c.id, c.source, json.encodeToString(namesSerializer, c.names), c.icon)

    fun programme(channel: String, p: Programme) = ProgrammeRow(channel = channel, start = p.start, stop = p.stop, title = p.title, desc = p.desc, category = p.category, episode = p.episode)

    internal fun names(raw: String): List<String> = runCatching { json.decodeFromString(namesSerializer, raw) }.getOrDefault(emptyList())
}

/** The item, with its address when [source] is given. */
fun CatalogItemRow.toItem(source: ItemSourceRow?): CatalogItem = CatalogItem(
    id = id, name = name, type = type, group = grp, logo = logo, year = year, minutes = minutes, ext = ext,
    url = source?.url, headers = CatalogRows.headers(source), epgId = epgId, score = score, added = added, num = num,
)

fun EpisodeRow.toEpisode() = Episode(id, season, episode, title, ext, minutes)

fun GuideChannelRow.toChannel() = GuideChannel(key, id, CatalogRows.names(names), source, icon)

fun ProgrammeRow.toProgramme() = Programme(start, stop, title, desc, category, episode)

