package com.ielali.simpletv.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * Where films stopped in Full mode (M5 slice 3): `watch_progress.json`, by WatchProgress's rules.
 * Simple mode's film and series channels keep theirs in `queue_progress.json` (S8).
 *
 * A change shows in [file] at once, so the screens read the place a film has just left even before it
 * is on disk; the file is written after, in order, on [scope] (the app's, so a save as the screen goes
 * is not lost with it), the latest state each time. Only subscriptions [known] to the TV keep places:
 * one removed while its film still played is not brought back by that film's last save, and those
 * left from before (a restore without this file) go at the start.
 */
class WatchStore(
    path: File,
    scope: CoroutineScope,
    private val known: (String) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    /** False while a restore waits half done (RestoreJournal): its subscriptions may not be in place yet. */
    prune: Boolean = true,
    io: CoroutineDispatcher = Dispatchers.IO,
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

    fun record(provider: String, type: CatalogType, id: String, positionMs: Long, durationMs: Long, ended: Boolean) {
        if (!known(provider)) return
        change { WatchProgress.record(it, provider, type, id, positionMs, durationMs, clock(), ended) }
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

    /** watch_progress.json in a backup (ADR-037): as last written. */
    val backup: BackedUpFile = store.backup("watch_progress.json")
}
