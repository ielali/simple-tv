package com.ielali.simpletv.data.db

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

/**
 * Telly's cache database (ADR-038): catalogs, episodes and the guide. Only caches live here, so
 * a new schema version rebuilds it rather than migrating, and it is never in the backup.
 */
@Database(
    entities = [CatalogInfoRow::class, CatalogItemRow::class, ItemSourceRow::class, EmptyCategoryRow::class, EpisodeRow::class, GuideChannelRow::class, ProgrammeRow::class],
    // 4 (M7b): provider numbers and empty live categories.
    version = 4,
    exportSchema = true,
)
@ConstructedBy(TellyDatabaseConstructor::class)
abstract class TellyDatabase : RoomDatabase() {
    abstract fun catalog(): CatalogDao
    abstract fun guide(): GuideDao

    companion object {
        /** The database file's name, in a directory each platform picks (not backed up). */
        const val FILE_NAME = "telly.db"
    }
}

// Room's compiler writes the actual objects for each platform.
@Suppress("NO_ACTUAL_FOR_EXPECT", "KotlinNoActualForExpect")
expect object TellyDatabaseConstructor : RoomDatabaseConstructor<TellyDatabase> {
    override fun initialize(): TellyDatabase
}

/** The same SQLite on every platform, queries off the main thread, and caches rebuilt on a schema change. */
fun RoomDatabase.Builder<TellyDatabase>.configured(): RoomDatabase.Builder<TellyDatabase> =
    setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .fallbackToDestructiveMigration(dropAllTables = true)
