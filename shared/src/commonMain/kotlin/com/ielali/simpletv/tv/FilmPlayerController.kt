package com.ielali.simpletv.tv

import com.ielali.simpletv.player.PlaybackState
import com.ielali.simpletv.player.TrackPicker
import com.ielali.simpletv.tv.TrackPanel.Companion.with
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The name the engine plays a film or an episode under: never an address. It reads as a catalog
 * item's ("item:"), which keeps the lineup page's failing-channel flag off it, and as no live
 * channel's: theirs are "item:" and their subscription's id, and no subscription is called "film" or
 * "episode".
 */
val LibraryItem.playKey: String get() = episode?.let { "item:episode:$providerId:$itemId:${it.id}" } ?: "item:film:$providerId:$itemId"

/**
 * What the film player shows.
 * - [LOADING]: no picture yet; after [FilmPlayerController.NO_SIGNAL_AFTER_MS] it becomes [NO_SIGNAL].
 * - [NO_SIGNAL]: the film failed or never started; the engine keeps retrying from where it stopped (A2).
 * - [UNAVAILABLE]: there is nothing to play (the film left the catalog, or may not be played now).
 * - [NEXT]: an episode ended and the next one plays in [FilmPlayer.countdown] seconds (plan Q5).
 */
enum class FilmStage { LOADING, PLAYING, PAUSED, NO_SIGNAL, UNAVAILABLE, NEXT }

data class FilmPlayer(
    val film: LibraryItem,
    val stage: FilmStage = FilmStage.LOADING,
    /** The solid banner: title, time played and length, a bar. */
    val banner: Boolean = false,
    val positionMs: Long = 0L,
    /** The film's length as the engine knows it; 0 until it does. */
    val durationMs: Long = 0L,
    /** Where a skip on its way will land: the banner shows it until the picture jumps. */
    val target: Long? = null,
    /** Counts the films opened: the same film opened again is a new one to play. */
    val session: Int = 0,
    /** Where this film started from. */
    val startMs: Long = 0L,
    /** [FilmStage.NEXT]: the episode that plays next, from where, and in how many seconds (0: at OK). */
    val next: LibraryItem? = null,
    val nextFromMs: Long = 0L,
    val countdown: Int = 0,
    /** The subtitles and soundtrack panel, open over the picture (plan Q6); it stands in for the banner. */
    val tracks: TrackPanel? = null,
) {
    /** The time the banner shows: where a skip is heading, else where the film is. */
    val shownMs: Long get() = target ?: positionMs
}

/** A film player that closed: where it stopped, and whether it ran to its end. */
data class FilmClosed(val film: LibraryItem, val positionMs: Long, val durationMs: Long, val ended: Boolean)

/** [closed]: BACK left the film; the details show again. */
data class FilmPlayerResult(val handled: Boolean, val closed: FilmClosed? = null)

/**
 * Full mode's film player (M5 slice 2, plan Q3). Pure: the app plays [state]'s film on the engine
 * Simple mode uses, reports what the engine does ([onStream], [onProgress], [onEnded]) and carries
 * out [pause] and [seek].
 *
 * - OK pauses and carries on; the media keys do what they say.
 * - RIGHT skips 10 s forward and LEFT 10 s back, in Arabic too: a playback bar is not mirrored. Held,
 *   the skip grows to 30 s, then 2 minutes. Skips add up on the banner and the picture jumps once,
 *   [skipSettleMs] after the last press.
 * - UP, DOWN and INFO show the banner. BACK closes and says where the film stopped.
 * - Loading turns into No signal after [noSignalMs]; the engine keeps retrying, and the picture
 *   coming back clears it.
 * - Number keys are the shell's: it closes the film and tunes My channels (F3).
 * - MENU, or a long OK (the shell's [openTracks], ADR-039), opens the subtitles and soundtrack panel
 *   over the picture (plan Q6): UP and DOWN move, OK chooses and the panel stays for the other
 *   choice, BACK or MENU closes it. The pause keys still pause under it.
 */
class FilmPlayerController(
    private val scope: CoroutineScope,
    private val bannerMs: Long = BANNER_MS,
    private val noSignalMs: Long = NO_SIGNAL_AFTER_MS,
    private val skipSettleMs: Long = SKIP_SETTLE_MS,
    private val saveEveryMs: Long = SAVE_EVERY_MS,
    private val nextMs: Long = NEXT_MS,
) {
    private val _state = MutableStateFlow<FilmPlayer?>(null)
    /** The film playing full screen, or null. */
    val state: StateFlow<FilmPlayer?> = _state.asStateFlow()

    /** The viewer paused, or carried on: the app tells the engine. */
    var pause: (Boolean) -> Unit = {}

    /** The picture jumps to this place. */
    var seek: (Long) -> Unit = {}

    /** The film ran to its end and closed. */
    var ended: (FilmClosed) -> Unit = {}

    /**
     * The episode to play after [LibraryItem] ends, and from where; null for a film, the last episode,
     * or one that may not be played now. Asked as it ends (plan Q5).
     */
    var nextOf: (LibraryItem) -> Pair<LibraryItem, Long>? = { null }

    /**
     * Where the film is, to keep (slice 3): every [saveEveryMs] while it plays, when it pauses, when it
     * closes or ends, and at [screenGone]. Only once its picture has come: a film that never started
     * has not moved from where it was opened.
     */
    var saved: (FilmClosed) -> Unit = {}

    /**
     * Where the engine is in the film playing under a key, and its length (0: unknown), read at the
     * moment of a save; null when it is not playing that key. The reports the engine sends twice a
     * second may be up to half a second old: a film paused or closed at 30 s must keep its place.
     */
    var reading: (key: String) -> Pair<Long, Long>? = { null }

    /**
     * The viewer chose subtitles ([TrackKind.SUBTITLES]: null off, [TrackPicker.ANY], or a language)
     * or a soundtrack in the panel: the household's choice for every film and series (plan Q6).
     */
    var chooseTrack: (TrackKind, String?) -> Unit = { _, _ -> }

    /** What the film playing carries, as the engine last said; null until it knows. */
    private var report: TrackPicker.Report? = null

    /** The viewer paused the film: coming back from standby does not start it again. */
    var paused = false
        private set

    private var bannerJob: Job? = null
    private var stageJob: Job? = null
    private var settleJob: Job? = null
    private var saveJob: Job? = null
    /** The film's picture has come since it was opened: from then on its place is worth keeping. */
    private var seen = false
    /** Telly is off the screen (standby, another app): nothing plays, so nothing is kept every 15 s. */
    private var away = false
    private var heldKey: RemoteKey? = null
    private var repeats = 0
    private var sessions = 0

    /** Plays [film] from [startMs]: 0, or where it stopped last time. */
    fun open(film: LibraryItem, startMs: Long = 0L) {
        stop()
        val from = startMs.coerceAtLeast(0L)
        val session = ++sessions
        _state.value = FilmPlayer(film, positionMs = from, session = session, startMs = from)
        stageJob = scope.launch {
            delay(noSignalMs)
            _state.update { p -> if (p?.film?.key == film.key && p.stage == FilmStage.LOADING) p.copy(stage = FilmStage.NO_SIGNAL) else p }
        }
        saveJob = scope.launch {
            while (true) {
                delay(saveEveryMs)
                val p = _state.value ?: break
                if (p.session != session) break
                if (p.stage == FilmStage.PLAYING && !away) save(p)
            }
        }
    }

    /** Telly leaves the screen: where the film is now is kept, and nothing more until [screenBack]. It stays open. */
    fun screenGone() {
        _state.value?.let(::save)
        away = true
        // The next episode does not start unseen: it waits for OK (a countdown of 0).
        if (_state.value?.stage == FilmStage.NEXT) {
            stageJob?.cancel()
            _state.update { it?.copy(countdown = 0) }
        }
    }

    /** Telly is on the screen again. */
    fun screenBack() {
        away = false
    }

    private fun save(p: FilmPlayer, ended: Boolean = false) {
        if (!seen || p.stage == FilmStage.UNAVAILABLE) return
        if (ended) return saved(FilmClosed(p.film, p.positionMs, p.durationMs, true))
        val (at, length) = reading(p.film.playKey) ?: (p.positionMs to p.durationMs)
        saved(FilmClosed(p.film, at.coerceAtLeast(0L), length.coerceAtLeast(0L), false))
    }

    /**
     * Closes the film; where it stopped, or null when none was open. A skip still on its way never
     * moved the picture, so the place is the one the film reached.
     */
    fun close(): FilmClosed? {
        val p = _state.value
        p?.let(::save)
        stop()
        _state.value = null
        return p?.let { FilmClosed(it.film, it.positionMs, it.durationMs, ended = false) }
    }

    private fun stop() {
        bannerJob?.cancel(); stageJob?.cancel(); settleJob?.cancel(); saveJob?.cancel()
        seen = false
        paused = false
        heldKey = null
        repeats = 0
        report = null
    }

    fun onKey(key: RemoteKey?, repeat: Boolean = false): FilmPlayerResult {
        val p = _state.value ?: return NOT_HANDLED
        // Volume, mute and power have no name here and reach the TV (A1).
        if (key == null) return NOT_HANDLED
        if (p.stage == FilmStage.NEXT) return onNextKey(p, key, repeat)
        if (p.tracks != null) return onPanelKey(p, p.tracks, key, repeat)
        return when (key) {
            RemoteKey.HOME, RemoteKey.TV -> NOT_HANDLED
            in RemoteKey.DIGITS -> NOT_HANDLED
            RemoteKey.OK, RemoteKey.PLAY_PAUSE -> { if (!repeat) setPaused(!paused); HANDLED }
            RemoteKey.PLAY -> { if (!repeat) setPaused(false); HANDLED }
            RemoteKey.PAUSE -> { if (!repeat) setPaused(true); HANDLED }
            RemoteKey.RIGHT, RemoteKey.FAST_FORWARD -> { skip(key, 1, repeat); HANDLED }
            RemoteKey.LEFT, RemoteKey.REWIND -> { skip(key, -1, repeat); HANDLED }
            RemoteKey.UP, RemoteKey.DOWN, RemoteKey.INFO -> { if (!repeat && p.stage == FilmStage.PLAYING) showBanner(); HANDLED }
            RemoteKey.BACK, RemoteKey.ESCAPE -> if (repeat) HANDLED else FilmPlayerResult(true, closed = close())
            RemoteKey.MENU -> { if (!repeat) openTracks(); HANDLED }
            else -> HANDLED
        }
    }

    /**
     * Opens the subtitles and soundtrack panel over the picture: playing or paused only. True when it
     * is open; a long OK on the panel itself does nothing more.
     */
    fun openTracks(): Boolean {
        val p = _state.value ?: return false
        if (p.tracks != null) return true
        if (p.stage != FilmStage.PLAYING && p.stage != FilmStage.PAUSED) return false
        bannerJob?.cancel()
        _state.value = p.copy(tracks = TrackPanel.of(report), banner = false)
        return true
    }

    private fun closeTracks(p: FilmPlayer) {
        // Paused, the banner says so again; playing, the picture is left clear.
        _state.value = p.copy(tracks = null, banner = p.stage == FilmStage.PAUSED)
    }

    private fun onPanelKey(p: FilmPlayer, panel: TrackPanel, key: RemoteKey, repeat: Boolean): FilmPlayerResult = when (key) {
        RemoteKey.HOME, RemoteKey.TV -> NOT_HANDLED
        in RemoteKey.DIGITS -> NOT_HANDLED
        RemoteKey.UP, RemoteKey.DOWN -> {
            val to = (panel.focus + if (key == RemoteKey.DOWN) 1 else -1).coerceIn(0, panel.rows.lastIndex)
            _state.value = p.copy(tracks = panel.copy(focus = to))
            HANDLED
        }
        RemoteKey.OK -> {
            if (!repeat) panel.rows.getOrNull(panel.focus)?.let { row ->
                // Marked at once; what the engine then shows comes back through onTracks.
                val rows = panel.rows.map { if (it.kind == row.kind) it.copy(chosen = it == row) else it }
                _state.value = p.copy(tracks = panel.copy(rows = rows))
                chooseTrack(row.kind, row.language)
            }
            HANDLED
        }
        RemoteKey.BACK, RemoteKey.ESCAPE, RemoteKey.MENU -> { if (!repeat) closeTracks(p); HANDLED }
        RemoteKey.PLAY_PAUSE -> { if (!repeat) setPaused(!paused); HANDLED }
        RemoteKey.PLAY -> { if (!repeat) setPaused(false); HANDLED }
        RemoteKey.PAUSE -> { if (!repeat) setPaused(true); HANDLED }
        else -> HANDLED
    }

    /** A touch on the panel's [i]-th line: focus and choose it, as OK would. */
    fun tapTrack(i: Int) {
        val p = _state.value ?: return
        val panel = p.tracks ?: return
        if (i !in panel.rows.indices) return
        _state.value = p.copy(tracks = panel.copy(focus = i))
        onPanelKey(_state.value!!, panel.copy(focus = i), RemoteKey.OK, repeat = false)
    }

    /** The subtitles and soundtracks the film under [key] carries, and which play (the engine's report). */
    fun onTracks(key: String?, tracks: TrackPicker.Report?) {
        val p = _state.value ?: return
        if (key != p.film.playKey) return
        report = tracks
        p.tracks?.let { _state.value = p.copy(tracks = it.with(tracks)) }
    }

    /** "Next: S2 E4" (Q5): OK plays it now, BACK returns to the series, numbers are the shell's. */
    private fun onNextKey(p: FilmPlayer, key: RemoteKey, repeat: Boolean): FilmPlayerResult = when (key) {
        RemoteKey.HOME, RemoteKey.TV -> NOT_HANDLED
        in RemoteKey.DIGITS -> NOT_HANDLED
        RemoteKey.OK, RemoteKey.PLAY, RemoteKey.PLAY_PAUSE -> {
            if (!repeat) p.next?.let { open(it, p.nextFromMs) }
            HANDLED
        }
        RemoteKey.BACK, RemoteKey.ESCAPE -> if (repeat) HANDLED else FilmPlayerResult(true, closed = close())
        else -> HANDLED
    }

    private fun setPaused(to: Boolean) {
        val p = _state.value ?: return
        if (p.stage != FilmStage.PLAYING && p.stage != FilmStage.PAUSED) return
        if (to == paused) return
        paused = to
        pause(to)
        bannerJob?.cancel()
        if (to) {
            // Paused: the banner stays, saying so, for as long as the film is paused.
            _state.value = p.copy(stage = FilmStage.PAUSED, banner = true)
            save(p)
        } else {
            _state.value = p.copy(stage = FilmStage.PLAYING)
            showBanner()
        }
    }

    private fun skip(key: RemoteKey, dir: Int, repeat: Boolean) {
        val p = _state.value ?: return
        if (p.stage != FilmStage.PLAYING && p.stage != FilmStage.PAUSED) {
            // The picture went (No signal) with a skip on its way and the arrow still down: no step
            // is taken without a picture, but the jump still waits for the last press.
            p.target?.let(::settle)
            return
        }
        val step = stepFor(key, repeat)
        // Never onto the very end: that would close the film under the viewer.
        val last = if (p.durationMs > 0) (p.durationMs - END_GUARD_MS).coerceAtLeast(0L) else Long.MAX_VALUE
        // A repeat that takes no step still says the arrow is held: the jump waits for the last of
        // them. With no skip on its way it starts none.
        val to = if (step != null) (p.shownMs + dir * step).coerceIn(0L, last) else p.target ?: return
        bannerJob?.cancel()
        _state.value = p.copy(target = to, banner = true)
        settle(to)
    }

    /** The picture jumps to [to] once no arrow has come for [skipSettleMs]. */
    private fun settle(to: Long) {
        settleJob?.cancel()
        settleJob = scope.launch {
            delay(skipSettleMs)
            seek(to)
            val now = _state.value ?: return@launch
            _state.value = now.copy(positionMs = to, target = null)
            if (now.stage == FilmStage.PLAYING) showBanner()
        }
    }

    /** How far this press skips; null for a repeat that takes no step (a remote sends them fast). */
    private fun stepFor(key: RemoteKey, repeat: Boolean): Long? {
        if (!repeat || key != heldKey) { heldKey = key; repeats = 0; return SKIP_MS }
        repeats++
        if (repeats % REPEATS_PER_STEP != 0) return null
        val n = repeats / REPEATS_PER_STEP
        return when {
            n <= SLOW_STEPS -> SKIP_MS
            n <= SLOW_STEPS + MEDIUM_STEPS -> SKIP_MEDIUM_MS
            else -> SKIP_FAST_MS
        }
    }

    /** What the engine plays ([key]: a film's [playKey], or another channel's id) and how it is going. */
    fun onStream(key: String?, state: PlaybackState) {
        val p = _state.value ?: return
        if (key != p.film.playKey || p.stage == FilmStage.UNAVAILABLE || p.stage == FilmStage.NEXT) return
        when (state) {
            PlaybackState.PLAYING, PlaybackState.REBUFFERING -> if (p.stage == FilmStage.LOADING || p.stage == FilmStage.NO_SIGNAL) {
                stageJob?.cancel()
                seen = true
                if (paused) {
                    _state.value = p.copy(stage = FilmStage.PAUSED, banner = true)
                } else {
                    _state.value = p.copy(stage = FilmStage.PLAYING)
                    showBanner()
                }
            }
            // Before the picture or after it (A2): No signal while the engine retries from this place.
            PlaybackState.ERROR -> if (p.stage != FilmStage.NO_SIGNAL) {
                stageJob?.cancel(); bannerJob?.cancel()
                _state.value = p.copy(stage = FilmStage.NO_SIGNAL, banner = false, tracks = null)
            }
            PlaybackState.TUNING, PlaybackState.IDLE -> Unit
        }
    }

    /** Where the film is and how long it is, as the engine reports them while it plays. */
    fun onProgress(key: String?, positionMs: Long, durationMs: Long) {
        val p = _state.value ?: return
        if (key != p.film.playKey || p.stage == FilmStage.NEXT) return
        _state.value = p.copy(positionMs = positionMs.coerceAtLeast(0L), durationMs = durationMs.coerceAtLeast(0L))
    }

    /**
     * The film reached its end: it closes, and [ended] hears where. An episode with one after it shows
     * "Next" for [nextMs], then that one plays (plan Q5).
     */
    fun onEnded(key: String?) {
        val p = _state.value ?: return
        if (key != p.film.playKey || p.stage == FilmStage.NEXT) return
        val length = if (p.durationMs > 0) p.durationMs else p.positionMs
        save(p.copy(positionMs = length), ended = true)
        stop()
        val up = nextOf(p.film)
        if (up == null) {
            _state.value = null
        } else {
            val seconds = ((nextMs + 999) / 1000).toInt().coerceAtLeast(1)
            _state.value = p.copy(
                stage = FilmStage.NEXT, banner = false, target = null, positionMs = length, tracks = null,
                next = up.first, nextFromMs = up.second, countdown = seconds,
            )
            if (away) _state.update { it?.copy(countdown = 0) } else countDown(seconds)
        }
        ended(FilmClosed(p.film, length, p.durationMs, ended = true))
    }

    /** The next episode plays when the count reaches nothing; a second at a time on the banner. */
    private fun countDown(seconds: Int) {
        stageJob?.cancel()
        stageJob = scope.launch {
            var left = seconds
            var waited = 0L
            while (left > 0) {
                val step = minOf(1_000L, nextMs - waited).coerceAtLeast(0L)
                delay(step)
                waited += step
                left--
                if (left > 0) _state.update { it?.copy(countdown = left) }
            }
            val p = _state.value ?: return@launch
            if (p.stage == FilmStage.NEXT) p.next?.let { open(it, p.nextFromMs) }
        }
    }

    /** The app found nothing to play under [key]: gone from the catalog, or not to be played now. */
    fun cannotPlay(key: String) {
        val p = _state.value ?: return
        if (key != p.film.playKey) return
        stageJob?.cancel(); bannerJob?.cancel(); settleJob?.cancel()
        paused = false
        _state.value = p.copy(stage = FilmStage.UNAVAILABLE, banner = false, target = null, tracks = null)
    }

    private fun showBanner() {
        bannerJob?.cancel()
        _state.update { it?.copy(banner = true) }
        bannerJob = scope.launch {
            delay(bannerMs)
            _state.update { p -> if (p != null && p.stage == FilmStage.PLAYING && p.target == null) p.copy(banner = false) else p }
        }
    }

    companion object {
        const val BANNER_MS = 5_000L
        const val NO_SIGNAL_AFTER_MS = 15_000L
        /** How long after the last skip the picture jumps. */
        const val SKIP_SETTLE_MS = 500L
        /** How often a playing film's place is kept. */
        const val SAVE_EVERY_MS = 15_000L
        const val SKIP_MS = 10_000L
        const val SKIP_MEDIUM_MS = 30_000L
        const val SKIP_FAST_MS = 120_000L
        /** A held arrow acts on every fourth repeat, about five times a second. */
        const val REPEATS_PER_STEP = 4
        /** Steps of 10 s while held before they grow to 30 s, and of 30 s before 2 minutes. */
        const val SLOW_STEPS = 5
        const val MEDIUM_STEPS = 10
        /** A skip stops this far before the end. */
        const val END_GUARD_MS = 5_000L
        /** How long "Next: S2 E4" shows before that episode plays (plan Q5). */
        const val NEXT_MS = 10_000L
        private val HANDLED = FilmPlayerResult(true)
        private val NOT_HANDLED = FilmPlayerResult(false)
    }
}
