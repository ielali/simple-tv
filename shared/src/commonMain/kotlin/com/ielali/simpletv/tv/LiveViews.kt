package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.data.ChannelName
import com.ielali.simpletv.data.M3uParser
import com.ielali.simpletv.data.SourceType
import com.ielali.simpletv.data.playsOnSimpleTv
import com.ielali.simpletv.youtube.YouTubeEmbed

/**
 * How a channel shows in Live TV, Search and full screen: its name without tags, its chips, and a
 * number. My channels' number only in My channels (gold, tuned by the number keys); a subscription's
 * channel shows the provider's own number instead (F3: shown, never tuned, M7b).
 */
object LiveViews {
    fun lineupKey(id: String) = "lineup:$id"

    /**
     * A channel of My channels. [numbered]: listed in My channels, so it shows its number there;
     * browsed in its subscription it shows [providerNumber], the provider's number, instead.
     */
    fun lineup(ch: Channel, numbered: Boolean, logo: String?, providerNumber: Int? = null): LiveChannel {
        val parts = ChannelName.split(ch.name)
        return LiveChannel(
            key = lineupKey(ch.id), name = parts.name, chips = parts.chips, number = ch.number.takeIf { numbered },
            logo = ch.logoUrl?.takeIf { it.isNotBlank() } ?: logo, lineupId = ch.id, providerId = ch.providerId,
            itemId = ch.sourceId, youtube = ch.type == SourceType.YOUTUBE,
            queue = ch.playlist != null && ch.playsOnSimpleTv, rawName = ch.name, epgId = ch.epgId,
            playlist = ch.type == SourceType.YOUTUBE && YouTubeEmbed.isPlaylist(ch.url),
            providerNumber = providerNumber.takeIf { !numbered },
        )
    }

    /** A subscription's channel, as its catalog has it. */
    fun item(provider: String, item: CatalogItem): LiveChannel {
        val parts = ChannelName.split(item.name)
        return LiveChannel(
            key = "item:$provider:${item.id}", name = parts.name, chips = parts.chips,
            logo = item.logo?.takeIf { it.isNotBlank() }, providerId = provider, itemId = item.id,
            rawName = item.name, epgId = item.epgId, providerNumber = item.num, playlist = YouTubeEmbed.isPlaylist(item.url),
            youtube = item.url?.let(M3uParser::isYouTube) == true,
        )
    }

    /**
     * A row Search found: a live channel with the provider's number; a film's length and score as its
     * catalog has them, and [percent], how much of it was watched.
     */
    fun searchHit(provider: String, item: CatalogItem, percent: Int?): SearchHit {
        val parts = ChannelName.split(item.name)
        return SearchHit(
            key = "item:$provider:${item.id}", type = item.type, name = parts.name, chips = parts.chips,
            year = item.year?.takeIf { it.isNotBlank() }, logo = item.logo?.takeIf { it.isNotBlank() },
            providerId = provider, itemId = item.id,
            minutes = item.minutes?.takeIf { it > 0 }, score = item.score, percent = percent,
            providerNumber = item.num.takeIf { item.type == CatalogType.LIVE },
            playlist = item.type == CatalogType.LIVE && YouTubeEmbed.isPlaylist(item.url),
            youtube = item.type == CatalogType.LIVE && item.url?.let(M3uParser::isYouTube) == true,
        )
    }

    /** A live search result, as full screen plays it and steps through the results. */
    fun hit(h: SearchHit) = LiveChannel(
        key = h.key, name = h.name, chips = h.chips, logo = h.logo, providerId = h.providerId, itemId = h.itemId,
        providerNumber = h.providerNumber, playlist = h.playlist, youtube = h.youtube,
    )
}
