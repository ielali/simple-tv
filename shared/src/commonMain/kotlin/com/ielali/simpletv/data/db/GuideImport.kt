package com.ielali.simpletv.data.db

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.ielali.simpletv.data.GuideChannel
import com.ielali.simpletv.data.Programme

/**
 * Writes one guide source into the database as it is read (ADR-038), in a single transaction: the
 * TV keeps showing the previous guide until the new one is complete, and a failed or abandoned
 * download leaves it untouched.
 *
 * A guide bigger than the TV should keep ([Limits]) is abandoned and read again for My channels
 * only (plan Q2), which [replaceOrLimit] reports so the page can say why.
 */
class GuideImport(private val db: TellyDatabase, private val clock: () -> Long) {

    /** 1.5 million programmes is about 300 MB of database; 3 minutes of reading ties up the writer. */
    data class Limits(val maxProgrammes: Int = 1_500_000, val maxMillis: Long = 180_000)

    class TooBig(message: String) : Exception(message)

    /** The guide had no channels: nothing is replaced. */
    class Empty : Exception("no channels")

    data class Counts(val channels: List<GuideChannel>, val programmes: Int, val limited: Boolean = false)

    /** What a reader hands over. Channels may come in any order relative to their programmes. */
    interface Sink {
        suspend fun channel(c: GuideChannel)
        suspend fun programme(key: String, p: Programme)
    }

    /** Replaces [source] with what [read] produces, all or nothing. */
    suspend fun replace(source: String, limits: Limits, read: suspend (Sink) -> Unit): Counts {
        val dao = db.guide()
        return db.useWriterConnection { transactor ->
            transactor.immediateTransaction {
                dao.clearSource(source)
                val sink = BatchSink(dao, limits, clock())
                read(sink)
                sink.flush()
                if (sink.channels.isEmpty()) throw Empty()
                dao.addChannels(sink.channels)
                Counts(sink.channels, sink.count)
            }
        }
    }

    /**
     * Replaces [source] with everything [read] produces; when that is over [limits], reads it again
     * with `limited = true`, when the reader keeps only My channels' programmes.
     */
    suspend fun replaceOrLimit(source: String, limits: Limits, read: suspend (sink: Sink, limited: Boolean) -> Unit): Counts =
        try {
            replace(source, limits) { read(it, false) }
        } catch (e: TooBig) {
            replace(source, limits) { read(it, true) }.copy(limited = true)
        }

    private inner class BatchSink(private val dao: GuideDao, private val limits: Limits, private val started: Long) : Sink {
        val channels = ArrayList<GuideChannel>()
        var count = 0
        private val batch = ArrayList<Pair<String, Programme>>(BATCH)

        override suspend fun channel(c: GuideChannel) { channels += c }

        override suspend fun programme(key: String, p: Programme) {
            if (++count > limits.maxProgrammes) throw TooBig("more than ${limits.maxProgrammes} programmes")
            batch += key to p
            if (batch.size >= BATCH) {
                flush()
                if (clock() - started > limits.maxMillis) throw TooBig("took more than ${limits.maxMillis / 1000} s")
            }
        }

        suspend fun flush() {
            if (batch.isEmpty()) return
            dao.addRows(batch)
            batch.clear()
        }
    }

    private companion object { const val BATCH = 2_000 }
}
