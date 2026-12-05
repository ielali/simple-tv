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
 * - A place is kept from [KEEP_FROM_MS] in. Stopping earlier changes nothing: a film that never got
 *   going (no picture yet, or opened by mistake) loses neither its place nor its watched mark.
 * - From [WATCHED_PERCENT] of its length, or when it ran to its end, a title counts as watched: it has
 *   no place and leaves Continue watching.
 * - The file is newest first; Continue watching shows the first [ROW] the TV may show; the file
 *   keeps [MAX].
 * - Times are held to [MAX_TIME_MS] and names to [MAX_NAME] characters with no spaces or addresses in
 *   them, so a file from elsewhere (a backup) can neither overflow the sums nor carry anything else.
 */
object WatchProgress {
    const val KEEP_FROM_MS = 30_000L
    const val WATCHED_PERCENT = 95
    const val ROW = 20
    const val MAX = 500

    /** Longer than any film or episode runs. */
    const val MAX_TIME_MS = 48L * 3_600_000L

    /** Subscription ids are UUIDs and title ids short provider ids or `u` and 16 hex digits. */
    const val MAX_NAME = 128

    /**
     * The file after [type] [id] of [provider] stopped at [positionMs] of [durationMs] (0: unknown); the
     * same file when that changes nothing.
     */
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
        if (!valid(provider, type, id)) return file
        val length = durationMs.coerceIn(0L, MAX_TIME_MS)
        val at = positionMs.coerceIn(0L, MAX_TIME_MS)
        val next = when {
            ended || reachedEnd(at, length) -> WatchPlace(provider, type, id, 0L, length, watched = true, updatedAt = now)
            at >= KEEP_FROM_MS -> WatchPlace(provider, type, id, at, length, watched = false, updatedAt = now)
            else -> return file
        }
        // Saved again where it already was, at the front: the file stays as it is, so nothing on screen
        // reads it again (Continue watching keeps its focus).
        val before = file.places.firstOrNull()
        if (before != null && before.same(provider, type, id) && before == next.copy(updatedAt = before.updatedAt)) return file
        return file.copy(places = (listOf(next) + file.places.filterNot { it.same(provider, type, id) }).take(MAX))
    }

    fun place(file: WatchFile, provider: String, type: CatalogType, id: String): WatchPlace? =
        file.places.firstOrNull { it.same(provider, type, id) }

    /** Where to resume [p] from; null when there is nowhere (none kept, or watched). */
    fun resumeAt(p: WatchPlace?): Long? = p?.takeIf { !it.watched && it.positionMs > 0L }?.positionMs

    /** How much of [p] was watched, 1 to 99; null without a place or a length. */
    fun percent(p: WatchPlace?): Int? {
        val at = resumeAt(p)?.coerceAtMost(MAX_TIME_MS) ?: return null
        val length = p!!.durationMs.coerceAtMost(MAX_TIME_MS).takeIf { it > 0L } ?: return null
        return (at * 100 / length).coerceIn(1L, 99L).toInt()
    }

    /**
     * The places of [type] to resume, newest first: Continue watching takes the first [ROW] of them it
     * may show (a hidden category's or a removed subscription's do not take a seat).
     */
    fun resumable(file: WatchFile, type: CatalogType): Sequence<WatchPlace> =
        file.places.asSequence().filter { it.type == type && resumeAt(it) != null }

    /** A subscription removed: its places go with it. */
    fun forget(file: WatchFile, provider: String): WatchFile = file.copy(places = file.places.filterNot { it.provider == provider })

    /** Only the places of subscriptions still on the TV. */
    fun keepOnly(file: WatchFile, providers: Set<String>): WatchFile = file.copy(places = file.places.filter { it.provider in providers })

    /**
     * The file as Telly writes it, for one that came from elsewhere (a backup): films and series only,
     * names as [record] takes them, one place per title (the first listed, as the file is newest
     * first), times held between 0 and [MAX_TIME_MS] (and none after [now]), watched ones without a
     * place, places past the end counted as watched, places before [KEEP_FROM_MS] dropped, [MAX] at most.
     */
    fun clean(file: WatchFile, now: Long): WatchFile {
        val seen = HashSet<Triple<String, CatalogType, String>>()
        val places = file.places.asSequence()
            .filter { valid(it.provider, it.type, it.id) && seen.add(Triple(it.provider, it.type, it.id)) }
            .mapNotNull { p ->
                val length = p.durationMs.coerceIn(0L, MAX_TIME_MS)
                val at = p.positionMs.coerceIn(0L, MAX_TIME_MS)
                val p2 = p.copy(durationMs = length, updatedAt = p.updatedAt.coerceIn(0L, now.coerceAtLeast(0L)))
                when {
                    p.watched || reachedEnd(at, length) -> p2.copy(positionMs = 0L, watched = true)
                    at >= KEEP_FROM_MS -> p2.copy(positionMs = at)
                    else -> null
                }
            }
            .take(MAX)
            .toList()
        return WatchFile(places = places)
    }

    /** A film's or series' subscription and title, as Telly names them. */
    fun valid(provider: String, type: CatalogType, id: String): Boolean =
        (type == CatalogType.FILM || type == CatalogType.SERIES) && name(provider) && name(id)

    private fun name(s: String) = s.isNotEmpty() && s.length <= MAX_NAME && "://" !in s && s.none { it.isWhitespace() || it.isISOControl() }

    /** Both already held to [MAX_TIME_MS], so the sums cannot overflow. */
    private fun reachedEnd(at: Long, length: Long) = length > 0L && at * 100 >= length * WATCHED_PERCENT

    private fun WatchPlace.same(provider: String, type: CatalogType, id: String) =
        this.provider == provider && this.type == type && this.id == id
}
