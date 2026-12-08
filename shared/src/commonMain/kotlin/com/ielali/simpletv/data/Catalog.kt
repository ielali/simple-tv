package com.ielali.simpletv.data

import kotlinx.serialization.Serializable

@Serializable
enum class CatalogType { LIVE, FILM, SERIES }

/**
 * One entry of a subscription's catalog as cached on the TV. [url] and [headers] are used to play or
 * import LIVE items; they can embed the account password and are never sent to the config page.
 */
@Serializable
data class CatalogItem(
    val id: String,
    val name: String,
    val type: CatalogType,
    val group: String? = null,
    val logo: String? = null,
    val year: String? = null,
    val minutes: Int? = null,
    /** Container extension for films (mp4, mkv…). */
    val ext: String? = null,
    val url: String? = null,
    val headers: Map<String, String> = emptyMap(),
    /** Live channels: the provider's TV guide id. */
    val epgId: String? = null,
    /** The provider's own score out of 10, when it gives one. */
    val score: Double? = null,
    /** When the provider added it (epoch millis), for "Recently added". */
    val added: Long? = null,
    /** Live channels: the provider's own channel number (F3: shown, never tuned). */
    val num: Int? = null,
)

@Serializable
data class Episode(
    val id: String,
    val season: Int,
    val episode: Int,
    val title: String = "",
    val ext: String? = null,
    val minutes: Int? = null,
)

/** A subscription's full offer, saved on the TV after each successful refresh. */
@Serializable
data class Catalog(
    val providerId: String,
    val loadedAt: Long,
    val source: String,
    val items: List<CatalogItem> = emptyList(),
    /** An M3U playlist's own XMLTV guide link (`x-tvg-url` / `url-tvg`), when it names one. */
    val guideUrl: String? = null,
    /**
     * Live categories the provider lists with no channels in them, in its order (Xtream only): Live TV
     * shows them, and says when they may fill (board State-empty).
     */
    val emptyGroups: List<String> = emptyList(),
    /** Every live category the provider lists, in its order (Xtream only): where [emptyGroups] go. */
    @kotlinx.serialization.Transient
    val groupOrder: List<String> = emptyList(),
    /**
     * Kinds this refresh did not load because their category list could not be read: the ones saved
     * last time stay, under their last good names (M5 slice 6, F4). Never written to a file.
     */
    @kotlinx.serialization.Transient
    val keep: Set<CatalogType> = emptySet(),
) {
    fun of(type: CatalogType): List<CatalogItem> = items.filter { it.type == type }
}

@Serializable
data class RefreshRun(
    val at: Long,
    val ok: Boolean,
    val added: Int = 0,
    val removed: Int = 0,
    val message: String? = null,
)

/** How a subscription's last refreshes went. Kept separately from the (large) catalog. */
@Serializable
data class CatalogStatus(
    val lastRefresh: Long = 0L,
    val lastGood: Long = 0L,
    val ok: Boolean = true,
    val added: Int = 0,
    val removed: Int = 0,
    val error: String? = null,
    /** Account expiry, epoch seconds, from the provider when it reports one. */
    val expiresAt: Long? = null,
    val maxConnections: Int? = null,
    val counts: Map<CatalogType, Int> = emptyMap(),
    val history: List<RefreshRun> = emptyList(),
) {
    /** [kept]: how many titles of each kind in [Catalog.keep] the TV now holds (else the last count stays). */
    fun record(run: RefreshRun, catalog: Catalog?, account: XtreamApi.Account?, kept: Map<CatalogType, Int> = emptyMap()): CatalogStatus = copy(
        lastRefresh = run.at,
        lastGood = if (run.ok) run.at else lastGood,
        ok = run.ok,
        added = if (run.ok) run.added else added,
        removed = if (run.ok) run.removed else removed,
        error = if (run.ok) null else run.message,
        expiresAt = account?.expiresAt ?: expiresAt,
        maxConnections = account?.maxConnections ?: maxConnections,
        counts = catalog?.let { c ->
            CatalogType.entries.associateWith { t -> if (t in c.keep) kept[t] ?: counts[t] ?: 0 else c.items.count { it.type == t } }
        } ?: counts,
        history = (listOf(run) + history).take(MAX_HISTORY),
    )

    companion object { const val MAX_HISTORY = 10 }
}

/** What changed between two catalogs, counted on live channels (what the lineup is made of). */
object CatalogDiff {
    data class Counts(val added: Int, val removed: Int)

    fun live(old: Catalog?, new: Catalog): Counts = liveFrom(old?.of(CatalogType.LIVE)?.map { it.id }?.toSet(), new)

    /** As [live], from the old catalog's live channel ids (null when there was none). */
    fun liveFrom(oldLiveIds: Set<String>?, new: Catalog): Counts {
        val before = oldLiveIds ?: return Counts(0, 0)
        val after = new.of(CatalogType.LIVE).map { it.id }.toSet()
        return Counts(added = (after - before).size, removed = (before - after).size)
    }
}
