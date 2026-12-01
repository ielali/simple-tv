package com.ielali.simpletv.data.db

import android.content.Context
import androidx.room.Room
import java.io.File

/** Opens the cache database in the app's no-backup directory, outside Android's backup. */
fun openTellyDatabase(context: Context): TellyDatabase {
    val app = context.applicationContext
    val file = File(app.noBackupFilesDir, TellyDatabase.FILE_NAME)
    return Room.databaseBuilder<TellyDatabase>(app, file.absolutePath).configured().build()
}
