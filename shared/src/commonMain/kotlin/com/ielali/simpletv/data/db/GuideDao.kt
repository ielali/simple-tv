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

    /** A channel's programmes in start order (ties in the order written), for My channels' now and next. */
    open suspend fun programmes(channel: String): List<Programme> = programmeRows(channel).map { it.toProgramme() }

    /** Puts [programmes] in place of everything [channel] had (the provider's short guide for one channel). */
    @Transaction
    open suspend fun replaceChannel(channel: String, programmes: List<Programme>) {
        deleteChannelProgrammes(channel)
        addProgrammes(channel, programmes)
    }

    /** Programme lists of every channel whose key starts with [prefix] (the short guides, "short|"). */
    open suspend fun programmesByChannel(prefix: String): Map<String, List<Programme>> =
        prefixRows(prefix).groupBy({ it.channel }, { it.toProgramme() })

    @Query("SELECT * FROM programme WHERE channel = :channel ORDER BY start, seq")
    protected abstract suspend fun programmeRows(channel: String): List<ProgrammeRow>

    @Query("SELECT * FROM programme WHERE substr(channel, 1, length(:prefix)) = :prefix ORDER BY channel, start, seq")
    protected abstract suspend fun prefixRows(prefix: String): List<ProgrammeRow>

    @Query("DELETE FROM programme WHERE channel = :channel")
    protected abstract suspend fun deleteChannelProgrammes(channel: String)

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
}
