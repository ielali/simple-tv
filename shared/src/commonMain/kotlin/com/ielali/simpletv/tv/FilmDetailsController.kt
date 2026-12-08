package com.ielali.simpletv.tv

import com.ielali.simpletv.data.WatchPlace
import com.ielali.simpletv.data.WatchProgress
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
    /** The YouTube video id of its trailer, from TMDB or the provider (M7b slice 5). */
    val trailer: String? = null,
)

/** What the details screen reads; the app answers from the cache database and `MetadataService`. */
interface FilmDetailsData {
    /** Whether the TV may show [film] now: it is still in the catalog and its category is not hidden (F4). */
    suspend fun shown(film: LibraryItem): Boolean

    /** The PIN is showing hidden categories now. Asked without a read, the moment it may have changed. */
    fun hiddenShown(): Boolean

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

    /** Where [film] stopped last time (slice 3); the TV's own file, already in memory. */
    fun place(film: LibraryItem): WatchPlace? = null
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
    /** Where it stopped last time: Resume from there, or Start over. Null: Play alone. */
    val resumeMs: Long? = null,
    /** How much of it was watched, 1 to 99, when its length is known. */
    val percent: Int? = null,
    /** The button in focus: 0 is Resume (or Play), 1 Start over, then Trailer. */
    val button: Int = 0,
    /**
     * Trailer was the button chosen: focus goes back to it when details read again drop the trailer
     * for a moment and bring it back. Moving off it with the arrows forgets it.
     */
    val onTrailer: Boolean = false,
    /** TMDB's adult mark is still to come while adult titles are not played: no trailer until it is (F4). */
    val unsure: Boolean = false,
) {
    /** Resume and Start over, or Play: the buttons that play the film. */
    val playButtons: Int get() = if (resumeMs != null) 2 else 1

    /**
     * The trailer's YouTube id, when there is one and the film may be played now: a locked title
     * offers none, nor one whose adult mark is still to come (F4).
     */
    val trailer: String? get() = if (locked || unsure) null else info?.trailer

    /** Focus on button [i], remembered by what it is. */
    fun focus(i: Int): FilmDetails = copy(button = i, onTrailer = isTrailer(i))

    /** The buttons drawn: Resume and Start over, or Play; then Trailer when there is one (M7b slice 5). */
    val buttons: Int get() = playButtons + if (trailer != null) 1 else 0

    /** Whether button [i] is Trailer. */
    fun isTrailer(i: Int): Boolean = trailer != null && i == playButtons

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

/**
 * [play]: OK on Resume, Start over or Play, the film to play from [fromMs]. [trailer]: OK on Trailer,
 * the YouTube id to play for [trailerOf]. [closed]: BACK left the details.
 */
data class FilmDetailsResult(
    val handled: Boolean,
    val play: LibraryItem? = null,
    val fromMs: Long = 0L,
    val closed: Boolean = false,
    val trailer: String? = null,
    val trailerOf: LibraryItem? = null,
)

/**
 * A film's details (M5 slice 2, board Film-details). Pure: the screen draws [state] and the shell
 * hands it the remote keys while it is open.
 *
 * - Nothing of a film shows until the TV has checked it may show it now (F4): a poster or result left
 *   on screen from before its category was hidden opens nothing. The check reads the TV's own
 *   database and asks nobody; one that fails counts as no.
 * - Then the catalog's facts show, with what the TV already holds about the film: that is read first
 *   too, since it may hold TMDB's adult mark, and a marked title never offers Play for a moment (Q8).
 *   The provider's details come next, then TMDB's. Play never waits for a call, and a call that fails
 *   leaves the facts and Play.
 * - Details opened, or asked for, while the PIN showed hidden categories close the moment they
 *   hide again ([recheck]), and a film playing over them stops: whatever category the film is in,
 *   and with no read of the database, since Telly may be back in front before one answers. So the
 *   rows and the search results under them go too (ADR-036).
 * - Focus lands on Resume ("Resume from 41:12") when the film stopped part way, with Start over
 *   beside it, else on Play. OK plays; BACK returns to the poster or the search result the film was
 *   opened from.
 * - A title TMDB marks adult has no Play while such titles are not played (Q8).
 * - Trailer (M7b slice 5) comes after them when the details name one. It arrives with the details,
 *   after the buttons before it: focus stays where it was. A locked title offers none, nor one whose
 *   adult mark is still to come while adult titles are not played (F4). Focus on Trailer is kept by
 *   name, so details read again that drop it for a moment give it back.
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

    /** The title has been checked and its details show: a series reads its episodes from here (slice 4). */
    var opened: (LibraryItem) -> Unit = {}

    /** A film was asked for and the TV is still checking that it may show it: the screen under it takes no key. */
    val opening: Boolean get() = pending != null

    /** The film that is open, or on its way to being. */
    val target: LibraryItem? get() = _state.value?.film ?: pending

    private var pending: LibraryItem? = null
    /** Counts the films opened and closed: what was read for an earlier one is dropped when it lands. */
    private var gen = 0
    /** Counts the rechecks of the open film: an earlier one's answer is dropped. */
    private var checks = 0
    /**
     * Hidden categories were shown when the film was asked for, or at some moment since: it closes
     * when they hide again, open or still being checked. Set anew for every film asked for.
     */
    private var underReveal = false
    private var openJob: Job? = null
    private var checkJob: Job? = null

    /** What a read gave; without one, the read failed. A read may rightly give null. */
    private class Got<T>(val value: T)

    fun open(film: LibraryItem) {
        close()
        val token = gen
        pending = film
        underReveal = data.hiddenShown()
        openJob = scope.launch {
            val shown = allowed(film)
            if (token != gen) return@launch
            // What the TV holds is read before anything of the film shows: it may hold TMDB's adult mark (Q8).
            val held = if (shown) quietly { Got(data.held(film)) } else null
            if (token != gen) return@launch
            pending = null
            // A film the TV may not show, or a read that failed, opens nothing. Nor does one asked
            // for while the PIN showed hidden categories that have hidden since, though word of it
            // may still be on its way here: the poster it was asked from, whose name and picture
            // the details would show, may be one only they showed, wherever else the film is listed.
            if (held == null || revealOver()) {
                gone()
                return@launch
            }
            val lock = held.value?.adult == true && data.adultLocked()
            _state.value = withPlace(FilmDetails(film, held.value, loading = true, locked = lock, unsure = data.adultLocked()))
            opened(film)
            if (lock) locked()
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
     *
     * What the PIN's reveal allowed ends here and now, before any read: details opened while hidden
     * categories were shown close, an adult title loses Play, and [gone] and [locked] stop a player
     * already started. The rest is read again. A details call in flight is left to finish: one
     * opening asks the provider once (ADR-018).
     */
    fun recheck() {
        // Still being checked, under the rule as it was: checked again from the start, unless it was
        // asked for under a reveal that is over. Nothing has been asked yet.
        pending?.let {
            if (revealOver()) {
                close()
                gone()
            } else {
                open(it)
            }
            return
        }
        val film = _state.value?.film ?: return
        if (revealOver()) {
            close()
            gone()
            return
        }
        relock()
        val token = gen
        val check = ++checks
        checkJob?.cancel()
        checkJob = scope.launch {
            val shown = allowed(film)
            if (token != gen || check != checks) return@launch
            // The read may have been answered while hidden categories were still shown.
            if (!shown || revealOver()) {
                close()
                gone()
                return@launch
            }
            // Details still on their way are newer than anything the TV holds: the provider's may be
            // on screen and not kept yet. They are judged by the rule as it is when they land.
            if (_state.value?.loading != false) {
                relock()
                return@launch
            }
            val held = quietly { data.held(film) }
            if (token != gen || check != checks) return@launch
            val s = _state.value ?: return@launch
            land(held ?: s.info, loading = false)
        }
    }

    /**
     * Hidden categories have hidden again over a film that was open while the PIN showed them. Asked
     * whenever that may have changed; while they are shown it marks the film on screen as such a one.
     */
    private fun revealOver(): Boolean {
        if (data.hiddenShown()) {
            underReveal = true
            return false
        }
        return underReveal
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
        val lock = info?.adult == true && data.adultLocked()
        // Until TMDB has answered, the provider's trailer may be an adult title's (F4).
        val next = s.copy(info = info, loading = loading, locked = lock, unsure = loading && data.adultLocked())
        // Trailer may go (the title locked, details read again): focus stays on a button that is
        // there, and goes back to Trailer when it returns.
        val button = if (s.onTrailer && next.trailer != null) next.playButtons else s.button.coerceIn(0, next.buttons - 1)
        _state.value = next.copy(button = button)
        if (lock && !s.locked) locked()
    }

    /** Whether the film on screen may be played, by the rule as it is now. */
    private fun relock() {
        val s = _state.value ?: return
        land(s.info, s.loading)
    }

    /** The film's place may have changed (it played, and stopped or ended): read again, focus on the first button. */
    fun placeChanged() {
        val s = _state.value ?: return
        _state.value = withPlace(s)
    }

    private fun withPlace(s: FilmDetails): FilmDetails {
        val p = data.place(s.film)
        return s.copy(resumeMs = WatchProgress.resumeAt(p), percent = WatchProgress.percent(p), button = 0, onTrailer = false)
    }

    /** What OK on button [i] plays, from where: the film, or its trailer. */
    private fun start(s: FilmDetails, i: Int): FilmDetailsResult = when {
        s.locked || i !in 0 until s.buttons -> HANDLED
        s.isTrailer(i) -> FilmDetailsResult(true, trailer = s.trailer, trailerOf = s.film)
        else -> FilmDetailsResult(true, play = s.film, fromMs = if (i == 0) s.resumeMs ?: 0L else 0L)
    }

    fun onKey(key: RemoteKey?, repeat: Boolean = false, rtl: Boolean = false): FilmDetailsResult {
        val s = _state.value
        if (s == null && pending == null) return NOT_HANDLED
        // Volume, mute and power have no name here and reach the TV (A1).
        if (key == null) return NOT_HANDLED
        return when (key) {
            RemoteKey.HOME, RemoteKey.TV -> NOT_HANDLED
            // The shell tunes My channels with a number (F3).
            in RemoteKey.DIGITS -> NOT_HANDLED
            // While the film is still being checked there is nothing to play: the key is kept, no more.
            RemoteKey.OK -> if (repeat || s == null) HANDLED else start(s, s.button)
            // The media keys play from where it stopped, whichever button has focus.
            RemoteKey.PLAY, RemoteKey.PLAY_PAUSE -> if (repeat || s == null) HANDLED else start(s, 0)
            RemoteKey.LEFT, RemoteKey.RIGHT -> {
                if (s != null) {
                    val dir = if ((key == RemoteKey.RIGHT) != rtl) 1 else -1
                    _state.value = s.focus((s.button + dir).coerceIn(0, s.buttons - 1))
                }
                HANDLED
            }
            RemoteKey.BACK, RemoteKey.ESCAPE -> if (repeat) HANDLED else { close(); FilmDetailsResult(true, closed = true) }
            else -> HANDLED
        }
    }

    /** A touch on Resume (or Play): the film to play, or null when there is none to play. */
    fun tapPlay(): LibraryItem? = tapButton(0).play

    /**
     * A touch on button [i] (or TalkBack's): 0 Resume or Play, 1 Start over, then Trailer. Focus moves
     * to it first, as the arrows would, so BACK from the trailer lands on Trailer.
     */
    fun tapButton(i: Int): FilmDetailsResult {
        val s = _state.value ?: return HANDLED
        if (i !in 0 until s.buttons) return HANDLED
        val chosen = s.focus(i)
        _state.value = chosen
        return start(chosen, i)
    }

    private companion object {
        val HANDLED = FilmDetailsResult(true)
        val NOT_HANDLED = FilmDetailsResult(false)
    }
}
