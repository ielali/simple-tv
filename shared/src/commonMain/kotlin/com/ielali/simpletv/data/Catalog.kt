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

/**
 * Why a subscription's last refresh failed (M7b slice 2): [ENDED] only on the provider's word (an
 * account Expired, Banned or Disabled, or an expiry date passed); [REFUSED] when the panel answered and
 * would not let the TV in (wrong username or password, 401 or 403); [UNREACHABLE] for everything else.
 */
@Serializable
enum class RefreshFailure { ENDED, REFUSED, UNREACHABLE }

/**
 * A subscription whose last refresh failed, as the TV shows it: [lastGood] when it last updated (0:
 * never), [endedOn] the day an [RefreshFailure.ENDED] one ended, epoch millis, when the provider gave
 * one that has passed.
 */
data class SourceProblem(val kind: RefreshFailure, val lastGood: Long, val endedOn: Long?)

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
    /** Why the last refresh failed; null after a good one (and in statuses written before M7b). */
    val failure: RefreshFailure? = null,
    /**
     * The provider's last word on the account was that it has ended (M7b): kept through refreshes
     * that do not reach it, or are refused, until an account in use is read again.
     */
    val endedByProvider: Boolean = false,
) {
    /**
     * [kept]: how many titles of each kind in [Catalog.keep] the TV now holds (else the last count stays).
     * An [account] the provider sent sets the expiry, none included (renewed with no end date); a
     * refresh without one keeps the date known.
     */
    fun record(
        run: RefreshRun,
        catalog: Catalog?,
        account: XtreamApi.Account?,
        kept: Map<CatalogType, Int> = emptyMap(),
        failure: RefreshFailure? = null,
    ): CatalogStatus = copy(
        lastRefresh = run.at,
        lastGood = if (run.ok) run.at else lastGood,
        ok = run.ok,
        added = if (run.ok) run.added else added,
        removed = if (run.ok) run.removed else removed,
        error = if (run.ok) null else run.message,
        expiresAt = if (account != null) account.expiresAt else expiresAt,
        maxConnections = account?.maxConnections ?: maxConnections,
        counts = catalog?.let { c ->
            CatalogType.entries.associateWith { t -> if (t in c.keep) kept[t] ?: counts[t] ?: 0 else c.items.count { it.type == t } }
        } ?: counts,
        history = (listOf(run) + history).take(MAX_HISTORY),
        failure = if (run.ok) null else failure ?: RefreshFailure.UNREACHABLE,
        endedByProvider = endedAfter(run, account, failure),
    )

    /**
     * Only the account itself ends or lifts an end: an Expired, Banned or Disabled status or a passed
     * date ends it; one in use lifts it; no account read, or one refused, leaves it as it was.
     */
    private fun endedAfter(run: RefreshRun, account: XtreamApi.Account?, failure: RefreshFailure?): Boolean {
        val was = endedByProvider || this.failure == RefreshFailure.ENDED
        if (!run.ok && failure == RefreshFailure.ENDED) return true
        if (account == null) return was
        return when (ProviderLoader.failureOf(account, run.at / 1000)) {
            null -> false
            RefreshFailure.ENDED -> true
            else -> was
        }
    }

    /**
     * The last refresh's failure as the TV shows it; null when it went well or was never tried. A
     * subscription its provider has ended stays ended through a refresh that did not reach it.
     */
    fun problem(): SourceProblem? {
        if (ok || lastRefresh == 0L) return null
        val kind = if (endedByProvider) RefreshFailure.ENDED else failure ?: RefreshFailure.UNREACHABLE
        val endedOn = expiresAt?.takeIf { kind == RefreshFailure.ENDED && it * 1000 <= lastRefresh }?.let { it * 1000 }
        return SourceProblem(kind, lastGood, endedOn)
    }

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
