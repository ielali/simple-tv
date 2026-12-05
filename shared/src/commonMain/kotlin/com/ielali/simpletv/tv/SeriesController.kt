package com.ielali.simpletv.tv

import com.ielali.simpletv.data.Episode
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

/** What the series screen reads besides a title's details; the app answers from the cache database. */
interface SeriesData : FilmDetailsData {
    /** The episodes the TV already holds, in the provider's order; asks nobody. */
    suspend fun storedEpisodes(series: LibraryItem): List<Episode>

    /**
     * Asks the provider for the series' episodes and keeps them on the TV. Null when it could not be
     * asked or did not answer; may take seconds, and may throw.
     */
    suspend fun fetchEpisodes(series: LibraryItem): List<Episode>?

    /** Each episode's place, by episode id (`watch_progress.json`, already in memory). */
    fun episodePlaces(series: LibraryItem): Map<String, WatchPlace>
}

/** The pure rules of a series' episodes: seasons, the next one, and where Play starts. */
object SeriesEpisodes {
    /** The seasons in the provider's order, each once. */
    fun seasons(episodes: List<Episode>): List<Int> = episodes.map { it.season }.distinct()

    /**
     * The stored episodes after a refresh brought [answer]: its episodes in its order, then the stored
     * ones it no longer lists, in season and episode order, each id once. A Simple-mode series channel may
     * rest on any stored episode (S8), so a shorter answer takes none away.
     */
    fun kept(stored: List<Episode>, answer: List<Episode>): List<Episode> {
        val ids = answer.mapTo(HashSet()) { it.id }
        return (answer + stored.filter { it.id !in ids }).distinctBy { it.id }
            .sortedWith(compareBy<Episode>({ it.season }, { it.episode }))
    }

    /** The episode after [id] in the provider's order, across seasons; null after the last. */
    fun next(episodes: List<Episode>, id: String): Episode? {
        val i = episodes.indexOfFirst { it.id == id }
        return if (i < 0) null else episodes.getOrNull(i + 1)
    }

    /**
     * Where Play starts: the episode the series is on ([last], its newest place) from where it stopped;
     * after one watched to its end, the next; else the first.
     */
    fun target(episodes: List<Episode>, places: Map<String, WatchPlace>, last: WatchPlace?): SeriesTarget? {
        val first = episodes.firstOrNull() ?: return null
        val on = last?.episode?.let { id -> episodes.firstOrNull { it.id == id } } ?: return SeriesTarget(first, 0L, SeriesTarget.Kind.FIRST)
        WatchProgress.resumeAt(last)?.let { return SeriesTarget(on, it, SeriesTarget.Kind.RESUME) }
        if (last.watched) {
            val next = next(episodes, on.id) ?: return SeriesTarget(first, 0L, SeriesTarget.Kind.FIRST)
            return SeriesTarget(next, WatchProgress.resumeAt(places[next.id]) ?: 0L, SeriesTarget.Kind.NEXT)
        }
        return SeriesTarget(first, 0L, SeriesTarget.Kind.FIRST)
    }
}

/** The button's episode: "Resume S2 E3" ([Kind.RESUME]), "Play S2 E4" ([Kind.NEXT]) or "Play" ([Kind.FIRST]). */
data class SeriesTarget(val episode: Episode, val fromMs: Long, val kind: Kind) {
    enum class Kind { RESUME, NEXT, FIRST }
}

/** [FAILED]: the episodes could not be read and the TV holds none; [EMPTY]: the provider lists none. Both offer Try again. */
enum class SeriesStatus { LOADING, READY, EMPTY, FAILED }

/** The button (Resume, Play or Try again), the season chips, or the episode list. */
enum class SeriesFocus { BUTTON, SEASONS, EPISODES }

/** What an episode's row says: Watched, "Stopped at 12:14" with a bar, or its length. */
sealed interface EpisodeMark {
    data object Watched : EpisodeMark
    data class Stopped(val atMs: Long, val percent: Int?) : EpisodeMark
    data object None : EpisodeMark
}

data class SeriesState(
    val series: LibraryItem,
    val status: SeriesStatus = SeriesStatus.LOADING,
    val episodes: List<Episode> = emptyList(),
    val seasons: List<Int> = emptyList(),
    /** The season chip chosen: its episodes are the list. */
    val season: Int = 0,
    val focus: SeriesFocus = SeriesFocus.BUTTON,
    /** The episode in focus in the list, or the one the list rests on. */
    val episode: Int = 0,
    val target: SeriesTarget? = null,
    val places: Map<String, WatchPlace> = emptyMap(),
) {
    /** The chosen season's episodes, as the list draws them. */
    val shown: List<Episode> get() = seasons.getOrNull(season)?.let { n -> episodes.filter { it.season == n } }.orEmpty()

    fun mark(e: Episode): EpisodeMark {
        val p = places[e.id] ?: return EpisodeMark.None
        if (p.watched) return EpisodeMark.Watched
        val at = WatchProgress.resumeAt(p) ?: return EpisodeMark.None
        return EpisodeMark.Stopped(at, WatchProgress.percent(p))
    }
}

/**
 * A series (M5 slice 4, board Series): its poster and facts, season chips, the chosen season's
 * episodes, and the button that plays where the series is. Pure: the screen draws [details] and
 * [state], the shell hands it the remote keys while it is open.
 *
 * - The title is gated as a film's details are (F4, Q8): nothing shows until the TV has checked it may
 *   show the series, it closes when its category hides again, and a series TMDB marks adult has no
 *   Play while such titles are not played. That is [FilmDetailsController]'s, held inside.
 * - Episodes show from the TV's database at once. The provider is asked again the first time a series
 *   is opened after Telly starts, so new episodes appear; its answer keeps every mark (they go by
 *   episode id). With none on the TV, the screen says it is loading; a call that fails says so, with
 *   one action, Try again (A2), as does a provider listing none.
 * - Focus lands on the button: "Resume S2 E3" when an episode stopped part way, "Play S2 E4" after one
 *   watched to its end, else Play (the first episode). Its season's chip is chosen. UP goes to the
 *   chips, the end-side arrow to the episodes; BACK returns to the poster or search result.
 */
class SeriesController(
    private val scope: CoroutineScope,
    private val data: SeriesData,
) {
    private val core = FilmDetailsController(scope, data)

    /** The series' title and facts, as a film's details are drawn; null until it may be shown. */
    val details: StateFlow<FilmDetails?> get() = core.state

    private val _state = MutableStateFlow<SeriesState?>(null)
    /** Its episodes and focus; null when no series is open. */
    val state: StateFlow<SeriesState?> = _state.asStateFlow()

    /** The series turned out to be one that is not played now: an episode already playing stops. */
    var locked: () -> Unit = {}

    /** The series may no longer be shown: the screen closed, and an episode playing stops. */
    var gone: () -> Unit = {}

    /** A series was asked for and the TV is still checking that it may show it. */
    val opening: Boolean get() = core.opening

    /** The series open, or on its way to being. */
    val target: LibraryItem? get() = core.target

    /** Series whose episodes the provider gave since Telly started: not asked again until it starts anew. */
    private val asked = HashSet<String>()
    private var job: Job? = null
    /** Counts the series opened and the reads started: an earlier one's answer is dropped. */
    private var gen = 0

    init {
        core.opened = ::landed
        core.locked = { locked() }
        core.gone = {
            job?.cancel(); gen++
            _state.value = null
            gone()
        }
    }

    fun open(series: LibraryItem) {
        close()
        core.open(series)
    }

    fun close() {
        job?.cancel(); gen++
        core.close()
        _state.value = null
    }

    /** What the TV may show or play has changed: see [FilmDetailsController.recheck]. */
    fun recheck() = core.recheck()

    /** Where episodes stopped has changed: the marks and the button follow, focus on the button. */
    fun placeChanged() {
        val s = _state.value ?: return
        if (s.status != SeriesStatus.READY) return
        _state.value = landing(s.copy(places = data.episodePlaces(s.series)))
    }

    private fun landed(series: LibraryItem) {
        val token = ++gen
        _state.value = SeriesState(series)
        job = scope.launch {
            val stored = quietly { data.storedEpisodes(series) }.orEmpty()
            if (token != gen) return@launch
            if (stored.isNotEmpty()) show(stored)
            if (series.key in asked && stored.isNotEmpty()) return@launch
            fetch(series, token)
        }
    }

    private suspend fun fetch(series: LibraryItem, token: Int) {
        val got = quietly { data.fetchEpisodes(series) }
        if (token != gen) return
        val s = _state.value ?: return
        when {
            !got.isNullOrEmpty() -> { asked += series.key; show(got) }
            // Episodes on screen stay: the provider not answering now takes none away.
            s.episodes.isNotEmpty() -> Unit
            got == null -> _state.value = s.copy(status = SeriesStatus.FAILED, focus = SeriesFocus.BUTTON)
            else -> { asked += series.key; _state.value = s.copy(status = SeriesStatus.EMPTY, focus = SeriesFocus.BUTTON) }
        }
    }

    /** Try again, after a failed read or none listed. */
    private fun retry() {
        val s = _state.value ?: return
        job?.cancel()
        val token = ++gen
        _state.value = s.copy(status = SeriesStatus.LOADING)
        job = scope.launch { fetch(s.series, token) }
    }

    /**
     * [episodes] on screen: newly, focus lands on the button; read again, the episode in focus keeps
     * it, wherever it now is.
     */
    private fun show(episodes: List<Episode>) {
        val s = _state.value ?: return
        // The same id twice (the database allows it) would be one row twice: each episode shows once.
        val episodes = episodes.distinctBy { it.id }
        val base = s.copy(status = SeriesStatus.READY, episodes = episodes, seasons = SeriesEpisodes.seasons(episodes), places = data.episodePlaces(s.series))
        if (s.status != SeriesStatus.READY) {
            _state.value = landing(base)
            return
        }
        val focused = s.shown.getOrNull(s.episode)
        val season = s.seasons.getOrNull(s.season)?.let { base.seasons.indexOf(it) }?.takeIf { it >= 0 } ?: 0
        val withSeason = base.copy(season = season, target = target(base))
        val at = focused?.let { e -> withSeason.shown.indexOfFirst { it.id == e.id } }?.takeIf { it >= 0 } ?: s.episode
        _state.value = withSeason.copy(episode = at.coerceIn(0, (withSeason.shown.size - 1).coerceAtLeast(0)))
    }

    private fun target(s: SeriesState) = SeriesEpisodes.target(s.episodes, s.places, data.place(s.series))

    /** Focus on the button, the list on its episode's season. */
    private fun landing(s: SeriesState): SeriesState {
        val t = target(s)
        val season = t?.let { s.seasons.indexOf(it.episode.season) }?.takeIf { it >= 0 } ?: 0
        val on = s.copy(season = season, focus = SeriesFocus.BUTTON, target = t)
        return on.copy(episode = t?.let { e -> on.shown.indexOfFirst { it.id == e.episode.id } }?.takeIf { it >= 0 } ?: 0)
    }

    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }

    /** [e] of the open series as the player plays it. */
    fun episodeItem(series: LibraryItem, e: Episode): LibraryItem = series.copy(
        key = "${series.key}:episode:${e.id}",
        episode = EpisodeTag(e.id, e.season, e.episode, e.title.trim()),
        minutes = e.minutes?.takeIf { it > 0 },
        resumeMs = null, percent = null,
    )

    private val playable: Boolean get() = core.state.value?.let { !it.locked } == true

    private fun play(s: SeriesState, e: Episode, fromMs: Long): FilmDetailsResult =
        if (!playable) HANDLED else FilmDetailsResult(true, play = episodeItem(s.series, e), fromMs = fromMs)

    private fun playTarget(s: SeriesState): FilmDetailsResult = s.target?.let { play(s, it.episode, it.fromMs) } ?: HANDLED

    private fun playEpisode(s: SeriesState, i: Int): FilmDetailsResult {
        val e = s.shown.getOrNull(i) ?: return HANDLED
        return play(s, e, WatchProgress.resumeAt(s.places[e.id]) ?: 0L)
    }

    /**
     * The episode after [after] (one this series' player just finished) and where it starts; null after
     * the last, for another series, or while the series is not played (plan Q5).
     */
    fun next(after: LibraryItem): Pair<LibraryItem, Long>? {
        val s = _state.value ?: return null
        val tag = after.episode ?: return null
        if (after.providerId != s.series.providerId || after.itemId != s.series.itemId || !playable) return null
        val e = SeriesEpisodes.next(s.episodes, tag.id) ?: return null
        return episodeItem(s.series, e) to (WatchProgress.resumeAt(data.episodePlaces(s.series)[e.id]) ?: 0L)
    }

    fun onKey(key: RemoteKey?, repeat: Boolean = false, rtl: Boolean = false): FilmDetailsResult {
        if (_state.value == null && core.state.value == null && !core.opening) return NOT_HANDLED
        // Volume, mute and power have no name here and reach the TV (A1).
        if (key == null) return NOT_HANDLED
        when (key) {
            RemoteKey.HOME, RemoteKey.TV -> return NOT_HANDLED
            // The shell tunes My channels with a number (F3).
            in RemoteKey.DIGITS -> return NOT_HANDLED
            RemoteKey.BACK, RemoteKey.ESCAPE -> return if (repeat) HANDLED else { close(); FilmDetailsResult(true, closed = true) }
            else -> Unit
        }
        val s = _state.value ?: return HANDLED
        return when (s.status) {
            SeriesStatus.LOADING -> HANDLED
            SeriesStatus.FAILED, SeriesStatus.EMPTY -> { if (key == RemoteKey.OK && !repeat) retry(); HANDLED }
            SeriesStatus.READY -> onReadyKey(s, key, repeat, rtl)
        }
    }

    private fun onReadyKey(s: SeriesState, key: RemoteKey, repeat: Boolean, rtl: Boolean): FilmDetailsResult {
        val toEnd = if (rtl) RemoteKey.LEFT else RemoteKey.RIGHT
        val toStart = if (rtl) RemoteKey.RIGHT else RemoteKey.LEFT
        val start = key == RemoteKey.OK || key == RemoteKey.PLAY || key == RemoteKey.PLAY_PAUSE
        when (s.focus) {
            SeriesFocus.BUTTON -> when (key) {
                RemoteKey.UP -> if (s.seasons.isNotEmpty()) _state.value = s.copy(focus = SeriesFocus.SEASONS)
                toEnd -> _state.value = s.copy(focus = SeriesFocus.EPISODES)
                else -> if (start && !repeat) return playTarget(s)
            }
            SeriesFocus.SEASONS -> when (key) {
                toEnd, toStart -> {
                    val to = (s.season + if (key == toEnd) 1 else -1).coerceIn(0, s.seasons.lastIndex)
                    if (to != s.season) _state.value = s.copy(season = to, episode = 0)
                }
                RemoteKey.DOWN -> _state.value = s.copy(focus = SeriesFocus.BUTTON)
                RemoteKey.OK -> if (!repeat && s.shown.isNotEmpty()) _state.value = s.copy(focus = SeriesFocus.EPISODES)
                else -> Unit
            }
            SeriesFocus.EPISODES -> when (key) {
                RemoteKey.UP -> moveEpisode(s, -1)
                RemoteKey.DOWN -> moveEpisode(s, 1)
                RemoteKey.CHANNEL_UP, RemoteKey.PAGE_UP -> moveEpisode(s, -PAGE)
                RemoteKey.CHANNEL_DOWN, RemoteKey.PAGE_DOWN -> moveEpisode(s, PAGE)
                toStart -> _state.value = s.copy(focus = SeriesFocus.BUTTON)
                else -> if (start && !repeat) return playEpisode(s, s.episode)
            }
        }
        return HANDLED
    }

    private fun moveEpisode(s: SeriesState, by: Int) {
        if (s.shown.isEmpty()) return
        _state.value = s.copy(episode = (s.episode + by).coerceIn(0, s.shown.lastIndex))
    }

    // Touch and accessibility actions (ADR-035).

    /** A touch on the button: Resume or Play, or Try again. */
    fun tapButton(): FilmDetailsResult {
        val s = _state.value ?: return HANDLED
        return when (s.status) {
            SeriesStatus.READY -> playTarget(s)
            SeriesStatus.FAILED, SeriesStatus.EMPTY -> { retry(); HANDLED }
            SeriesStatus.LOADING -> HANDLED
        }
    }

    /** A touch on season chip [i]: its episodes are the list. */
    fun tapSeason(i: Int) {
        val s = _state.value?.takeIf { it.status == SeriesStatus.READY } ?: return
        if (i in s.seasons.indices) _state.value = s.copy(season = i, episode = 0, focus = SeriesFocus.SEASONS)
    }

    /** A touch on the chosen season's [i]-th episode: it plays, from where it stopped. */
    fun tapEpisode(i: Int): FilmDetailsResult {
        val s = _state.value?.takeIf { it.status == SeriesStatus.READY } ?: return HANDLED
        if (i !in s.shown.indices) return HANDLED
        _state.value = s.copy(focus = SeriesFocus.EPISODES, episode = i)
        return playEpisode(s, i)
    }

    companion object {
        /** Episodes a channel key moves through the list. */
        const val PAGE = 5
        private val HANDLED = FilmDetailsResult(true)
        private val NOT_HANDLED = FilmDetailsResult(false)
    }
}
