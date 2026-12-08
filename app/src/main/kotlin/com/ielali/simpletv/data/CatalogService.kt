package com.ielali.simpletv.data

import com.ielali.simpletv.tv.SeriesEpisodes
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps every subscription's catalog fresh: once a day at the caregiver's chosen time (catching up
 * after the TV was off) and on demand. A failed refresh keeps the last good copy. After a good one,
 * lineup channels get fresh addresses (new password, new User-Agent) and dropped channels are flagged.
 */
class CatalogService(
    private val scope: CoroutineScope,
    private val providers: ProviderRepository,
    private val channels: ChannelRepository,
    private val settings: SettingsRepository,
    private val repo: CatalogRepository,
    private val loader: ProviderLoader,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
) {
    private val running = ConcurrentHashMap.newKeySet<String>()

    /** Film or series kinds whose list failed at a subscription's last refresh (StartupRefill). */
    private val missing = ConcurrentHashMap<String, Set<CatalogType>>()

    /** Channels that failed to play last time (memory only; cleared when they play). */
    private val _failed = MutableStateFlow<Set<String>>(emptySet())
    val failedChannels: StateFlow<Set<String>> = _failed.asStateFlow()

    fun isRunning(providerId: String) = providerId in running

    fun nextRefresh(): Long = RefreshSchedule.nextDue(clock(), settings.current().catalogRefreshTime, zone())

    /** Starts a refresh in the background; false when one is already running for this provider. */
    fun refreshAsync(providerId: String): Boolean {
        if (providerId in running) return false
        scope.launch { refresh(providerId) }
        return true
    }

    suspend fun refresh(providerId: String): CatalogStatus? {
        val provider = providers.find(providerId) ?: return null
        if (!running.add(providerId)) return repo.status(providerId)
        try {
            val oldLive = repo.liveIds(providerId)
            // With a catalog saved, one whose categories cannot be read keeps what was saved (M5 slice 6).
            val saved = repo.isLoaded(providerId)
            return when (val result = withContext(Dispatchers.IO) { loader.loadCatalog(provider, clock(), hasSaved = saved) }) {
                is ProviderLoader.CatalogResult.Failed -> {
                    // Live channels that loaded without their categories still repair My channels' addresses (S8).
                    if (result.live.isNotEmpty()) repairLineup(provider, Catalog(providerId, clock(), ProviderLoader.SOURCE_API, result.live))
                    repo.updateStatus(providerId) {
                        it.record(RefreshRun(clock(), ok = false, message = result.message), null, result.account, failure = result.kind)
                    }
                }
                is ProviderLoader.CatalogResult.Loaded -> {
                    val diff = CatalogDiff.liveFrom(oldLive, result.catalog)
                    // Deleted while it downloaded: nothing is kept for it.
                    if (!repo.save(result.catalog) { providers.find(providerId) != null }) return null
                    repairLineup(provider, result.catalog)
                    missing[providerId] = result.missing
                    val kept = result.catalog.keep.associateWith { repo.count(providerId, it) }
                    repo.updateStatus(providerId) {
                        it.record(RefreshRun(clock(), ok = true, added = diff.added, removed = diff.removed), result.catalog, result.account, kept)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Refresh failed: ${FetchErrors.redact(e.toString())}")
            return repo.updateStatus(providerId) {
                it.record(RefreshRun(clock(), ok = false, message = "The channel list could not be updated."), null, null)
            }
        } finally {
            running.remove(providerId)
        }
    }

    private suspend fun repairLineup(provider: Provider, catalog: Catalog) {
        val current = channels.current()
        val repaired = LineupRepair.refresh(current.channels, provider, catalog)
        if (repaired != current.channels) channels.replaceAll(current.copy(channels = repaired))
    }

    suspend fun refreshAll() {
        for (p in providers.current().providers) refresh(p.id)
    }

    /** Downloads the catalog if this provider was never refreshed; true when one is on the TV. */
    suspend fun ensureCatalog(providerId: String): Boolean = repo.isLoaded(providerId) || run {
        refresh(providerId)
        repo.isLoaded(providerId)
    }

    suspend fun episodes(providerId: String, seriesId: String): List<Episode> {
        repo.episodes(providerId, seriesId)?.let { return it }
        val provider = providers.find(providerId) ?: return emptyList()
        val ua = repo.item(providerId, CatalogType.SERIES, seriesId)?.headers?.get("User-Agent")
        val list = withContext(Dispatchers.IO) { loader.loadEpisodes(provider, seriesId, ua) } ?: return emptyList()
        if (list.isNotEmpty()) repo.saveEpisodes(providerId, seriesId, list)
        return list
    }

    /**
     * Asks the provider for a series' episodes now and keeps them (Full mode's series screen, M5 slice
     * 4): null when it could not be asked or did not answer, none for a subscription without series
     * episodes (a playlist's). Episodes it no longer lists stay (SeriesEpisodes.kept): a Simple-mode series
     * channel may rest on one (S8).
     */
    suspend fun fetchEpisodes(providerId: String, seriesId: String): List<Episode>? {
        val provider = providers.find(providerId) ?: return null
        if (provider.kind != ProviderKind.XTREAM) return emptyList()
        val ua = repo.userAgent(providerId, CatalogType.SERIES, seriesId)
        val list = withContext(Dispatchers.IO) { loader.loadEpisodes(provider, seriesId, ua) } ?: return null
        if (list.isEmpty()) return list
        val kept = SeriesEpisodes.kept(repo.episodes(providerId, seriesId).orEmpty(), list)
        repo.saveEpisodes(providerId, seriesId, kept)
        return kept
    }

    suspend fun flags(lineup: List<Channel>): Map<String, String> {
        val liveIds = lineup.mapNotNull { it.providerId }.distinct().mapNotNull { id -> repo.liveIds(id)?.let { id to it } }.toMap()
        return LineupFlags.computeFromIds(lineup, liveIds, _failed.value)
    }

    private val failedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun reportPlayed(channelId: String) {
        failedAt.remove(channelId)
        if (channelId in _failed.value) _failed.value = _failed.value - channelId
    }
    fun reportFailed(channelId: String) {
        failedAt[channelId] = System.currentTimeMillis()
        _failed.value = _failed.value + channelId
    }

    /** Failed within the last 10 minutes: channel up/down steps over it; after that it gets another try. */
    fun recentlyFailed(channelId: String, now: Long = System.currentTimeMillis()): Boolean =
        failedAt[channelId]?.let { now - it < 10 * 60_000L } == true

    /**
     * Downloads [providerId] again and answers the film or series kinds it still has no titles of
     * because their list failed, or null when the refresh failed (StartupRefill).
     */
    private suspend fun refill(providerId: String): Set<CatalogType>? {
        val status = refresh(providerId) ?: return null
        if (!status.ok || !repo.isLoaded(providerId)) return null
        return missing[providerId].orEmpty().filterTo(HashSet()) { repo.count(providerId, it) == 0 }
    }

    /**
     * Checks every minute whether the daily refresh is due; the first check waits for the TV to settle.
     * [afterRefill] reads the guide once catalogs a new database version dropped are back.
     */
    fun startScheduler(afterRefill: suspend () -> Unit = {}) = scope.launch {
        delay(90_000)
        // A new database version starts empty (ADR-038): catalogs it dropped come back now, not at the
        // next daily refresh, so Live TV and Search are not empty for a day; then the guide, which
        // a playlist's catalog may name; films or series that failed are tried again for a while.
        launch {
            StartupRefill(
                providers = { providers.current().providers.map { it.id } },
                loaded = { repo.isLoaded(it) },
                refresh = ::refill,
                guide = afterRefill,
            ).run()
        }
        while (true) {
            val now = clock()
            if (providers.current().providers.isNotEmpty() &&
                RefreshSchedule.isDue(now, repo.lastAutoRun(), settings.current().catalogRefreshTime, zone())
            ) {
                repo.setLastAutoRun(now)
                runCatching { refreshAll() }
            }
            delay(60_000)
        }
    }

    suspend fun forget(providerId: String) = repo.delete(providerId)

    private companion object { const val TAG = "CatalogService" }
}
