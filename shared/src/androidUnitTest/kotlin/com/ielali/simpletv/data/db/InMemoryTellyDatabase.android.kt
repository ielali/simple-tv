package com.ielali.simpletv.data.db

import android.content.ContextWrapper
import androidx.room.Room

// An in-memory database needs no file, so a bare Context stands in for the app's.
actual fun inMemoryTellyDatabase(): TellyDatabase =
    Room.inMemoryDatabaseBuilder(ContextWrapper(null), TellyDatabase::class.java).configured().build()
