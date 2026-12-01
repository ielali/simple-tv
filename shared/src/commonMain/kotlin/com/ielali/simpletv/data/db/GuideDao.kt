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
        deleteProgrammes(source)
        deleteChannels(source)
        insertChannels(channels.map(CatalogRows::channel))
        insertProgrammes(programmes.flatMap { (key, list) -> list.map { CatalogRows.programme(key, it) } })
    }

    open suspend fun channels(): List<GuideChannel> = channelRows().map { it.toChannel() }

    /** What is on [channel] at [at]: of the programmes running then, the one that started last. */
    open suspend fun now(channel: String, at: Long): Programme? = nowRow(channel, at)?.toProgramme()

    /** The first programme starting once the current one ends (or at [at] when nothing is on). */
    open suspend fun next(channel: String, at: Long): Programme? = nextRow(channel, at)?.toProgramme()

    /** Drops programmes that ended by [before]. */
    @Query("DELETE FROM programme WHERE stop <= :before")
    abstract suspend fun prune(before: Long)

    @Query("SELECT COUNT(*) FROM programme")
    abstract suspend fun programmeCount(): Int

    @Query("SELECT * FROM programme WHERE channel = :channel AND start <= :at AND stop > :at ORDER BY start DESC LIMIT 1")
    protected abstract suspend fun nowRow(channel: String, at: Long): ProgrammeRow?

    @Query(
        """SELECT * FROM programme WHERE channel = :channel AND start >= COALESCE(
             (SELECT stop FROM programme WHERE channel = :channel AND start <= :at AND stop > :at ORDER BY start DESC LIMIT 1), :at)
           ORDER BY start LIMIT 1""",
    )
    protected abstract suspend fun nextRow(channel: String, at: Long): ProgrammeRow?

    @Query("SELECT * FROM guide_channel")
    protected abstract suspend fun channelRows(): List<GuideChannelRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertChannels(rows: List<GuideChannelRow>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertProgrammes(rows: List<ProgrammeRow>)

    @Query("DELETE FROM programme WHERE channel IN (SELECT `key` FROM guide_channel WHERE source = :source)")
    protected abstract suspend fun deleteProgrammes(source: String)

    @Query("DELETE FROM guide_channel WHERE source = :source")
    protected abstract suspend fun deleteChannels(source: String)
}
