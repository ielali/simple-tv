package com.ielali.simpletv.data.db

import androidx.room.Room

actual fun inMemoryTellyDatabase(): TellyDatabase =
    Room.inMemoryDatabaseBuilder<TellyDatabase>().configured().build()
