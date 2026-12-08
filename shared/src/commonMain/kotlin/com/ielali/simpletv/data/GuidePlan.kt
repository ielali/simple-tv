package com.ielali.simpletv.data

/** The guide's rules that GuideService follows (ADR-038), pure so they are tested as the TV uses them. */
object GuidePlan {
    const val HOUR = 3_600_000L

    /** How a guide source's last read went, as its status keeps it. */
    data class GuideRead(val ok: Boolean, val fetchedAt: Long, val channels: Int)

    /**
     * Whether a guide source is read again: when forced, never read, failed last time, read 12 hours ago
     * or more, or when the database lost what it read ([stored] channels left of the [GuideRead.channels]
     * it had): a new database version starts empty (ADR-038) while the status file stays.
     */
    fun guideDue(last: GuideRead?, stored: Int, now: Long, force: Boolean): Boolean =
        force || last == null || !last.ok || now - last.fetchedAt >= 12 * HOUR || (last.channels > 0 && stored == 0)

    /** Programmes kept: from an hour ago (what is on now started then) to a day ahead. */
    fun window(now: Long): Pair<Long, Long> = (now - HOUR) to (now + 24 * HOUR)

    /**
     * In a guide kept for My channels only: is guide channel [id] (named [names]) one My channels can
     * use? By guide id, by tidied name, or picked by hand ([pinned] ids of this guide).
     */
    fun keepLimited(id: String, names: List<String>, lineupIds: Set<String>, lineupNames: Set<String>, pinned: Set<String>): Boolean =
        id.lowercase() in lineupIds || id in pinned || names.any { GuideMatch.normalise(it) in lineupNames }

    /** Key of the provider's short guide for lineup channel [channelId]; [from] names where it came from. */
    fun shortKey(channelId: String, from: String): String = "short|$channelId|$from"

    /** The part of [shortKey] that is the same for every fetch of [channelId]. */
    fun shortPrefix(channelId: String): String = "short|$channelId|"

    /**
     * Where a short guide comes from: the provider's address, account and stream. A cached one is
     * only shown for the same, so a subscription moved to another server never shows the old titles.
     */
    fun shortFrom(url: String, username: String?, streamId: String): String {
        // FNV-1a over 64 bits: String.hashCode's 32 bits let two accounts collide ("Aa" and "BB").
        var h = 0xcbf29ce484222325uL
        for (c in "$url|${username.orEmpty()}|$streamId") {
            h = h xor c.code.toULong()
            h *= 0x100000001b3uL
        }
        return h.toString(16)
    }

    /** The guide sources a subscription publishes itself: Xtream's xmltv.php, or an M3U header's guide. */
    fun providerSources(providerId: String): List<String> = listOf("xt:$providerId", "m3u:$providerId")

    fun isProviderSource(sourceId: String): Boolean = sourceId.startsWith("xt:") || sourceId.startsWith("m3u:")

    /**
     * The programme lists the Guide grid reads for a My channels entry, first with programmes wins,
     * following [nowNext]'s choice so the grid and the banner agree: the provider's short guide
     * ([short], its key) for a "provider" match; a hand-picked guide channel, else the short guide
     * meanwhile; the matched guide channel; nothing when the guide is off or nothing matched. A
     * "provider" match whose short guide has not come yet (or runs out within the window) also reads
     * [fallback], the guide channel the XMLTV guides match it to, so its row is not left empty.
     */
    fun gridKeys(how: String, key: String?, short: String?, fallback: String? = null): List<String> = when (how) {
        "provider" -> listOfNotNull(short, fallback).distinct()
        "override" -> listOfNotNull(key, short)
        "off", "none" -> emptyList()
        else -> listOfNotNull(key)
    }

    /**
     * Now and next for a lineup channel whose match is [how] ("provider", "override", "id", "name",
     * "off" or "none") with guide channel [key], named [source]. [short] is the provider's short guide
     * for it, [list] the matched guide channel's programmes. As before M2, with one addition: a channel
     * matched by hand whose guide has nothing yet (the first refresh after the update) uses the
     * provider's short guide meanwhile, named [shortSource] (plan Q3).
     */
    fun nowNext(how: String, key: String?, source: String?, short: List<Programme>?, shortSource: String?, list: List<Programme>?, at: Long): NowNext? {
        if (how == "provider" && !short.isNullOrEmpty()) return NowNext.of(short, at, source)
        if (key == null) return null
        if (how == "override" && list.isNullOrEmpty() && !short.isNullOrEmpty()) return NowNext.of(short, at, shortSource)
        if (list.isNullOrEmpty()) return NowNext(source = source)
        return NowNext.of(list, at, source)
    }
}
