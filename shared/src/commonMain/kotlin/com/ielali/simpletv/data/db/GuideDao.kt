package com.ielali.simpletv.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.ielali.simpletv.data.GuideChannel
import com.ielali.simpletv.data.Programme

/** Guide channels and their programmes. Now and next follow NowNext.of exactly. */
@Dao
abstract class GuideDao {

    /** Puts [channels] and their [programmes] (by channel key) in place of everything [source] held. */
    @Transaction
    open suspend fun replaceSource(source: String, channels: List<GuideChannel>, programmes: Map<String, List<Programme>>) {
        clearSource(source)
        addChannels(channels)
        for ((key, list) in programmes) addProgrammes(key, list)
    }

    /**
     * For a guide read in batches: clear the source, then add channels and programmes as they come,
     * inside the caller's transaction (TellyDatabase.useWriterConnection) when it must be all or nothing.
     */
    open suspend fun clearSource(source: String) {
        deleteProgrammes(source)
        deleteChannels(source)
    }

    open suspend fun addChannels(channels: List<GuideChannel>) = insertChannels(channels.map(CatalogRows::channel))

    /** Adds programmes of several channels, keeping their order for programmes that start together. */
    open suspend fun addRows(rows: List<Pair<String, Programme>>) = insertProgrammes(rows.map { (k, p) -> CatalogRows.programme(k, p) })

    /** Adds [programmes] of one channel, keeping their order for programmes that start together. */
    open suspend fun addProgrammes(channel: String, programmes: List<Programme>) =
        insertProgrammes(programmes.map { CatalogRows.programme(channel, it) })

    open suspend fun channels(): List<GuideChannel> = channelRows().map { it.toChannel() }

    /** What is on [channel] at [at]: of the programmes running then, the one that started last. */
    open suspend fun now(channel: String, at: Long): Programme? = nowRow(channel, at)?.toProgramme()

    /** The first programme starting once the current one ends (or at [at] when nothing is on). */
    open suspend fun next(channel: String, at: Long): Programme? = nextRow(channel, at)?.toProgramme()

    /** Puts a guide read under [staged] in place of [source], with its [channels], in one short transaction. */
    @Transaction
    open suspend fun swapIn(source: String, staged: String, channels: List<GuideChannel>) {
        clearSource(source)
        promote(staged)
        addChannels(channels)
    }

    /** Staged keys are the real ones with one character in front. */
    @Query("UPDATE programme SET channel = substr(channel, 2) WHERE channel >= :staged || '|' AND channel < :staged || '}'")
    protected abstract suspend fun promote(staged: String)

    /** Drops every programme whose channel key starts with [prefix]. */
    @Query("DELETE FROM programme WHERE substr(channel, 1, length(:prefix)) = :prefix")
    abstract suspend fun deletePrefix(prefix: String)

    /** A channel's programmes in start order (ties in the order written), for My channels' now and next. */
    open suspend fun programmes(channel: String): List<Programme> = programmeRows(channel).map { it.toProgramme() }

    /**
     * Puts [programmes] under [channel] in place of what it had, or of every channel key starting
     * with [replacing] (the provider's short guide for one channel, whose key also names where it came from).
     */
    @Transaction
    open suspend fun replaceChannel(channel: String, programmes: List<Programme>, replacing: String? = null) {
        if (replacing == null) deleteChannel(channel) else deletePrefix(replacing)
        addProgrammes(channel, programmes)
    }

    @Query("DELETE FROM programme WHERE channel = :channel")
    protected abstract suspend fun deleteChannel(channel: String)

    /** Programme lists of every channel whose key starts with [prefix] (the short guides, "short|"). */
    open suspend fun programmesByChannel(prefix: String): Map<String, List<Programme>> =
        prefixRows(prefix).groupBy({ it.channel }, { it.toProgramme() })

    /**
     * The Guide grid's rows (M6): every programme of the guide channels [keys] that overlaps [from] to
     * [to] (end exclusive), each channel's in start order with ties in the order written, as NowNext.of
     * reads them. Channels with none are left out. Asked in batches below SQLite's variable limit, all
     * in one read transaction so a guide swapped in meanwhile is seen whole or not at all. A staged
     * key (a guide still being read, GuideImport) is never read, even asked for by name.
     */
    @Transaction
    open suspend fun programmesIn(keys: Collection<String>, from: Long, to: Long): Map<String, List<Programme>> {
        val out = LinkedHashMap<String, MutableList<Programme>>()
        for (batch in keys.filterNot { it.startsWith(GuideImport.STAGE) }.distinct().chunked(MAX_KEYS)) {
            for (row in windowRows(batch, from, to)) out.getOrPut(row.channel) { ArrayList() } += row.toProgramme()
        }
        return out
    }

    /** Uses the (channel, start) index: one range per key, bounded above by [to]. */
    @Query("SELECT * FROM programme WHERE channel IN (:keys) AND start < :to AND stop > :from ORDER BY channel, start, seq")
    protected abstract suspend fun windowRows(keys: List<String>, from: Long, to: Long): List<ProgrammeRow>

    @Query("SELECT * FROM programme WHERE channel = :channel ORDER BY start, seq")
    protected abstract suspend fun programmeRows(channel: String): List<ProgrammeRow>

    @Query("SELECT * FROM programme WHERE substr(channel, 1, length(:prefix)) = :prefix ORDER BY channel, start, seq")
    protected abstract suspend fun prefixRows(prefix: String): List<ProgrammeRow>

    /** Drops programmes that ended by [before]. */
    @Query("DELETE FROM programme WHERE stop <= :before")
    abstract suspend fun prune(before: Long)

    @Query("SELECT COUNT(*) FROM programme")
    abstract suspend fun programmeCount(): Int

    @Query("SELECT * FROM programme WHERE channel = :channel AND start <= :at AND stop > :at ORDER BY start DESC, seq DESC LIMIT 1")
    protected abstract suspend fun nowRow(channel: String, at: Long): ProgrammeRow?

    @Query(
        """SELECT * FROM programme WHERE channel = :channel AND start >= COALESCE(
             (SELECT stop FROM programme WHERE channel = :channel AND start <= :at AND stop > :at ORDER BY start DESC, seq DESC LIMIT 1), :at)
           ORDER BY start, seq LIMIT 1""",
    )
    protected abstract suspend fun nextRow(channel: String, at: Long): ProgrammeRow?

    /** How many channels of [source] the database holds: none after a rebuild (ADR-038). */
    @Query("SELECT COUNT(*) FROM guide_channel WHERE source = :source")
    abstract suspend fun channelCount(source: String): Int

    @Query("SELECT * FROM guide_channel")
    protected abstract suspend fun channelRows(): List<GuideChannelRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertChannels(rows: List<GuideChannelRow>)

    @Insert
    protected abstract suspend fun insertProgrammes(rows: List<ProgrammeRow>)

    /**
     * Every programme of [source], listed channel or not: guide keys are "source|channel", and '}'
     * follows '|', so the range is exactly that source's keys and uses the (channel, start) index.
     */
    @Query("DELETE FROM programme WHERE channel >= :source || '|' AND channel < :source || '}'")
    protected abstract suspend fun deleteProgrammes(source: String)

    @Query("DELETE FROM guide_channel WHERE source = :source")
    protected abstract suspend fun deleteChannels(source: String)

    private companion object {
        /** Below SQLite's oldest limit on bound variables (999), with room for the two times. */
        const val MAX_KEYS = 500
    }
}
