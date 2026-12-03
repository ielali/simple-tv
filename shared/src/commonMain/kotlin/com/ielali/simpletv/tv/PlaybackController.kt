package com.ielali.simpletv.tv

import com.ielali.simpletv.player.PlaybackState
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
 * - [ELSEWHERE]: not a live stream (a film or series channel, or YouTube): those play in Simple mode
 *   until Full mode has their players (M5, and YouTube later).
 */
enum class PlayerStage { LOADING, PLAYING, NO_SIGNAL, ELSEWHERE }

data class Player(
    val channel: LiveChannel,
    val place: Place,
    val stage: PlayerStage = PlayerStage.LOADING,
    /** The now-playing banner (board Playing): shown for a while on a new picture, and on INFO or OK. */
    val banner: Boolean = false,
)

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
    /** Number keys typed and not yet tuned, shown over whatever screen is up. */
    val digits: StateFlow<String> = tuner.pendingDigits

    private var bannerJob: Job? = null
    private var stageJob: Job? = null
    private var stepJob: Job? = null
    /** What the engine last said, and for which channel id (a lineup id or a catalog key). */
    private var stream: Pair<String?, PlaybackState> = null to PlaybackState.IDLE

    init {
        scope.launch { tuner.tuneRequests.collect(::tuneNumber) }
    }

    /** Plays [ch] full screen; [place] is the list it was chosen from. */
    fun open(ch: LiveChannel, place: Place) {
        stepJob?.cancel()
        show(ch, place)
    }

    fun close() {
        stepJob?.cancel(); bannerJob?.cancel(); stageJob?.cancel()
        tuner.onCancel()
        _state.value = null
    }

    fun onKey(key: RemoteKey?, repeat: Boolean = false): PlayerResult {
        val p = _state.value ?: return NOT_HANDLED
        if (key == null) return NOT_HANDLED
        val pending = digits.value.isNotEmpty()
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
            // Kept for the channel list over the video and Options (boards Mini-list, Options), later.
            RemoteKey.LEFT, RemoteKey.RIGHT, RemoteKey.MENU, RemoteKey.SETTINGS -> HANDLED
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
            PlaybackState.PLAYING, PlaybackState.REBUFFERING -> if (p.stage == PlayerStage.LOADING || p.stage == PlayerStage.NO_SIGNAL) {
                stageJob?.cancel()
                _state.value = p.copy(stage = PlayerStage.PLAYING)
                showBanner()
            }
            PlaybackState.ERROR -> if (p.stage == PlayerStage.LOADING) { stageJob?.cancel(); _state.value = p.copy(stage = PlayerStage.NO_SIGNAL) }
            PlaybackState.TUNING, PlaybackState.IDLE -> Unit
        }
    }

    /**
     * The app found nothing to play for [key]: gone from the catalog ([elsewhere] false, shown as No
     * signal), or not a live stream ([elsewhere] true).
     */
    fun cannotPlay(key: String, elsewhere: Boolean) {
        val p = _state.value ?: return
        if (p.channel.key != key) return
        stageJob?.cancel()
        _state.value = p.copy(stage = if (elsewhere) PlayerStage.ELSEWHERE else PlayerStage.NO_SIGNAL, banner = false)
    }

    private fun show(ch: LiveChannel, place: Place) {
        bannerJob?.cancel(); stageJob?.cancel()
        val (id, st) = stream
        // Already on screen in the window: no Loading card for it.
        val playing = ch.matches(id) && (st == PlaybackState.PLAYING || st == PlaybackState.REBUFFERING)
        _state.value = Player(ch, place, if (playing) PlayerStage.PLAYING else PlayerStage.LOADING)
        if (playing) showBanner() else stageJob = scope.launch {
            delay(noSignalMs)
            _state.update { p -> if (p?.channel?.key == ch.key && p.stage == PlayerStage.LOADING) p.copy(stage = PlayerStage.NO_SIGNAL) else p }
        }
    }

    private fun showBanner() {
        bannerJob?.cancel()
        _state.update { it?.copy(banner = true) }
        bannerJob = scope.launch {
            delay(bannerMs)
            _state.update { it?.copy(banner = false) }
        }
    }

    /** The next channel up or down the list, wrapping. The latest press wins while one is read. */
    private fun step(dir: Int) {
        val p = _state.value ?: return
        val total = p.place.total
        if (total <= 1) return
        val index = (p.place.index + dir).mod(total)
        val place = p.place.copy(index = index)
        _state.value = p.copy(place = place)
        stepJob?.cancel()
        stepJob = scope.launch {
            val ch = if (place.mine) mine().getOrNull(index)
            else runCatching { data.channels(place.source, place.category, place.filter, index, 1) }.getOrNull()?.items?.firstOrNull()
            if (ch != null && _state.value?.place == place) show(ch, place)
        }
    }

    private fun tuneNumber(number: Int) {
        val list = mine()
        val ch = resolve(number, list) ?: return
        stepJob?.cancel()
        show(ch, Place.mine(list.indexOf(ch), list.size))
    }

    companion object {
        const val BANNER_MS = 5_000L
        const val NO_SIGNAL_AFTER_MS = 15_000L
        const val DIGIT_TIMEOUT_MS = 1_500L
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
