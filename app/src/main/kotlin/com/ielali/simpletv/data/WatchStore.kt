package com.ielali.simpletv.data

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Where films stopped in Full mode (M5 slice 3): `watch_progress.json`, by WatchProgress's rules.
 * Simple mode's film and series channels keep theirs in `queue_progress.json` (S8).
 */
class WatchStore(context: Context, private val clock: () -> Long = System::currentTimeMillis) {
    private val store = JsonStore(File(context.filesDir, "watch_progress.json"), WatchFile.serializer()) { WatchFile() }

    val file: StateFlow<WatchFile> = store.value

    fun current(): WatchFile = store.current()

    suspend fun record(provider: String, type: CatalogType, id: String, positionMs: Long, durationMs: Long, ended: Boolean) {
        store.update { WatchProgress.record(it, provider, type, id, positionMs, durationMs, clock(), ended) }
    }

    /** A subscription was removed: where its films stopped goes with it. */
    suspend fun forget(provider: String) {
        if (current().places.none { it.provider == provider }) return
        store.update { WatchProgress.forget(it, provider) }
    }

    /** watch_progress.json in a backup (ADR-037). */
    val backup: BackedUpFile = store.backup("watch_progress.json")
}
