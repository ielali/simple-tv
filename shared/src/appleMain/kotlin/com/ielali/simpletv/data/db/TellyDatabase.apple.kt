package com.ielali.simpletv.data.db

import androidx.room.Room
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDomainMask

/** Opens the cache database in the app's caches directory, which the system may clear and never backs up. */
@OptIn(ExperimentalForeignApi::class)
fun openTellyDatabase(): TellyDatabase {
    val dir = NSFileManager.defaultManager.URLForDirectory(NSCachesDirectory, NSUserDomainMask, null, true, null)
    val path = requireNotNull(dir?.path) { "no caches directory" } + "/" + TellyDatabase.FILE_NAME
    return Room.databaseBuilder<TellyDatabase>(name = path).configured().build()
}
