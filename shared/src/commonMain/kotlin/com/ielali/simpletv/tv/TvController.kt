package com.ielali.simpletv.tv

import com.ielali.simpletv.data.AppSettings
import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.data.ChannelList
import com.ielali.simpletv.data.SourceType
import com.ielali.simpletv.data.YouTubePlayback
import com.ielali.simpletv.guard.ButtonRoles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile

/** Opens channels outside Simple TV (the YouTube app) and brings Simple TV back. Android side: ExternalPlayer. */
interface ExternalLauncher {
    /** Returns false when no app can play the channel. */
    fun open(channel: Channel): Boolean
    fun bringAppToFront()
}

interface LastChannelStore {
    fun get(): Int?
    fun put(number: Int)
}

/**
 * What the TV tells the platform about apps it opened on purpose (the YouTube hand-off). On Android the
 * home guard reads it, as `GuardState`, to let YouTube stay in front and to pick YouTube's account.
 */
interface HandOffState {
    /** Apps Telly opened on purpose; they may stay in front. */
    var allowedExternalPackages: Set<String>

    /** When Telly last opened the YouTube app (the [TvController]'s clock). */
    var externalLaunchedAt: Long
}

/**
 * The TV itself: which channel is on, digit entry, the banner, and whether the channel plays inside
 * Simple TV or in the YouTube app. App-scoped, so it keeps working while the YouTube app is in front:
 * the home guard routes remote keys here, and YouTube-to-YouTube changes never show Simple TV's screen.
 *
 * In the shared core (ADR-035): keys arrive as [RemoteKey]s, mapped once from Android's key codes by the
 * app's `RemoteKeys`; the activity and the guard are thin adapters.
 */
class TvController(
    private val scope: CoroutineScope,
    private val channelList: StateFlow<ChannelList>,
    private val settings: StateFlow<AppSettings>,
    private val launcher: ExternalLauncher,
    private val lastChannel: LastChannelStore,
    private val handOff: HandOffState,
    /**
     * Epoch millis. Required, not defaulted: kotlinx-datetime's Clock.System uses java.time on Android,
     * which API 24-25 lack (minSdk 24, no desugaring); Android passes System::currentTimeMillis.
     */
    private val clock: () -> Long,
    entryTimeoutMs: Long = 1500L,
    private val bannerMs: Long = 6000L,
    private val reopenGraceMs: Long = 5000L,
    private val wakeSettleMs: Long = 3000L,
    private val listIdleMs: Long = 60_000L,
) {
    val tuner = ChannelTuner(scope, entryTimeoutMs)

    private val _current = MutableStateFlow<Channel?>(null)
    val current: StateFlow<Channel?> = _current.asStateFlow()

    private val _appVisible = MutableStateFlow(false)
    val appVisible: StateFlow<Boolean> = _appVisible.asStateFlow()

    /** When the current channel started, and whether the caregiver started it from the config page. */
    @Volatile var since: Long = 0L
        private set
    @Volatile var startedFromApp: Boolean = false
        private set

    private val _externalUnavailable = MutableStateFlow(false)
    val externalUnavailable: StateFlow<Boolean> = _externalUnavailable.asStateFlow()

    private val bannerShown = MutableStateFlow(false)
    val bannerVisible: StateFlow<Boolean> = combine(bannerShown, tuner.pendingDigits) { shown, digits ->
        shown || digits.isNotEmpty()
    }.stateIn(scope, SharingStarted.Eagerly, false)

    private var bannerJob: Job? = null
    private var lastExternalOpen: Long? = null

    /** The channel list (ADR-022): the highlighted row, or null while it is closed. */
    private val _listIndex = MutableStateFlow<Int?>(null)
    val listIndex: StateFlow<Int?> = _listIndex.asStateFlow()
    private var listJob: Job? = null

    /** Rows the screen fits in the list; a page up or down moves this many. Set by the screen. */
    @Volatile var listPage: Int = 5

    /** The channel watched before this one, for "previous channel" (a lone 0, or a button the caregiver chose). */
    @Volatile private var previousId: String? = null

    val sortedChannels: List<Channel> get() = channelList.value.sorted()

    init {
        scope.launch {
            tuner.tuneRequests.collect { n ->
                // A lone 0 (there is no channel 0) goes back to the previous channel, like a recall button.
                if (n != 0 || !previousChannel()) switchTo(ChannelNavigator.resolve(n, sortedChannels))
            }
        }
        scope.launch { channelList.collect { reconcile(it.sorted()) } }
        // Switching the YouTube mode on the config page re-applies the current channel.
        // Leaving Simple mode closes its channel list, so nothing previews behind Full mode's screen.
        scope.launch {
            settings.map { it.mode }.distinctUntilChanged().drop(1).collect { m ->
                if (m != com.ielali.simpletv.data.TvMode.SIMPLE) closeList()
            }
        }
        scope.launch {
            settings.map { it.youtubePlayback }.distinctUntilChanged().drop(1).collect {
                _current.value?.let { ch -> switchTo(ch, launch = _appVisible.value || isExternalFront()) }
            }
        }
    }

    /**
     * True while something on Telly's own screen must stay in front (the leave-PIN band, a sign-in
     * code): a channel that lives in the YouTube app waits until it closes ([resumeExternal]).
     */
    var holdsScreen: () -> Boolean = { false }

    /** After the band or code closes: a channel that lives in the YouTube app goes back there. */
    fun resumeExternal() {
        val ch = _current.value ?: return
        if (_appVisible.value && _listIndex.value == null && usesExternalPlayer(ch)) openExternal(ch)
    }

    fun usesExternalPlayer(channel: Channel?): Boolean =
        // Only Simple mode hands channels to the YouTube app; Full mode never opens it by itself.
        settings.value.mode == com.ielali.simpletv.data.TvMode.SIMPLE &&
            channel?.type == SourceType.YOUTUBE &&
            settings.value.youtubePlayback == YouTubePlayback.YOUTUBE_APP &&
            !_externalUnavailable.value &&
            // Playlist channels always play inside Simple TV, where the remote can move through them (ADR-023).
            !com.ielali.simpletv.youtube.YouTubeEmbed.isPlaylist(channel.url)

    /** True while the viewer watches the current channel in the YouTube app rather than Simple TV. */
    fun isExternalFront(): Boolean = !_appVisible.value && usesExternalPlayer(_current.value)

    /**
     * Remote keys for channel control, from Simple TV's screen or (via the guard) from over YouTube.
     * Returns true when consumed. MENU/SETTINGS are screen-specific and handled by the caller.
     */
    fun onRemoteKey(key: RemoteKey?): Boolean = if (_listIndex.value != null) onListKey(key) else when (val k = key) {
        null -> false // a button with no name in Telly
        in RemoteKey.DIGITS -> { tuner.onDigit(k.digit!!); true }
        RemoteKey.CHANNEL_UP, RemoteKey.UP, RemoteKey.PAGE_UP -> { channelUp(); true }
        RemoteKey.CHANNEL_DOWN, RemoteKey.DOWN, RemoteKey.PAGE_DOWN -> { channelDown(); true }
        RemoteKey.OK -> {
            if (!tuner.onConfirm()) showBanner()
            true
        }
        RemoteKey.INFO, RemoteKey.GUIDE, RemoteKey.HOME, RemoteKey.TV -> { showBanner(); true }
        RemoteKey.BACK -> { tuner.onCancel(); true } // never leave the TV by accident
        else -> false
    }

    /**
     * The job the caregiver gave this button on the config page, if any. Takes the platform's key code,
     * as settings.json stores buttons that way (ButtonRoles).
     */
    fun roleOf(keyCode: Int): ButtonRoles.Role? =
        settings.value.let { ButtonRoles.roleOf(keyCode, it.listButtons, it.previousButtons, it.menuButtons) }

    fun isListOpen(): Boolean = _listIndex.value != null

    /** The list button: opens the list on the channel being watched, or closes it. */
    fun toggleList() = if (isListOpen()) closeList() else openList()

    fun openList() {
        val sorted = sortedChannels
        if (sorted.isEmpty()) return
        tuner.onCancel()
        bannerJob?.cancel()
        bannerShown.value = false
        _listIndex.value = ChannelListNav.start(_current.value, sorted)
        armList()
        // Over YouTube or another app: Simple TV comes forward to show the list.
        if (!_appVisible.value) launcher.bringAppToFront()
    }

    /** Closes the list without changing channel; a channel that lives in the YouTube app goes back there. */
    fun closeList() {
        if (_listIndex.value == null) return
        listJob?.cancel()
        _listIndex.value = null
        val ch = _current.value
        if (_appVisible.value && ch != null && usesExternalPlayer(ch) && !holdsScreen()) openExternal(ch)
    }

    /**
     * A key while the list is open. Returns false for keys that are not the list's (volume, power...).
     * [key] is null for a button with no name in Telly: an empty list closes on it, as on any key.
     */
    fun onListKey(key: RemoteKey?): Boolean {
        val index = _listIndex.value ?: return false
        val sorted = sortedChannels
        return when (val step = ChannelListNav.onKey(key, index, sorted.size, listPage.coerceAtLeast(1))) {
            is ChannelListNav.Step.Highlight -> { _listIndex.value = step.index; armList(); true }
            is ChannelListNav.Step.Watch -> {
                listJob?.cancel()
                _listIndex.value = null
                switchTo(sorted[step.index])
                true
            }
            is ChannelListNav.Step.Digit -> { closeList(); tuner.onDigit(step.digit); true }
            ChannelListNav.Step.Close -> { closeList(); true }
            ChannelListNav.Step.Ignore -> { armList(); true }
            ChannelListNav.Step.Pass -> false
        }
    }

    /** The highlighted channel while the list is open. */
    fun listChannel(): Channel? = _listIndex.value?.let { sortedChannels.getOrNull(it) }

    private fun armList() {
        listJob?.cancel()
        listJob = scope.launch {
            delay(listIdleMs)
            listLeftAlone()
        }
    }

    /** Nobody touched the list for a minute: it closes and the channel that was on comes back. Only OK changes channel. */
    private fun listLeftAlone() = closeList()

    /** Back to the channel watched before this one. False when there is none. */
    fun previousChannel(): Boolean {
        val prev = previousId?.let { id -> sortedChannels.firstOrNull { it.id == id } } ?: run { showBanner(); return false }
        if (isListOpen()) { listJob?.cancel(); _listIndex.value = null }
        switchTo(prev)
        return true
    }

    /** Channels that failed to play a moment ago; channel up/down steps over them (set by the app). */
    @Volatile var skipWhenZapping: (Channel) -> Boolean = { false }

    fun channelUp() = switchTo(ChannelNavigator.next(_current.value, sortedChannels, skipWhenZapping))
    fun channelDown() = switchTo(ChannelNavigator.previous(_current.value, sortedChannels, skipWhenZapping))

    /** MainActivity reports when its screen starts and stops being visible. */
    fun onAppVisible(visible: Boolean) {
        _appVisible.value = visible
        if (!visible || _listIndex.value != null) return // the list is open over the channel
        if (holdsScreen()) return // the leave-PIN band or a sign-in code is on Telly's screen
        val ch = _current.value
        // Back on Simple TV's screen while the channel lives in YouTube (boot, or YouTube closed itself):
        // reopen it, but not in a tight loop if YouTube keeps bouncing back.
        if (usesExternalPlayer(ch) && ch != null) {
            val last = lastExternalOpen
            if (last == null || clock() - last >= reopenGraceMs) openExternal(ch)
        }
    }

    private var wakeJob: Job? = null
    private var sleptAt: Long? = null

    /** False while the household has paused the guard: whatever is in front is theirs, so a wake leaves it. */
    var reopensOnWake: () -> Boolean = { true }

    /** The TV's screen turned off: any channel opened after this counts as reopened for [onWake]. */
    fun onSleep() {
        wakeJob?.cancel()
        sleptAt = clock()
    }

    /**
     * The TV woke up (screen on). Usually the stock home flashes and the guard brings Telly forward,
     * which reopens a YouTube channel ([onAppVisible]). But a TV woken over HDMI can go straight back
     * to the YouTube app, whose live video stalls where it was paused: if nothing has reopened the
     * channel since the screen went off, and YouTube is still in front once the wake settles, tune it
     * again. This open does not start [onAppVisible]'s grace, so a guard that brings Telly forward
     * later still gets the channel reopened rather than a waiting screen.
     */
    fun onWake() {
        wakeJob?.cancel()
        val since = sleptAt ?: clock()
        wakeJob = scope.launch {
            delay(wakeSettleMs)
            val ch = _current.value ?: return@launch
            val last = lastExternalOpen
            if (last != null && last >= since) return@launch // the guard or the viewer already reopened it
            if (isExternalFront() && _listIndex.value == null && !holdsScreen() && reopensOnWake()) {
                openExternal(ch, startsGrace = false)
            }
        }
    }

    /**
     * "Play on TV now" from the config page: a lineup channel, or a [preview] that is not in the lineup
     * (number 0), which is played but never remembered as the last channel.
     */
    fun playFromApp(channel: Channel) {
        switchTo(channel, launch = true, fromApp = true)
    }

    fun switchTo(channel: Channel?, launch: Boolean = true, fromApp: Boolean = false) {
        _externalUnavailable.value = false
        val old = _current.value
        if (old != null && old.number > 0 && channel?.id != old.id) previousId = old.id
        if (channel?.id != _current.value?.id || fromApp) {
            since = clock()
            startedFromApp = fromApp
        }
        _current.value = channel
        if (channel == null) {
            handOff.allowedExternalPackages = emptySet()
            return
        }
        if (channel.number > 0) lastChannel.put(channel.number)
        if (usesExternalPlayer(channel)) {
            handOff.allowedExternalPackages = YOUTUBE_PACKAGES
            if (launch) openExternal(channel)
        } else {
            handOff.allowedExternalPackages = emptySet()
            // Leaving YouTube for a stream or embed: Simple TV's screen has to come forward.
            if (launch && !_appVisible.value) launcher.bringAppToFront()
        }
        showBanner()
    }

    private fun openExternal(channel: Channel, startsGrace: Boolean = true) {
        handOff.allowedExternalPackages = YOUTUBE_PACKAGES
        if (startsGrace) lastExternalOpen = clock()
        handOff.externalLaunchedAt = clock()
        if (!launcher.open(channel)) {
            _externalUnavailable.value = true // the screen falls back to the embedded player
            handOff.allowedExternalPackages = emptySet()
            if (!_appVisible.value) launcher.bringAppToFront()
        }
    }

    fun showBanner(forMs: Long = bannerMs) {
        bannerJob?.cancel()
        bannerShown.value = true
        bannerJob = scope.launch {
            delay(forMs)
            bannerShown.value = false
        }
    }

    private fun reconcile(sorted: List<Channel>) {
        val cur = _current.value
        // Only touch the screen or YouTube when the viewer is actually watching.
        val watching = _appVisible.value || isExternalFront()
        when {
            sorted.isEmpty() -> switchTo(null)
            cur == null -> {
                // First load: pick the last-watched channel silently; onAppVisible starts playback.
                val restored = ChannelNavigator.resolve(lastChannel.get() ?: sorted.first().number, sorted)
                _current.value = restored
                since = clock()
                handOff.allowedExternalPackages = if (usesExternalPlayer(restored)) YOUTUBE_PACKAGES else emptySet()
            }
            cur.number == 0 -> Unit // a "Play on TV" preview stays on until the viewer changes channel
            sorted.none { it.id == cur.id } -> switchTo(ChannelNavigator.resolve(cur.number, sorted), launch = watching)
            else -> sorted.first { it.id == cur.id }.takeIf { it != cur }?.let { switchTo(it, launch = watching) }
        }
    }

    companion object {
        /** The YouTube apps on Android TV and phones (HomeGuardPolicy's YOUTUBE_PACKAGES; a test keeps them equal). */
        val YOUTUBE_PACKAGES = setOf("com.google.android.youtube.tv", "com.google.android.youtube")
    }
}
