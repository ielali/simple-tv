package com.ielali.simpletv.tv

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * What a title's details add to the catalog's facts: from the provider's own details call and, when
 * the household has a key, from TMDB. Every field only when it is known.
 */
data class FilmInfo(
    val plot: String? = null,
    val genres: List<String> = emptyList(),
    val cast: List<String> = emptyList(),
    val director: String? = null,
    /** The official rating in the household's country, else the provider's own label. */
    val rating: String? = null,
    val year: Int? = null,
    val minutes: Int? = null,
    val score: Double? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    /** TMDB marks the title adult (plan Q8). */
    val adult: Boolean = false,
)

/** What the details screen reads; the app answers from the cache database and `MetadataService`. */
interface FilmDetailsData {
    /** Whether the TV may show [film] now: it is still in the catalog and its category is not hidden (F4). */
    suspend fun shown(film: LibraryItem): Boolean

    /** What the TV already holds about [film]; asks nobody. */
    suspend fun held(film: LibraryItem): FilmInfo?

    /**
     * The provider's details, and TMDB's when the household has a key: one call per film opened, kept
     * on the TV (ADR-018). Null when there are none to be had; it may take seconds, and may throw.
     * [early] hears the provider's own details as soon as they are in, while TMDB is still to answer.
     */
    suspend fun fetch(film: LibraryItem, early: suspend (FilmInfo) -> Unit = {}): FilmInfo?

    /** Titles marked adult are not played now: "never play adult titles" is on and hidden categories are not shown. */
    fun adultLocked(): Boolean
}

/**
 * A film's details as they are drawn (board Film-details). [film] holds the catalog's facts, shown at
 * once; [info] fills in as it arrives. The list's facts win where both have one: they are what the
 * row's hero showed a moment ago.
 */
data class FilmDetails(
    val film: LibraryItem,
    val info: FilmInfo? = null,
    /** The details are still on their way. */
    val loading: Boolean = true,
    /** Marked adult while such titles are not played (Q8): no Play until hidden categories are shown. */
    val locked: Boolean = false,
) {
    val year: Int? get() = film.year ?: info?.year
    val minutes: Int? get() = film.minutes ?: info?.minutes
    val score: Double? get() = film.score ?: info?.score
    val poster: String? get() = film.poster ?: info?.poster
    val backdrop: String? get() = info?.backdrop ?: film.backdrop
    val plot: String? get() = info?.plot
    val genres: List<String> get() = info?.genres?.takeIf { it.isNotEmpty() } ?: film.genres
    val cast: List<String> get() = info?.cast.orEmpty()
    val director: String? get() = info?.director
    val rating: String? get() = info?.rating
}

/** [play]: OK on Play, the film to play. [closed]: BACK left the details. */
data class FilmDetailsResult(val handled: Boolean, val play: LibraryItem? = null, val closed: Boolean = false)

/**
 * A film's details (M5 slice 2, board Film-details). Pure: the screen draws [state] and the shell
 * hands it the remote keys while it is open.
 *
 * - Nothing of a film shows until the TV has checked it may show it now (F4): a poster or result left
 *   on screen from before its category was hidden opens nothing. The check reads the TV's own
 *   database and asks nobody; one that fails counts as no.
 * - Then the catalog's facts show at once. What the TV already holds comes next, then the provider's
 *   details, then TMDB's. Play never waits for any of it, and a call that fails leaves the facts and Play.
 * - Focus is on Play, the only button until resume comes (slice 3). OK plays; BACK returns to the
 *   poster or the search result the film was opened from.
 * - A title TMDB marks adult has no Play while such titles are not played (Q8).
 */
class FilmDetailsController(
    private val scope: CoroutineScope,
    private val data: FilmDetailsData,
) {
    private val _state = MutableStateFlow<FilmDetails?>(null)
    /** The film whose details are open, or null. */
    val state: StateFlow<FilmDetails?> = _state.asStateFlow()

    /** The open film turned out to be one that is not played now: a player already started for it stops. */
    var locked: () -> Unit = {}

    /** The open film may no longer be shown (its category is hidden again, it left the catalog): the details closed. */
    var gone: () -> Unit = {}

    /** A film was asked for and the TV is still checking that it may show it: the screen under it takes no key. */
    val opening: Boolean get() = pending != null

    /** The film that is open, or on its way to being. */
    val target: LibraryItem? get() = _state.value?.film ?: pending

    private var pending: LibraryItem? = null
    /** Counts the films opened and closed: what was read for an earlier one is dropped when it lands. */
    private var gen = 0
    /** Counts the rechecks of the open film: an earlier one's answer is dropped. */
    private var checks = 0
    /** Counts the times details landed, so a recheck can tell that newer ones came while it read. */
    private var landings = 0
    private var openJob: Job? = null
    private var checkJob: Job? = null

    fun open(film: LibraryItem) {
        close()
        val token = gen
        pending = film
        openJob = scope.launch {
            val shown = allowed(film)
            if (token != gen) return@launch
            pending = null
            if (!shown) {
                gone()
                return@launch
            }
            _state.value = FilmDetails(film)
            val held = quietly { data.held(film) }
            if (token != gen) return@launch
            land(held, loading = true)
            // A call that fails leaves what is on screen, and Play.
            val fetched = quietly { data.fetch(film) { part -> if (token == gen) landPart(part) } }
            if (token != gen) return@launch
            land(fetched ?: _state.value?.info, loading = false)
        }
    }

    fun close() {
        gen++
        openJob?.cancel(); checkJob?.cancel()
        pending = null
        _state.value = null
    }

    /**
     * What the TV may show or play has changed (the PIN's reveal began or ended, the page hid a
     * category, a catalog came): the open film is checked again, and closes if it may not be shown.
     * A details call in flight is left to finish: one opening asks the provider once (ADR-018).
     */
    fun recheck() {
        // Still being checked, under the rule as it was: checked again from the start. Nothing has been asked yet.
        pending?.let { open(it); return }
        val film = _state.value?.film ?: return
        val token = gen
        val check = ++checks
        checkJob?.cancel()
        checkJob = scope.launch {
            val shown = allowed(film)
            if (token != gen || check != checks) return@launch
            if (!shown) {
                close()
                gone()
                return@launch
            }
            val seen = landings
            val held = quietly { data.held(film) }
            if (token != gen || check != checks) return@launch
            // Details that landed while this read was out are newer than it, and were judged by the new rule.
            if (seen != landings) return@launch
            val s = _state.value ?: return@launch
            land(held ?: s.info, loading = s.loading)
        }
    }

    /** Whether the TV may show [film]. A check that fails says no: nothing is shown on a guess (F4). */
    private suspend fun allowed(film: LibraryItem): Boolean = quietly { data.shown(film) } ?: false

    /** [block]'s answer, or null when it failed; a coroutine that was cancelled stops here. */
    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }

    /**
     * The provider's own details, in before TMDB's. They know nothing of TMDB's adult mark, so they
     * never take it off: Play does not come back until TMDB has answered.
     */
    private fun landPart(part: FilmInfo) {
        val s = _state.value ?: return
        land(if (s.info?.adult == true) part.copy(adult = true) else part, loading = true)
    }

    private fun land(info: FilmInfo?, loading: Boolean) {
        val s = _state.value ?: return
        landings++
        val lock = info?.adult == true && data.adultLocked()
        _state.value = s.copy(info = info, loading = loading, locked = lock)
        if (lock && !s.locked) locked()
    }

    fun onKey(key: RemoteKey?, repeat: Boolean = false): FilmDetailsResult {
        val s = _state.value
        if (s == null && pending == null) return NOT_HANDLED
        // Volume, mute and power have no name here and reach the TV (A1).
        if (key == null) return NOT_HANDLED
        return when (key) {
            RemoteKey.HOME, RemoteKey.TV -> NOT_HANDLED
            // The shell tunes My channels with a number (F3).
            in RemoteKey.DIGITS -> NOT_HANDLED
            // While the film is still being checked there is nothing to play: the key is kept, no more.
            RemoteKey.OK, RemoteKey.PLAY, RemoteKey.PLAY_PAUSE ->
                if (repeat || s == null || s.locked) HANDLED else FilmDetailsResult(true, play = s.film)
            RemoteKey.BACK, RemoteKey.ESCAPE -> if (repeat) HANDLED else { close(); FilmDetailsResult(true, closed = true) }
            else -> HANDLED
        }
    }

    /** A touch on Play: the film to play, or null when there is none to play. */
    fun tapPlay(): LibraryItem? = _state.value?.takeIf { !it.locked }?.film

    private companion object {
        val HANDLED = FilmDetailsResult(true)
        val NOT_HANDLED = FilmDetailsResult(false)
    }
}
