package com.ielali.simpletv.data

import kotlinx.serialization.Serializable

/**
 * Where a film (or, from slice 4, an episode) stopped in Full mode: per subscription and title.
 * [positionMs] is 0 when there is no place to resume from; [watched] once it was seen to the end.
 * [durationMs] is the length the player knew, 0 when it did not.
 */
@Serializable
data class WatchPlace(
    val provider: String,
    val type: CatalogType,
    val id: String,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val watched: Boolean = false,
    val updatedAt: Long = 0L,
)

/** `watch_progress.json`: the places, newest first. In the backup (ADR-037). */
@Serializable
data class WatchFile(val version: Int = 1, val places: List<WatchPlace> = emptyList())

/**
 * The rules for resuming in Full mode (M5 slice 3, plan Q4). Simple mode's film and series channels
 * keep their own places (`queue_progress.json`), untouched (S8).
 *
 * - A place is kept from [KEEP_FROM_MS] in; stopping earlier forgets it.
 * - From [WATCHED_PERCENT] of its length, or when it ran to its end, a title counts as watched: it has
 *   no place and leaves Continue watching.
 * - Continue watching shows the [ROW] most recent places; the file keeps [MAX].
 */
object WatchProgress {
    const val KEEP_FROM_MS = 30_000L
    const val WATCHED_PERCENT = 95
    const val ROW = 20
    const val MAX = 500

    /** The file after [type] [id] of [provider] stopped at [positionMs] of [durationMs] (0: unknown). */
    fun record(
        file: WatchFile,
        provider: String,
        type: CatalogType,
        id: String,
        positionMs: Long,
        durationMs: Long,
        now: Long,
        ended: Boolean = false,
    ): WatchFile {
        val before = place(file, provider, type, id)
        val length = durationMs.coerceAtLeast(0L)
        val at = positionMs.coerceAtLeast(0L)
        val next = when {
            ended || reachedEnd(at, length) -> WatchPlace(provider, type, id, 0L, length, watched = true, updatedAt = now)
            at >= KEEP_FROM_MS -> WatchPlace(provider, type, id, at, length, watched = false, updatedAt = now)
            // Stopped early: no place. A title seen before stays seen, where it was in the list.
            before?.watched == true -> before.copy(positionMs = 0L)
            else -> null
        }
        val others = file.places.filterNot { it.same(provider, type, id) }
        val places = when {
            next == null -> others
            // Seen before and stopped early this time: it keeps its place in the list.
            before != null && next.updatedAt == before.updatedAt -> file.places.map { if (it.same(provider, type, id)) next else it }
            else -> listOf(next) + others
        }
        return file.copy(places = places.take(MAX))
    }

    fun place(file: WatchFile, provider: String, type: CatalogType, id: String): WatchPlace? =
        file.places.firstOrNull { it.same(provider, type, id) }

    /** Where to resume [p] from; null when there is nowhere (none kept, or watched). */
    fun resumeAt(p: WatchPlace?): Long? = p?.takeIf { !it.watched && it.positionMs > 0L }?.positionMs

    /** How much of [p] was watched, 1 to 99; null without a place or a length. */
    fun percent(p: WatchPlace?): Int? {
        val at = resumeAt(p) ?: return null
        val length = p!!.durationMs.takeIf { it > 0L } ?: return null
        return (at * 100 / length).toInt().coerceIn(1, 99)
    }

    /** Continue watching: the [ROW] most recent places of [type] to resume, newest first. */
    fun recent(file: WatchFile, type: CatalogType): List<WatchPlace> =
        file.places.filter { it.type == type && resumeAt(it) != null }.sortedByDescending { it.updatedAt }.take(ROW)

    /** A subscription removed: its places go with it. */
    fun forget(file: WatchFile, provider: String): WatchFile = file.copy(places = file.places.filterNot { it.provider == provider })

    /** Only the places of subscriptions still on the TV. */
    fun keepOnly(file: WatchFile, providers: Set<String>): WatchFile = file.copy(places = file.places.filter { it.provider in providers })

    /**
     * The file as Telly writes it, for one that came from elsewhere (a backup): films and series only,
     * no blank names, one place per title (the newest), no negative times, watched ones without a
     * place, places past the end counted as watched, newest first, [MAX] at most.
     */
    fun clean(file: WatchFile): WatchFile {
        val seen = HashSet<Triple<String, CatalogType, String>>()
        val places = file.places
            .filter { (it.type == CatalogType.FILM || it.type == CatalogType.SERIES) && it.provider.isNotBlank() && it.id.isNotBlank() }
            .sortedByDescending { it.updatedAt }
            .filter { seen.add(Triple(it.provider, it.type, it.id)) }
            .mapNotNull { p ->
                val length = p.durationMs.coerceAtLeast(0L)
                val at = p.positionMs.coerceAtLeast(0L)
                when {
                    p.watched || reachedEnd(at, length) -> p.copy(positionMs = 0L, durationMs = length, watched = true)
                    at >= KEEP_FROM_MS -> p.copy(positionMs = at, durationMs = length)
                    else -> null
                }
            }
            .take(MAX)
        return WatchFile(places = places)
    }

    private fun reachedEnd(at: Long, length: Long) = length > 0L && at * 100 >= length * WATCHED_PERCENT

    private fun WatchPlace.same(provider: String, type: CatalogType, id: String) =
        this.provider == provider && this.type == type && this.id == id
}
