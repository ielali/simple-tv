package com.ielali.simpletv.tv

import com.ielali.simpletv.youtube.YouTubeReports
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * How a trailer is going: [LOADING] until YouTube's player says it plays; [REFUSED] when it will not
 * play here (its owner does not allow it outside YouTube, it is gone, or no picture came in time).
 */
enum class TrailerStage { LOADING, PLAYING, REFUSED }

/**
 * A film's trailer full screen (M7b slice 5). [attempt] changes with every opening, so its page is
 * loaded anew. [noApp]: Watch on YouTube was chosen and the YouTube app is not on this TV.
 */
data class Trailer(
    val film: LibraryItem,
    val videoId: String,
    val stage: TrailerStage = TrailerStage.LOADING,
    val noApp: Boolean = false,
    val attempt: Int = 0,
)

/** [closed]: BACK closed the trailer; the details under it are on screen again. */
data class TrailerResult(val handled: Boolean, val closed: Boolean = false)

/**
 * A film's trailer, played full screen over its details by YouTube's official player (A4, ADR-031),
 * nothing drawn over it. Pure: the screen draws [state] and its page's reports come to [report].
 *
 * - It is not the film: nothing of it is kept as the film's place (slice 3's progress).
 * - YouTube refusing it, or no picture within [LOAD_TIMEOUT_MS] of any page built for it, shows a
 *   sentence and Watch on YouTube, which OK opens in the YouTube app ([openApp]), never a browser,
 *   and only while the title may be played ([mayHandOff], F4); without the app the TV says so. Never
 *   a black screen (A2). Each page's reports carry its token: an earlier page's are not heard.
 * - BACK closes it, and so does its end: the details are there again, focus on Trailer.
 * - Number keys are the shell's (F3), as during a film; volume, mute and power reach the TV (A1).
 */
class TrailerController(private val scope: CoroutineScope) {
    private val _state = MutableStateFlow<Trailer?>(null)
    /** The trailer full screen, or null. */
    val state: StateFlow<Trailer?> = _state.asStateFlow()

    /** Opens the video [id] in the official YouTube app; false when it is not on this TV. */
    var openApp: (id: String) -> Boolean = { false }

    private var attempts = 0
    private var timeout: Job? = null

    fun open(film: LibraryItem, videoId: String) {
        _state.value = Trailer(film, videoId, attempt = ++attempts)
        // Its page has a wait of its own ([pageShown]); this one covers the moment before it is built.
        waitForPicture()
    }

    fun close() {
        timeout?.cancel()
        _state.value = null
    }

    /** What the trailer's page reports, as YouTubeReports names it. */
    /**
     * Whether the title may be handed to the YouTube app now: its details are open, it is not locked,
     * and the TV knows whether it is adult (F4). The shell answers it.
     */
    var mayHandOff: () -> Boolean = { true }

    /** Counts the pages built; [page] is the one on screen, 0 for none. */
    private var pages = 0
    private var page = 0

    /**
     * A page of YouTube's player was built for the trailer (it opened, or came back from HOME or from
     * under a dialog): it loads the trailer afresh and has its own wait for a picture (A2). A refused
     * trailer stays refused. The token names its reports.
     */
    fun pageShown(): Int {
        page = ++pages
        val t = _state.value ?: return page
        if (t.stage != TrailerStage.REFUSED) {
            _state.value = t.copy(stage = TrailerStage.LOADING)
            waitForPicture()
        }
        return page
    }

    /** Page [token] is gone (HOME, a dialog over it): nothing is refused while it is away, and it says no more. */
    fun pageGone(token: Int) {
        if (token != page) return
        page = 0
        timeout?.cancel()
    }

    private fun waitForPicture() {
        timeout?.cancel()
        timeout = scope.launch {
            delay(LOAD_TIMEOUT_MS)
            _state.value?.takeIf { it.stage == TrailerStage.LOADING }?.let { _state.value = it.copy(stage = TrailerStage.REFUSED) }
        }
    }

    /**
     * What page [token] reports, as YouTubeReports names it. Only the page on screen is heard: an
     * earlier one's word, still on its way, never reaches a trailer opened or built since.
     */
    fun report(token: Int, state: Int) {
        if (token == 0 || token != page) return
        val t = _state.value ?: return
        when (state) {
            // The player is ready: the wait for its picture counts from here, as full screen's does.
            YouTubeReports.READY -> if (t.stage == TrailerStage.LOADING) waitForPicture()
            YouTubeReports.PLAYING -> if (t.stage == TrailerStage.LOADING) {
                timeout?.cancel()
                _state.value = t.copy(stage = TrailerStage.PLAYING)
            }
            YouTubeReports.STUCK -> {
                timeout?.cancel()
                _state.value = t.copy(stage = TrailerStage.REFUSED)
            }
            YouTubeReports.ENDED -> if (t.stage == TrailerStage.PLAYING) close()
        }
    }

    fun onKey(key: RemoteKey?, repeat: Boolean = false): TrailerResult {
        val t = _state.value ?: return NOT_HANDLED
        if (key == null) return NOT_HANDLED
        return when (key) {
            RemoteKey.HOME, RemoteKey.TV -> NOT_HANDLED
            in RemoteKey.DIGITS -> NOT_HANDLED
            RemoteKey.BACK, RemoteKey.ESCAPE -> if (repeat) HANDLED else { close(); TrailerResult(true, closed = true) }
            RemoteKey.OK -> {
                if (!repeat && t.stage == TrailerStage.REFUSED && mayHandOff() && !openApp(t.videoId)) {
                    _state.value = _state.value?.copy(noApp = true)
                }
                HANDLED
            }
            else -> HANDLED
        }
    }

    /** A touch on Watch on YouTube, as OK on it. */
    fun tapWatch() {
        onKey(RemoteKey.OK)
    }

    companion object {
        /** How long a trailer may take to show a picture before it counts as refused. */
        const val LOAD_TIMEOUT_MS = 20_000L
        private val HANDLED = TrailerResult(true)
        private val NOT_HANDLED = TrailerResult(false)
    }
}
