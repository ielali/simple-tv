package com.ielali.simpletv.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Where films and episodes stopped in Full mode (M5 slices 3 and 4): `watch_progress.json`, by WatchProgress's rules.
 * Simple mode's film and series channels keep theirs in `queue_progress.json` (S8).
 *
 * A change shows in [file] at once, so the screens read the place a film has just left even before it
 * is on disk; the file is written after, in order, on [scope] (the app's, so a save as the screen goes
 * is not lost with it), the latest state each time. Only subscriptions [known] to the TV keep places:
 * one removed while its film still played is not brought back by that film's last save, and those
 * left from before (a restore without this file) go at the start.
 */
class WatchStore(
    private val path: File,
    scope: CoroutineScope,
    private val known: (String) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    /** False while a restore waits half done (RestoreJournal): its subscriptions may not be in place yet. */
    prune: Boolean = true,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val store = JsonStore(path, WatchFile.serializer()) { WatchFile() }
    private val _file = MutableStateFlow(store.current())
    private val lock = Any()
    private val dirty = Channel<Unit>(Channel.CONFLATED)

    val file: StateFlow<WatchFile> = _file

    init {
        scope.launch(io) {
            for (signal in dirty) {
                val latest = _file.value
                runCatching { store.replace(latest) }
            }
        }
        if (prune) change { WatchProgress.keepOnly(it, it.places.map { p -> p.provider }.filterTo(HashSet(), known)) }
    }

    fun current(): WatchFile = _file.value

    /** [episode]: the episode of series [id] (slice 4); null for a film. */
    fun record(provider: String, type: CatalogType, id: String, positionMs: Long, durationMs: Long, ended: Boolean, episode: String? = null) {
        // Asked under the lock [forget] takes: a subscription removed while this save runs is
        // either forgotten after it or not on the TV when it looks.
        change { if (known(provider)) WatchProgress.record(it, provider, type, id, positionMs, durationMs, clock(), ended, episode) else it }
    }

    /** A subscription was removed: where its films stopped goes with it. */
    fun forget(provider: String) = change { WatchProgress.forget(it, provider) }

    private fun change(f: (WatchFile) -> WatchFile) {
        val changed = synchronized(lock) {
            val before = _file.value
            val after = f(before)
            _file.value = after
            after != before
        }
        if (changed) dirty.trySend(Unit)
    }

    /**
     * watch_progress.json in a backup (ADR-037): the places as the TV shows them now, though the last
     * of them may not be on disk yet; none when the TV has never kept one.
     */
    val backup: BackedUpFile = object : BackedUpFile {
        override val name = "watch_progress.json"
        override suspend fun snapshot(): ByteArray? {
            val now = _file.value
            if (now.places.isEmpty() && !path.isFile) return null
            return withContext(io) { json.encodeToString(WatchFile.serializer(), now).toByteArray() }
        }
    }

    private val json = Json { prettyPrint = true; encodeDefaults = true }
}
