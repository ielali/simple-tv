package com.ielali.simpletv.data

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** App-wide settings, one small JSON file. */
class SettingsRepository(context: Context) {
    private val store = JsonStore(File(context.filesDir, "settings.json"), AppSettings.serializer()) { AppSettings() }
    val settings: StateFlow<AppSettings> = store.value
    fun current(): AppSettings = store.current()

    /** settings.json in a backup (ADR-037). */
    val backup: BackedUpFile = store.backup("settings.json")
    suspend fun replace(settings: AppSettings): AppSettings = store.replace(settings)

    /** Reads, changes and writes as one step, so a change made meanwhile is not undone. */
    suspend fun update(change: (AppSettings) -> AppSettings): AppSettings = store.update(change)
}
