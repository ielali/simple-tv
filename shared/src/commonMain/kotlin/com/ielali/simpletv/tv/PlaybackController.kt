package com.ielali.simpletv.tv

import com.ielali.simpletv.player.PlaybackState
import com.ielali.simpletv.player.QueueKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The list a full-screen channel belongs to: what up and down move through, and where BACK returns
 * (the channel's row). [index] is the channel's place in it, [total] its length.
 */
data class Place(
    val source: LiveSource,
    val category: LiveCategory,
    val filter: String,
    val index: Int,
    val total: Int,
) {
    val mine: Boolean get() = category.kind == CategoryKind.MINE

    companion object {
        /** My channels as a list of its own: what digits tune and Home's cards play. */
        fun mine(index: Int, total: Int) = Place(
            LiveSource(MINE_ID, SourceKind.MINE, "", total),
            LiveCategory(MINE_ID, "", total, CategoryKind.MINE),
            "", index, total,
        )

        const val MINE_ID = "mine"
    }
}

/**
 * What the full-screen player shows (boards Loading, Playing, No-signal).
 * - [LOADING]: no picture yet; after [PlaybackController.NO_SIGNAL_AFTER_MS] it becomes [NO_SIGNAL].
 * - [NO_SIGNAL]: the stream failed or never started; the engine keeps retrying (A2).
 * - [EMPTY]: a film or series channel with nothing to play yet; the app looks again each minute (A2).
 * - [IN_APP]: a YouTube channel handed to the YouTube app, as the household chose (M7b slice 4).
 * - [NO_APP]: the YouTube app is not on this TV: OK plays the channel here instead.
 */
enum class PlayerStage { LOADING, PLAYING, NO_SIGNAL, EMPTY, IN_APP, NO_APP }

/** The tab full screen was opened from, when it is not Live TV: BACK returns there (M6 Q8). */
enum class PlayOrigin { GUIDE }

data class Player(
    val channel: LiveChannel,
    val place: Place,
    val stage: PlayerStage = PlayerStage.LOADING,
    /** The now-playing banner (board Playing): shown for a while on a new picture, and on INFO or OK. */
    val banner: Boolean = false,
    /** A film or series channel: the film or episode playing, as its queue names it. */
    val title: String? = null,
    /** A film or series channel paused with OK: the banner stays up. */
    val paused: Boolean = false,
    /** [PlayerStage.EMPTY] while the channel's films are still being checked (ratings, years). */
    val checking: Boolean = false,
    /**
     * Opened from the Guide: up and down keep to the Guide's list and BACK returns there. A number
     * tuned meanwhile plays from My channels with no origin: BACK then goes to Live TV (Q8).
     */
    val origin: PlayOrigin? = null,
    /**
     * A YouTube channel's player loaded anew for the same channel, counted (M7b slice 4): it fails or
     * never shows a picture, so the app loads its page again each time this goes up (A2).
     */
    val attempt: Int = 0,
    /** A YouTube channel played here although the household chose the YouTube app (it is missing). */
    val here: Boolean = false,
)

/**
 * A YouTube channel for the YouTube app (M7b slice 4): asked once per tune, and again only on OK.
 * [token] tells one ask from the next, so a late answer for an earlier one is ignored.
 */
data class HandOff(val channel: LiveChannel, val token: Int)

/** [closed]: BACK left full screen; Live TV returns to this channel's row. */
data class PlayerResult(val handled: Boolean, val closed: Player? = null)

/**
 * Full mode's full-screen playback (M3 slice 5). Pure: the app plays [state]'s channel with the
 * same engine Simple mode uses and reports back what the engine does ([onStream]).
 *
 * - Up and down (and channel up/down) change channel within the list it was opened from, wrapping.
 * - Number keys tune My channels from anywhere in Full mode (F3, Q2) with Simple mode's tuner: an
 *   exact number, else the next one up, else the first.
 * - OK or INFO shows the banner for [bannerMs]; so does each new picture.
 * - Loading turns into No signal after [noSignalMs]; the engine keeps retrying, and the picture
 *   coming back clears it.
 * - BACK cancels typed digits first, then closes.
 * - The arrow toward the start side opens the channel list over the video ([miniList], board
 *   Mini-list); MENU (or a long OK, ADR-039) the channel's options ([options], board Options), M7b.
 * - On a film or series channel ([LiveChannel.queue], M5 Q9) Right, Left, OK and the media keys move
 *   within it as in Simple mode (ADR-019, [QueueKeys]): the app carries them out ([queueKey]) and
 *   reports what plays ([queueState], [queueEmpty]). OK tunes typed digits first. A YouTube
 *   playlist ([LiveChannel.playlist], ADR-023) takes the same keys, carried out by its page.
 * - A YouTube channel (M7b slice 4) plays in YouTube's own player, which reports as the engine does
 *   ([onStream]); with no picture it is loaded again ([Player.attempt]) after a wait that grows. When
 *   the household chose the YouTube app ([youtubeApp]), a channel that is not a playlist is handed to
 *   it once per tune ([handOff], [handedOff]); OK hands it again, and with no app OK plays it here.
 */
class PlaybackController(
    private val scope: CoroutineScope,
    private val data: LiveData,
    private val mine: () -> List<LiveChannel>,
    private val bannerMs: Long = BANNER_MS,
    private val noSignalMs: Long = NO_SIGNAL_AFTER_MS,
    digitTimeoutMs: Long = DIGIT_TIMEOUT_MS,
) {
    private val _state = MutableStateFlow<Player?>(null)
    /** The full-screen channel, or null when Full mode shows its screens. */
    val state: StateFlow<Player?> = _state.asStateFlow()

    private val tuner = ChannelTuner(scope, digitTimeoutMs)

    /** The channel list over the video (board Mini-list, M7b): the list this channel plays from. */
    val miniList = MiniListController(scope, data, mine)

    /**
     * Options for the channel playing (MENU, or a long OK, ADR-039), set by Live TV: its My channels
     * choices, Open in guide and Channel list (board Options over full screen, M7b). Whether they opened.
     */
    var options: (Player) -> Boolean = { false }
    /** Number keys typed and not yet tuned, shown over whatever screen is up. */
    val digits: StateFlow<String> = tuner.pendingDigits

    private var bannerJob: Job? = null
    private var stageJob: Job? = null
    private var stepJob: Job? = null
    /** Where up and down are heading while the channel there is read; the place moves once it is shown. */
    private var target: Int? = null
    /** The app's last word that a channel is gone from its catalog, kept while closed: OK on it then says so at once. */
    private var blocked: String? = null
    private var retryJob: Job? = null
    /** Reloads of the YouTube channel playing since its last picture: each waits longer. */
    private var tries = 0

    /** The household plays YouTube channels in the YouTube app (settings' youtubePlayback). */
    var youtubeApp: () -> Boolean = { false }
    private val _handOff = MutableStateFlow<HandOff?>(null)
    /** A YouTube channel the app should open in the YouTube app now; answered with [handedOff]. */
    val handOff: StateFlow<HandOff?> = _handOff.asStateFlow()
    private var handOffs = 0
    /** A film or series channel's move, carried out by the app (the engine and the channel's queue). */
    var queueKey: (QueueKeys.Action) -> Unit = {}
    /** Where the film or episode playing is, for Left: its start, or the one before (QueueKeys). */
    var position: () -> Long = { 0L }

    /** What the engine last said, and for which channel id (a lineup id or a catalog key). */
    private var stream: Pair<String?, PlaybackState> = null to PlaybackState.IDLE

    init {
        scope.launch { tuner.tuneRequests.collect(::tuneNumber) }
    }

    /** Plays [ch] full screen; [place] is the list it was chosen from, [origin] the tab it was chosen on. */
    fun open(ch: LiveChannel, place: Place, origin: PlayOrigin? = null) {
        stepJob?.cancel(); target = null
        show(ch, place, origin)
    }

    fun close() {
        tuner.onCancel()
        dismiss()
    }

    /**
     * The channel leaves full screen without a key from the viewer: its category was hidden, or
     * hidden categories hid again over it. A number being typed is left to tune: it is for My channels.
     */
    fun dismiss() {
        stepJob?.cancel(); bannerJob?.cancel(); stageJob?.cancel(); retryJob?.cancel(); target = null
        _handOff.value = null
        miniList.close()
        _state.value = null
    }

    /**
     * Hidden categories have hidden again over one of My channels playing full screen from a
     * subscription's list. A step still being read is called off: it was asked while the PIN showed
     * them, and may land on a channel only the PIN showed. Up and down move through My channels from
     * here on, not the list the channel was chosen from while they were shown; BACK returns to its
     * card. A list of My channels, filtered or not, is left as it is: it holds nothing the PIN
     * showed. A channel that is not among My channels has no place there: it leaves full screen.
     */
    fun backToMine() {
        val p = _state.value ?: return
        if (p.place.mine) return
        val list = mine()
        val i = list.indexOfFirst { it.lineupId != null && it.lineupId == p.channel.lineupId }
        if (i < 0) {
            dismiss()
            return
        }
        stepJob?.cancel(); target = null
        // The list it showed was read while the PIN showed hidden categories.
        miniList.close()
        // As My channels has it: its own number on the banner, not the provider's (F3).
        _state.value = p.copy(channel = list[i], place = Place.mine(i, list.size))
    }

    /**
     * My channels were read again (an edit here or on the page): one of them playing from My channels
     * takes its entry as it is now, its number on the banner and its place for up and down.
     */
    fun mineChanged() {
        val p = _state.value ?: return
        // A list of My channels open over it is read again: an entry taken out must not stay to be played.
        if (miniList.state.value?.place?.mine == true) miniList.reload()
        if (!p.place.mine || p.place.filter.isNotEmpty() || p.channel.lineupId == null) return
        val list = mine()
        val i = list.indexOfFirst { it.lineupId == p.channel.lineupId }
        val next = if (i >= 0) p.copy(channel = list[i], place = p.place.copy(index = i, total = list.size))
        // Taken out of My channels: it plays on; up and down go on from where it was.
        else p.copy(place = p.place.copy(index = p.place.index.coerceAtMost((list.size - 1).coerceAtLeast(0)), total = list.size))
        if (next != p) _state.value = next
    }

    /**
     * The channel [key] turned out, from its address, to be on YouTube (a subscription's entry: lists
     * read without addresses cannot tell, ADR-023): it plays in YouTube's own player from now on, or in
     * the YouTube app as the household chose; a [playlist]'s arrows are its own, the list in Options.
     */
    fun youtube(key: String, playlist: Boolean) {
        val p = _state.value ?: return
        if (p.channel.key != key || (p.channel.youtube && p.channel.playlist == playlist)) return
        val ch = p.channel.copy(youtube = true, playlist = playlist)
        if (p.stage == PlayerStage.LOADING && !p.channel.youtube && youtubeApp() && !playlist) {
            stageJob?.cancel()
            _state.value = p.copy(channel = ch, stage = PlayerStage.IN_APP, banner = false)
            _handOff.value = HandOff(ch, ++handOffs)
            return
        }
        _state.value = p.copy(channel = ch)
    }

    /**
     * A new YouTube page for [id] (its player built again: a retry, or full screen back from under
     * Options or a dialog): it must show its picture in time like the first, else No signal (A2).
     */
    fun newPage(id: String) {
        val p = _state.value ?: return
        if (!p.channel.youtube || !p.channel.matches(id)) return
        if (p.stage != PlayerStage.LOADING && p.stage != PlayerStage.PLAYING) return
        if (p.stage == PlayerStage.PLAYING) {
            bannerJob?.cancel()
            _state.value = p.copy(stage = PlayerStage.LOADING, banner = false)
        }
        waitForPicture(p.channel)
    }

    /** The channel list over the video, on the channel playing (the start-side arrow, or Options' Channel list). */
    fun openList() {
        val p = _state.value ?: return
        tuner.onCancel()
        bannerJob?.cancel()
        if (p.banner && !p.paused) _state.value = p.copy(banner = false)
        miniList.open(p.place, p.channel)
    }

    /** A tap or TalkBack's activate on the channel list's row [i] (of the whole list): it plays. */
    fun tapList(i: Int) {
        val p = _state.value ?: return
        miniList.tap(i).chosen?.let { (ch, place) -> pick(p, ch, place) }
    }

    private fun pick(p: Player, ch: LiveChannel, place: Place) {
        stepJob?.cancel(); target = null
        if (ch.key != p.channel.key) show(ch, place, p.origin) else _state.value = p.copy(place = place)
    }

    /** Options for the channel playing; none while a number is being typed (OK then tunes it). */
    fun openOptions(): Boolean {
        val p = _state.value ?: return false
        if (digits.value.isNotEmpty()) return false
        miniList.close()
        return options(p)
    }

    /**
     * [rtl]: the TV reads right to left; the arrow toward the start side, where the channel list
     * opens, is then RIGHT.
     */
    fun onKey(key: RemoteKey?, repeat: Boolean = false, rtl: Boolean = false): PlayerResult {
        val p = _state.value ?: return NOT_HANDLED
        if (key == null) return NOT_HANDLED
        // The channel list has every key while open; a number closes it and tunes My channels.
        if (miniList.isOpen) {
            if (key.digit != null) {
                miniList.close()
                if (!repeat) tuner.onDigit(key.digit!!)
                return HANDLED
            }
            val r = miniList.onKey(key, repeat, rtl)
            r.chosen?.let { (ch, place) -> pick(p, ch, place) }
            return PlayerResult(r.handled)
        }
        val pending = digits.value.isNotEmpty()
        // In the YouTube app, or with none on the TV, OK asks for it again or plays it here.
        if (key == RemoteKey.OK && !pending && (p.stage == PlayerStage.IN_APP || p.stage == PlayerStage.NO_APP)) {
            if (!repeat) { if (p.stage == PlayerStage.IN_APP) askApp(p) else playHere(p) }
            return HANDLED
        }
        if ((p.channel.queue || p.channel.playlist) && key in QueueKeys.KEYS && !(key == RemoteKey.OK && pending)) {
            // Held, a key moves once; with nothing to play there is nothing to move through.
            if (!repeat && p.stage != PlayerStage.EMPTY) QueueKeys.action(key, position())?.let { queueKey(it); showBanner() }
            return HANDLED
        }
        return when (key) {
            in RemoteKey.DIGITS -> { if (!repeat) tuner.onDigit(key.digit!!); HANDLED }
            RemoteKey.UP, RemoteKey.CHANNEL_UP, RemoteKey.PAGE_UP -> { step(1); HANDLED }
            RemoteKey.DOWN, RemoteKey.CHANNEL_DOWN, RemoteKey.PAGE_DOWN -> { step(-1); HANDLED }
            RemoteKey.OK -> {
                if (!repeat) { if (pending) tuner.onConfirm() else showBanner() }
                HANDLED
            }
            RemoteKey.INFO, RemoteKey.GUIDE -> { if (!repeat) showBanner(); HANDLED }
            RemoteKey.BACK, RemoteKey.ESCAPE -> when {
                repeat -> HANDLED
                pending -> { tuner.onCancel(); HANDLED }
                else -> { close(); PlayerResult(true, closed = p) }
            }
            // MENU drops a number being typed, as on Live TV's screens (M6 slice 2 review); else the
            // channel's options (board Options).
            RemoteKey.MENU -> {
                if (!repeat) { if (pending) tuner.onCancel() else openOptions() }
                HANDLED
            }
            // The arrow toward the start side opens the channel list there (board Mini-list). A
            // YouTube playlist keeps its arrows (ADR-023): its list is in Options.
            RemoteKey.LEFT, RemoteKey.RIGHT -> {
                val start = if (rtl) RemoteKey.RIGHT else RemoteKey.LEFT
                if (key == start && !repeat && !p.channel.playlist) openList()
                HANDLED
            }
            RemoteKey.SETTINGS -> HANDLED
            else -> NOT_HANDLED
        }
    }

    /** A number key pressed while Full mode shows its screens (not while typing). */
    fun digit(d: Int) = tuner.onDigit(d)

    /** OK while digits are pending on another screen tunes them at once. */
    fun confirmDigits(): Boolean = tuner.onConfirm()

    fun cancelDigits() = tuner.onCancel()

    /** What the engine plays ([id]: the channel's lineup id or catalog key) and how it is going. */
    fun onStream(id: String?, state: PlaybackState) {
        stream = id to state
        val p = _state.value ?: return
        if (!p.channel.matches(id)) return
        when (state) {
            PlaybackState.PLAYING, PlaybackState.REBUFFERING -> if (p.stage == PlayerStage.LOADING || p.stage == PlayerStage.NO_SIGNAL || p.stage == PlayerStage.EMPTY) {
                stageJob?.cancel(); retryJob?.cancel(); tries = 0
                _state.value = p.copy(stage = PlayerStage.PLAYING, checking = false)
                showBanner()
            }
            // Before the picture or after it (A2): No signal while the engine retries, or while a
            // YouTube channel's player is loaded again.
            PlaybackState.ERROR -> if (p.stage == PlayerStage.LOADING || p.stage == PlayerStage.PLAYING) {
                stageJob?.cancel(); bannerJob?.cancel()
                _state.value = p.copy(stage = PlayerStage.NO_SIGNAL, banner = false)
                retryLater(p.channel)
            }
            // A YouTube player ready but not yet playing: the wait for its picture counts from now.
            PlaybackState.TUNING -> if (p.channel.youtube && p.stage == PlayerStage.LOADING) waitForPicture(p.channel)
            PlaybackState.IDLE -> Unit
        }
    }

    /** The app found nothing to play for [key]: gone from its catalog, shown as No signal. */
    fun cannotPlay(key: String) {
        blocked = key
        val p = _state.value ?: return
        if (p.channel.key != key) return
        stageJob?.cancel(); bannerJob?.cancel(); retryJob?.cancel()
        _state.value = p.copy(stage = PlayerStage.NO_SIGNAL, banner = false)
    }

    /**
     * The app's answer to [handOff] [token]: the YouTube app [opened], or is not on this TV. An answer
     * for an ask that is over (another channel, closed, asked again) is ignored.
     */
    fun handedOff(token: Int, opened: Boolean) {
        if (_handOff.value?.token != token) return
        _handOff.value = null
        if (opened) return
        _state.update { p -> if (p != null && p.stage == PlayerStage.IN_APP) p.copy(stage = PlayerStage.NO_APP, banner = false) else p }
    }

    private fun askApp(p: Player) {
        _handOff.value = HandOff(p.channel, ++handOffs)
        if (p.stage != PlayerStage.IN_APP) _state.value = p.copy(stage = PlayerStage.IN_APP, banner = false)
    }

    /** No YouTube app: the channel plays in Telly's own YouTube player instead. */
    private fun playHere(p: Player) {
        _handOff.value = null
        _state.value = p.copy(stage = PlayerStage.LOADING, here = true, banner = false)
        waitForPicture(p.channel)
    }

    /**
     * A YouTube channel with no picture is loaded again after a wait that grows ([RETRY_MS]); a
     * stream is left to the engine, which never stops retrying.
     */
    private fun retryLater(ch: LiveChannel) {
        // The channel as it is now: a subscription's entry is known to be on YouTube only once read.
        if (_state.value?.channel?.takeIf { it.key == ch.key }?.youtube != true) return
        retryJob?.cancel()
        val wait = RETRY_MS[tries.coerceAtMost(RETRY_MS.size - 1)]
        retryJob = scope.launch {
            delay(wait)
            val p = _state.value ?: return@launch
            if (p.channel.key != ch.key || p.stage != PlayerStage.NO_SIGNAL) return@launch
            tries++
            _state.value = p.copy(stage = PlayerStage.LOADING, attempt = p.attempt + 1)
            waitForPicture(ch)
        }
    }

    /**
     * What a film or series channel plays ([id]: its lineup id): the film or episode's [title], and
     * whether OK [paused] it. A pause shows the banner and keeps it up; carrying on lets it go.
     */
    fun queueState(id: String, title: String?, paused: Boolean) {
        val p = _state.value ?: return
        if (!(p.channel.queue || p.channel.playlist) || !p.channel.matches(id)) return
        val was = p.paused
        _state.value = p.copy(title = title, paused = paused)
        if (paused && !was) showBanner() else if (!paused && was && p.banner) showBanner()
    }

    /**
     * A film or series channel has nothing to play ([checking]: its films are still being checked), or
     * has something again ([checking] null): Loading until the picture comes.
     */
    fun queueEmpty(id: String, checking: Boolean?) {
        val p = _state.value ?: return
        if (!p.channel.queue || !p.channel.matches(id)) return
        if (checking != null) {
            stageJob?.cancel(); bannerJob?.cancel()
            _state.value = p.copy(stage = PlayerStage.EMPTY, checking = checking, banner = false, title = null, paused = false)
        } else if (p.stage == PlayerStage.EMPTY) {
            _state.value = p.copy(stage = PlayerStage.LOADING, checking = false)
            waitForPicture(p.channel)
        }
    }

    /** The app found a live stream for [key] and plays it: forgets an earlier [cannotPlay] for it. */
    fun canPlay(key: String) {
        if (blocked == key) blocked = null
    }

    private fun show(ch: LiveChannel, place: Place, origin: PlayOrigin?) {
        bannerJob?.cancel(); stageJob?.cancel()
        val same = _state.value?.channel?.key == ch.key
        // A number tuned, or a step, over the list: the list was of the channel before.
        if (!same) { miniList.close(); retryJob?.cancel(); tries = 0; _handOff.value = null }
        target = null
        if (blocked == ch.key) {
            _state.value = Player(ch, place, PlayerStage.NO_SIGNAL, origin = origin)
            return
        }
        if (ch.youtube) {
            val was = _state.value?.takeIf { same }
            // The same channel again (its own number, a pick from the list): it carries on as it is, and
            // still waits for its picture, or shows its banner, as it did.
            if (was != null) {
                _state.value = was.copy(channel = ch.copy(youtube = true, playlist = ch.playlist || was.channel.playlist), place = place, origin = origin)
                if (was.stage == PlayerStage.LOADING) waitForPicture(ch)
                if (was.banner) showBanner()
                return
            }
            if (youtubeApp() && !ch.playlist) {
                _state.value = Player(ch, place, PlayerStage.IN_APP, origin = origin)
                _handOff.value = HandOff(ch, ++handOffs)
                return
            }
            _state.value = Player(ch, place, PlayerStage.LOADING, origin = origin)
            waitForPicture(ch)
            return
        }
        val (id, st) = stream
        // Already on screen in the window: no Loading card for it; already failing: No signal at once.
        val playing = ch.matches(id) && (st == PlaybackState.PLAYING || st == PlaybackState.REBUFFERING)
        val failing = ch.matches(id) && st == PlaybackState.ERROR
        _state.value = Player(ch, place, if (playing) PlayerStage.PLAYING else if (failing) PlayerStage.NO_SIGNAL else PlayerStage.LOADING, origin = origin)
        if (playing) showBanner() else if (!failing) waitForPicture(ch)
    }

    /** Loading turns into No signal if [ch]'s picture has not come in [noSignalMs] (A2). */
    private fun waitForPicture(ch: LiveChannel) {
        stageJob?.cancel()
        stageJob = scope.launch {
            delay(noSignalMs)
            val p = _state.value
            if (p?.channel?.key == ch.key && p.stage == PlayerStage.LOADING) {
                _state.value = p.copy(stage = PlayerStage.NO_SIGNAL)
                retryLater(ch)
            }
        }
    }

    private fun showBanner() {
        bannerJob?.cancel()
        _state.update { it?.copy(banner = true) }
        bannerJob = scope.launch {
            delay(bannerMs)
            // A paused film keeps its banner: it says so.
            _state.update { if (it?.paused == true) it else it?.copy(banner = false) }
        }
    }

    /**
     * The next channel up or down the list, wrapping. Quick presses add up and the latest wins while
     * one is read; the place (where BACK lands) moves only when the channel there is shown, so a read
     * that fails or is not done leaves it on the channel still playing.
     */
    private fun step(dir: Int) {
        val p = _state.value ?: return
        val total = p.place.total
        if (total <= 1) return
        val index = ((target ?: p.place.index) + dir).mod(total)
        target = index
        val place = p.place.copy(index = index)
        stepJob?.cancel()
        stepJob = scope.launch {
            // My channels unfiltered are at hand; a filtered list is read as Categories reads it.
            val ch = if (place.mine && place.filter.isEmpty()) mine().getOrNull(index)
            else runCatching { data.channels(place.source, place.category, place.filter, index, 1) }.getOrNull()?.items?.firstOrNull()
            if (target != index) return@launch
            if (ch != null) show(ch, place, _state.value?.origin) else target = null
        }
    }

    private fun tuneNumber(number: Int) {
        val list = mine()
        val ch = resolve(number, list) ?: return
        stepJob?.cancel(); target = null
        show(ch, Place.mine(list.indexOf(ch), list.size), origin = null)
    }

    companion object {
        const val BANNER_MS = 5_000L
        const val NO_SIGNAL_AFTER_MS = 15_000L
        const val DIGIT_TIMEOUT_MS = 1_500L
        /** Waits before a YouTube channel with no picture is loaded again; the last one repeats. */
        val RETRY_MS = longArrayOf(10_000L, 30_000L, 60_000L, 120_000L)
        private val HANDLED = PlayerResult(true)
        private val NOT_HANDLED = PlayerResult(false)

        /** Simple mode's rule (ChannelNavigator.resolve): the number, else the next one up, else the first. */
        fun resolve(number: Int, mine: List<LiveChannel>): LiveChannel? {
            val numbered = mine.filter { it.number != null }.sortedBy { it.number }
            if (numbered.isEmpty()) return null
            return numbered.firstOrNull { it.number == number } ?: numbered.firstOrNull { it.number!! > number } ?: numbered.first()
        }

        private fun LiveChannel.matches(id: String?): Boolean = id != null && (key == id || lineupId == id)
    }
}
