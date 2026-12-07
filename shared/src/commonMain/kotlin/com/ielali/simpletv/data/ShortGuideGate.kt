package com.ielali.simpletv.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The one way to the provider's short guide (Xtream get_short_epg), for the lineup's sweep and the
 * Guide's subscription rows alike (M6 slice 5):
 *
 * - One answer per stream is kept ([KEEP] streams at most) and used by both while [fresh]: a channel
 *   the Guide read is not asked again when it is tuned, nor the other way round.
 * - One request per stream at a time: a second asker for the same [key] waits for the first's answer.
 * - The Guide's requests ([queued]) go one after another, so scrolling never fans out, and a stream
 *   whose request failed waits [retryAfter] before the Guide asks it again, longer after each failure
 *   in a row. Tuning and the lineup's sweep ([fetch] with backOff false) ask as they always have.
 *
 * [key] names the server, account and stream (GuidePlan.shortFrom), so an account change is a new key.
 */
class ShortGuideGate(private val clock: () -> Long) {
    private val lock = Mutex()
    private val queue = Mutex()
    private val inFlight = HashMap<String, CompletableDeferred<List<Programme>?>>()
    private val failures = HashMap<String, Pair<Int, Long>>()
    /** In the order answered: the oldest goes first once [KEEP] are kept. */
    private val kept = LinkedHashMap<String, Pair<Long, List<Programme>>>()

    /** The answer kept for [key] and when it came, fresh or not. */
    suspend fun kept(key: String): Pair<Long, List<Programme>>? = lock.withLock { kept[key] }

    /**
     * The short guide for [key]: the answer kept while fresh, else fetched by [fetch] (null: it
     * failed). With [backOff], null without asking while the stream waits after a failure.
     */
    suspend fun fetch(key: String, backOff: Boolean = false, fetch: suspend () -> List<Programme>?): List<Programme>? {
        val (mine, waiter) = lock.withLock {
            kept[key]?.let { (at, list) -> if (fresh(at, list, clock())) return list }
            inFlight[key]?.let { return@withLock null to it }
            if (backOff && (failures[key]?.second ?: 0L) > clock()) return null
            val d = CompletableDeferred<List<Programme>?>()
            inFlight[key] = d
            d to d
        }
        if (mine == null) return waiter.await()
        val got = try {
            fetch()
        } catch (e: CancellationException) {
            // Cancelled while asking: not a failure; whoever waits gets nothing and may ask again.
            withContext(NonCancellable) { lock.withLock { inFlight.remove(key) } }
            mine.complete(null)
            throw e
        } catch (e: Exception) {
            null
        }
        lock.withLock {
            inFlight.remove(key)
            if (got == null) {
                val n = (failures[key]?.first ?: 0) + 1
                failures[key] = n to clock() + retryAfter(n)
            } else {
                failures.remove(key)
                kept.remove(key)
                kept[key] = clock() to got
                if (kept.size > KEEP) kept.remove(kept.keys.first())
            }
        }
        mine.complete(got)
        return got
    }

    /** As [fetch] with back-off, one after another with every other queued request (the Guide's). */
    suspend fun queued(key: String, fetch: suspend () -> List<Programme>?): List<Programme>? =
        queue.withLock { fetch(key, backOff = true, fetch = fetch) }

    companion object {
        private const val MINUTE = 60_000L
        const val KEEP = 1_000

        /** After [failures] failures in a row: 5 minutes, doubling, at most an hour. */
        fun retryAfter(failures: Int): Long =
            (5 * MINUTE shl (failures - 1).coerceIn(0, 4)).coerceAtMost(60 * MINUTE)

        /** Fetched within 30 minutes and still covering [at] (or empty then): not asked again yet (ADR-020). */
        fun fresh(fetchedAt: Long, list: List<Programme>, at: Long): Boolean =
            at - fetchedAt < 30 * MINUTE && (list.isEmpty() || list.any { it.start <= at && at < it.stop })
    }
}
