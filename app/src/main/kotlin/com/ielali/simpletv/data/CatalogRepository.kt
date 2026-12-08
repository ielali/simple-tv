package com.ielali.simpletv.data

import android.content.Context
import android.util.Log
import com.ielali.simpletv.data.db.CatalogStore
import com.ielali.simpletv.data.db.TellyDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.File

/**
 * Each subscription's catalog on the TV, in the cache database (ADR-038), and a small status file
 * (`catalog/status.json`) with how its refreshes went. Nothing holds a whole catalog in memory: each
 * question reads the rows it needs (CatalogStore).
 *
 * At the first start after the update, the catalogs and episodes this TV kept as JSON are read into
 * the database once and their files deleted (CatalogMove), so film channels play straight away (S8).
 * Every start also drops what is cached for subscriptions that are gone (after a restore, ADR-037),
 * unless [sweepStale] says a restore is still unfinished, when the old list may yet come back.
 * [lineupSeries] gives the series ids My channels play, to find their episode files by name.
 */
class CatalogRepository(
    context: Context,
    db: TellyDatabase,
    scope: CoroutineScope,
    knownProviders: () -> Set<String>,
    lineupSeries: () -> Map<String, Set<String>>,
    sweepStale: () -> Boolean,
) {

    @Serializable
    data class Meta(val statuses: Map<String, CatalogStatus> = emptyMap(), val lastAutoRun: Long = 0L)

    private val dir = File(context.filesDir, "catalog").apply { mkdirs() }
    private val dao = db.catalog()
    private val store = CatalogStore(dao)
    private val metaLock = Mutex()
    /** Saving a refresh and deleting a subscription never interleave. */
    private val writeLock = Mutex()
    private val meta = JsonStore(File(dir, "status.json"), Meta.serializer()) { Meta() }

    /** The move from JSON and the stale-catalog sweep; every read waits for it. */
    private val ready: Deferred<Unit> = scope.async(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        runCatching { CatalogMove(dir, dao).run(knownProviders(), lineupSeries(), sweepStale()) }
            .onFailure { Log.w(TAG, "Catalog move failed: ${FetchErrors.redact(it.toString())}") }
        Log.i(TAG, "Catalogs ready in ${System.currentTimeMillis() - start} ms")
    }

    /**
     * When each subscription's catalog last loaded. It changes as one lands and as a subscription
     * goes, so Full mode's Films and Series read their rows again.
     */
    val loadedAt: Flow<Map<String, Long>> =
        meta.value.map { m -> m.statuses.mapValues { it.value.lastGood } }.distinctUntilChanged()

    /** How each subscription's refreshes went, as they change: Settings' counts and times follow. */
    val statuses: Flow<Map<String, CatalogStatus>> = meta.value.map { it.statuses }.distinctUntilChanged()

    /** The catalog queries, once the database is ready. */
    suspend fun store(): CatalogStore = store.also { ready.await() }

    suspend fun isLoaded(providerId: String): Boolean = store().isLoaded(providerId)

    /** One item without its address, the first with [id] as in the provider's list. */
    suspend fun listing(providerId: String, type: CatalogType, id: String): CatalogItem? = store().listings(providerId, type, id).firstOrNull()

    /** The User-Agent the provider accepted for that item, when it is not Telly's own; its address is not read. */
    suspend fun userAgent(providerId: String, type: CatalogType, id: String): String? = store().headers(providerId, type, id)["User-Agent"]

    /** One item with its address, the first with [id] as in the provider's list. */
    suspend fun item(providerId: String, type: CatalogType, id: String): CatalogItem? = store().item(providerId, type, id)

    /** An M3U playlist's own guide link. */
    suspend fun guideUrl(providerId: String): String? = store().let { dao.info(providerId)?.guideUrl }

    /** The ids of a provider's live channels; null when its catalog was never loaded. */
    suspend fun liveIds(providerId: String): Set<String>? = store().liveIds(providerId)

    /** How many titles of [type] the TV holds for [providerId]. */
    suspend fun count(providerId: String, type: CatalogType): Int = store().let { dao.count(providerId, type) }

    /** Saves a refreshed catalog if [stillWanted] (its subscription was not deleted meanwhile); true when saved. */
    suspend fun save(catalog: Catalog, stillWanted: () -> Boolean): Boolean {
        ready.await()
        return writeLock.withLock { stillWanted().also { if (it) dao.replace(catalog) } }
    }

    fun status(providerId: String): CatalogStatus = meta.current().statuses[providerId] ?: CatalogStatus()

    suspend fun updateStatus(providerId: String, change: (CatalogStatus) -> CatalogStatus): CatalogStatus = metaLock.withLock {
        val m = meta.current()
        val updated = change(m.statuses[providerId] ?: CatalogStatus())
        meta.replace(m.copy(statuses = m.statuses + (providerId to updated)))
        updated
    }

    fun lastAutoRun(): Long = meta.current().lastAutoRun

    suspend fun setLastAutoRun(at: Long) = metaLock.withLock { meta.replace(meta.current().copy(lastAutoRun = at)) }

    /** A series' cached episodes; null when none were fetched yet. */
    suspend fun episodes(providerId: String, seriesId: String): List<Episode>? =
        store().let { dao.episodes(providerId, seriesId) }.ifEmpty { null }

    suspend fun saveEpisodes(providerId: String, seriesId: String, list: List<Episode>) {
        ready.await()
        dao.putEpisodes(providerId, seriesId, list)
    }

    suspend fun delete(providerId: String) {
        ready.await()
        writeLock.withLock { dao.deleteProvider(providerId) }
        metaLock.withLock { meta.replace(meta.current().let { it.copy(statuses = it.statuses - providerId) }) }
    }

    private companion object { const val TAG = "CatalogRepository" }
}
