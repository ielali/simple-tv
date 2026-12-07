package com.ielali.simpletv.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The one way to the provider's short guide (Xtream get_short_epg), for the lineup's sweep and the
 * Guide's subscription rows alike (M6 slice 5):
 *
 * - One request per stream at a time: a second asker for the same [key] waits for the first's answer.
 * - Requests for the Guide's rows ([queued]) go one after another, so scrolling never fans out.
 * - A stream whose request failed is not asked again until [retryAfter] has passed, longer after each
 *   failure in a row; an answer, even an empty one, clears that.
 *
 * [key] names the server, account and stream (GuidePlan.shortFrom), so an account change is a new key.
 */
class ShortGuideGate(private val clock: () -> Long) {
    private val lock = Mutex()
    private val queue = Mutex()
    private val inFlight = HashMap<String, CompletableDeferred<List<Programme>?>>()
    private val failures = HashMap<String, Pair<Int, Long>>()

    /** Whether [key] may be asked now: not backing off after a failure. */
    suspend fun mayAsk(key: String): Boolean = lock.withLock { (failures[key]?.second ?: 0L) <= clock() }

    /** The short guide for [key], fetched by [fetch] (null: it failed), or null while backing off. */
    suspend fun fetch(key: String, fetch: suspend () -> List<Programme>?): List<Programme>? {
        val (mine, waiter) = lock.withLock {
            inFlight[key]?.let { return@withLock null to it }
            if ((failures[key]?.second ?: 0L) > clock()) return null
            val d = CompletableDeferred<List<Programme>?>()
            inFlight[key] = d
            d to d
        }
        if (mine == null) return waiter.await()
        val got = runCatching { fetch() }.getOrNull()
        lock.withLock {
            inFlight.remove(key)
            if (got == null) {
                val n = (failures[key]?.first ?: 0) + 1
                failures[key] = n to clock() + retryAfter(n)
            } else {
                failures.remove(key)
            }
        }
        mine.complete(got)
        return got
    }

    /** As [fetch], one after another with every other queued request. */
    suspend fun queued(key: String, fetch: suspend () -> List<Programme>?): List<Programme>? =
        queue.withLock { this.fetch(key, fetch) }

    companion object {
        private const val MINUTE = 60_000L

        /** After [failures] failures in a row: 5 minutes, doubling, at most an hour. */
        fun retryAfter(failures: Int): Long =
            (5 * MINUTE shl (failures - 1).coerceIn(0, 4)).coerceAtMost(60 * MINUTE)
    }
}
