package com.ielali.simpletv.data.db

import com.ielali.simpletv.data.GuideChannel
import com.ielali.simpletv.data.Programme
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Writes one guide source into the database as it is read (ADR-038). Programmes go in under a
 * staging key in small batches, each its own short write, so a download that takes minutes never
 * holds the database's writer (catalog saves, episodes, deletions go ahead meanwhile). When the
 * guide is complete one short transaction swaps it in; until then the TV shows the previous guide,
 * and a failed, cancelled or abandoned download leaves it untouched.
 *
 * A guide bigger than the TV should keep ([Limits]) is abandoned and read again for My channels
 * only (plan Q2), which [replaceOrLimit] reports so the page can say why.
 */
class GuideImport(private val db: TellyDatabase, private val clock: () -> Long) {

    /** 1.5 million programmes is about 300 MB of database; 3 minutes is how long a full read may take. */
    data class Limits(val maxProgrammes: Int = 1_500_000, val maxMillis: Long = 180_000)

    class TooBig(message: String) : Exception(message)

    /** The guide had no channels: nothing is replaced. */
    class Empty : Exception("no channels")

    data class Counts(val channels: List<GuideChannel>, val programmes: Int, val limited: Boolean = false)

    /** What a reader hands over. Channels may come in any order relative to their programmes. */
    interface Sink {
        suspend fun channel(c: GuideChannel)
        suspend fun programme(key: String, p: Programme)

        /** Stops the read when it is over the limits or cancelled; call it while skipping, too. */
        suspend fun check()
    }

    /** Replaces [source] with what [read] produces, all or nothing. */
    suspend fun replace(source: String, limits: Limits, read: suspend (Sink) -> Unit): Counts {
        val dao = db.guide()
        val staged = STAGE + source
        dao.clearSource(staged) // what an earlier, interrupted read left
        try {
            val sink = BatchSink(dao, limits, clock())
            read(sink)
            sink.flush()
            if (sink.channels.isEmpty()) throw Empty()
            dao.swapIn(source, staged, sink.channels)
            return Counts(sink.channels, sink.count)
        } catch (e: Throwable) {
            withContext(NonCancellable) { runCatching { dao.clearSource(staged) } }
            throw e
        }
    }

    /**
     * Replaces [source] with everything [read] produces; when that is over [limits], reads it again
     * with `limited = true`, when the reader keeps only My channels' programmes. That second read
     * keeps the programme limit but not the time limit: a slow guide still gives My channels theirs.
     */
    suspend fun replaceOrLimit(source: String, limits: Limits, read: suspend (sink: Sink, limited: Boolean) -> Unit): Counts =
        try {
            replace(source, limits) { read(it, false) }
        } catch (e: TooBig) {
            replace(source, limits.copy(maxMillis = Long.MAX_VALUE)) { read(it, true) }.copy(limited = true)
        }

    private inner class BatchSink(private val dao: GuideDao, private val limits: Limits, private val started: Long) : Sink {
        val channels = ArrayList<GuideChannel>()
        var count = 0
        private val batch = ArrayList<Pair<String, Programme>>(BATCH)

        override suspend fun channel(c: GuideChannel) {
            check()
            channels += c
        }

        override suspend fun programme(key: String, p: Programme) {
            check()
            if (++count > limits.maxProgrammes) throw TooBig("more than ${limits.maxProgrammes} programmes")
            batch += (STAGE + key) to p
            if (batch.size >= BATCH) flush()
        }

        override suspend fun check() {
            currentCoroutineContext().ensureActive()
            if (clock() - started > limits.maxMillis) throw TooBig("took more than ${limits.maxMillis / 1000} s")
        }

        suspend fun flush() {
            if (batch.isEmpty()) return
            dao.addRows(batch)
            batch.clear()
        }
    }

    internal companion object {
        private const val BATCH = 2_000
        /** Staged programmes' keys start with this, so no now/next query sees them. */
        const val STAGE = "~"
    }
}
