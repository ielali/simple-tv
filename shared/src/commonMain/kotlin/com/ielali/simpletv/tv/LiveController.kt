package com.ielali.simpletv.tv

import com.ielali.simpletv.data.MyChannelsEdit
import com.ielali.simpletv.data.RefreshFailure
import com.ielali.simpletv.data.SourceProblem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where Live TV's channels come from: My channels, one subscription, or the household's YouTube channels. */
enum class SourceKind { MINE, SUBSCRIPTION, YOUTUBE }

/**
 * A card on the Sources board. [problem]: the subscription's last refresh failed: it ended (board
 * State-expired), or was refused or not answered (board Sources-offline).
 */
data class LiveSource(
    val id: String,
    val kind: SourceKind,
    val name: String,
    val channels: Int,
    val categories: Int = 0,
    val problem: SourceProblem? = null,
    /** Some of its categories are hidden (F4): the screen says so, never which. */
    val hidden: Boolean = false,
) {
    /** The provider has ended it: opening it shows State-expired, not its categories. */
    val ended: Boolean get() = problem?.kind == RefreshFailure.ENDED

    /** Refused or not answering: its card has the offline bar and Try again under it; its saved categories still open. */
    val offline: Boolean get() = problem != null && !ended
}

/**
 * What a category lists: My channels, the YouTube channels, one of the provider's groups ([id] "" is
 * "No category"), or Search's live results across subscriptions (a full-screen place only, M4).
 */
enum class CategoryKind { MINE, YOUTUBE, GROUP, SEARCH }

data class LiveCategory(val id: String, val name: String, val count: Int, val kind: CategoryKind = CategoryKind.GROUP)

/**
 * A channel as Live TV shows it: the name without its tags and the tags as [chips] (ChannelName).
 * [number] only for My channels (F3). A lineup channel has [lineupId]; a subscription's other channels
 * are found by [providerId] and [itemId] when they play, since lists carry no address.
 */
data class LiveChannel(
    val key: String,
    val name: String,
    val chips: List<String> = emptyList(),
    val number: Int? = null,
    val logo: String? = null,
    val lineupId: String? = null,
    val providerId: String? = null,
    val itemId: String? = null,
    val youtube: Boolean = false,
    /** A film or series channel of My channels: full screen, Right, Left and OK move within it (ADR-019, M5 Q9). */
    val queue: Boolean = false,
    /** The name as the provider sends it, prefixes and all: the Guide matches this, not [name] (M6). */
    val rawName: String? = null,
    /** The provider's guide id (`epg_channel_id` / `tvg-id`), for the Guide (M6). */
    val epgId: String? = null,
    /** A subscription's channel: the provider's own number, shown but never tuned (F3, M7b). */
    val providerNumber: Int? = null,
    /** A YouTube playlist channel: Left, Right and OK move within it full screen (ADR-023). */
    val playlist: Boolean = false,
)

/** One page of a category: the [total] it comes from and the items from [offset]. */
data class LivePage(val total: Int, val offset: Int, val items: List<LiveChannel>)

/** What Live TV reads; the app answers from My channels and the cache database (ADR-038). */
interface LiveData {
    /** My channels, by number. */
    suspend fun mine(): List<LiveChannel>

    /** My channels first, then each subscription, then YouTube when My channels holds any. */
    suspend fun sources(): List<LiveSource>

    suspend fun categories(source: LiveSource): List<LiveCategory>

    /**
     * Whether [channel] is in a category the TV shows (F4). My channels' entries always are (plan Q6);
     * a subscription's channel is not once its category is hidden.
     */
    suspend fun shown(channel: LiveChannel): Boolean = true

    /** Channels of [category] whose names hold every word of [filter], from [offset], at most [limit]. */
    suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int): LivePage

    /** Adds a subscription's channel to My channels with the next free number; that number, or null when it could not. */
    suspend fun add(channel: LiveChannel): Int? = null

    /**
     * Refreshes [source] now and returns when it is done: Try again (M7b). A refresh already running
     * for it (the page's, the daily one) is waited for, not started again.
     */
    suspend fun retry(source: LiveSource) {}

    /** When the next daily update runs, epoch millis (State-empty says so); null when unknown. */
    suspend fun nextUpdate(): Long? = null

    /** Takes a lineup entry out of My channels. */
    suspend fun remove(channel: LiveChannel) {}

    /**
     * Moves a lineup entry to just after [after] (null: the top), the numbers staying in their slots
     * (MyChannelsEdit.moveAfter). Only this move is saved, so the page's changes meanwhile are kept.
     */
    suspend fun move(channel: LiveChannel, after: LiveChannel?) {}
}

/** [ENDED]: a subscription the provider has ended (board State-expired), opened from Sources or the Browse card. */
enum class LiveScreen { HOME, SOURCES, CATEGORIES, ENDED }

/** State-expired's buttons, start to end: Try again lands with focus. */
enum class EndedButton { TRY_AGAIN, SUBSCRIPTIONS }

/** Where focus is on Categories: the Filter button, the category list or the channel list. */
enum class LiveColumn { FILTER, CATEGORIES, CHANNELS }

/**
 * Categories and channels (board Categories). Only the rows on screen are kept here: [firstCategory]
 * and [firstChannel] are the top rows drawn, [rows] the channels from [firstChannel] (null while
 * their page loads).
 */
data class Browse(
    val source: LiveSource,
    val categories: List<LiveCategory>,
    val category: Int = 0,
    val firstCategory: Int = 0,
    val column: LiveColumn = LiveColumn.CATEGORIES,
    val filter: String = "",
    val editingFilter: Boolean = false,
    val total: Int = 0,
    val channel: Int = 0,
    val firstChannel: Int = 0,
    val rows: List<LiveChannel?> = emptyList(),
    /** The open list's first page has come: until then an empty list is still loading. */
    val listed: Boolean = false,
    /**
     * The open category has no channels at all (board State-empty): the provider lists it, the list
     * has come, and no filter narrowed it. Focus in [LiveColumn.CHANNELS] is on Back to categories.
     */
    val empty: Boolean = false,
    /** When the next daily update runs (State-empty's time), epoch millis; null when unknown. */
    val nextUpdate: Long? = null,
) {
    val open: LiveCategory? get() = categories.getOrNull(category)
}

data class LiveState(
    val screen: LiveScreen = LiveScreen.HOME,
    val mine: List<LiveChannel> = emptyList(),
    /** Home's focus along My channels; `mine.size` is the Browse card at the row's end. */
    val homeFocus: Int = 0,
    /** Whether focus is in Live TV's content at all (false while the tab row has it). */
    val active: Boolean = false,
    /** The channel in the video window. */
    val playing: LiveChannel? = null,
    val sources: List<LiveSource> = emptyList(),
    val sourceFocus: Int = 0,
    val browse: Browse? = null,
    /** Home's focus on the hero's buttons (index into [heroButtons]); null while it is on My channels. */
    val heroFocus: Int? = null,
    /** Sources: focus is on the offline bar's Try again, under the focused card. */
    val sourceRetry: Boolean = false,
    /** Subscriptions being refreshed by Try again, by id: the button waits while one runs. */
    val retrying: Set<String> = emptySet(),
    /** State-expired: the subscription the provider has ended, and the button in focus. */
    val ended: LiveSource? = null,
    val endedFocus: EndedButton = EndedButton.TRY_AGAIN,
    /** State-expired was opened from Sources, so BACK returns there (else to Home). */
    val endedViaSources: Boolean = false,
    /** Categories: focus is on the offline bar's Try again, under the categories. */
    val categoryRetry: Boolean = false,
) {
    /**
     * The subscription whose categories are open has the offline bar (board Sources-offline), as a
     * lone subscription does, opened straight from Home's Browse card. DOWN past the last category
     * reaches its Try again.
     */
    val categoriesBar: LiveSource? get() = browse?.source?.takeIf { screen == LiveScreen.CATEGORIES && it.offline }

    /** The card with the focus look on Sources: none while the offline bar's Try again has it. */
    val focusedCard: Int? get() = sourceFocus.takeIf { !(sourceRetry && offlineBar != null) }

    /** The card in focus on Sources has the offline bar (board Sources-offline). */
    val offlineBar: LiveSource? get() = sources.getOrNull(sourceFocus)?.takeIf { screen == LiveScreen.SOURCES && it.offline }

    /** The channel Home's hero describes: the focused card's, else the one playing. */
    val hero: LiveChannel? get() =
        if (active && screen == LiveScreen.HOME && heroFocus == null) mine.getOrNull(homeFocus) ?: playing else playing
    val onBrowseCard: Boolean get() = homeFocus >= mine.size

    /** The hero's buttons (board B-Hero): Watch, and Add while what plays is not in My channels. */
    val heroButtons: List<ChannelOption> get() = heroButtons(playing, mine)
}

/** Watch, and Add to My channels for a subscription's channel not yet in it while a number is left (9999). */
fun heroButtons(ch: LiveChannel?, mine: List<LiveChannel>): List<ChannelOption> = when {
    ch == null -> emptyList()
    ch.lineupId == null && ch.providerId != null && ch.itemId != null && MyChannelsEdit.canAdd(mine.mapNotNull { it.number }) ->
        listOf(ChannelOption.WATCH, ChannelOption.ADD)
    else -> listOf(ChannelOption.WATCH)
}

/** [toTabs]: focus leaves Live TV's content for the tab row (UP at the top, BACK on Home). */
data class LiveResult(val handled: Boolean, val toTabs: Boolean = false)

/**
 * Live TV (M3 slice 4): Home with My channels and the video window, Sources, and Categories with
 * channels paged by [PAGE] from the database. Pure: the screen draws [state] and the shell hands it
 * the remote keys while focus is in Live TV's content.
 *
 * - Home lands on the playing channel; resting on a card for [previewDelayMs] plays it in the window,
 *   OK plays it at once. The Browse card at the row's end opens Sources, or a lone source's categories.
 * - Sources lands on the source last used; Categories on the category last used, its channel focus kept.
 * - BACK steps back the way the viewer came: Categories → Sources (or Home) → the tab row.
 * - Held arrows speed up; channel and page up/down move a screenful.
 */
class LiveController(
    private val scope: CoroutineScope,
    private val data: LiveData,
    private val previewDelayMs: Long = PREVIEW_DELAY_MS,
) {
    private val _state = MutableStateFlow(LiveState())
    val state: StateFlow<LiveState> = _state.asStateFlow()

    /** Full-screen playback (slice 5): OK on a channel, or a number typed anywhere in Full mode. */
    val player = PlaybackController(scope, data, mine = { _state.value.mine })

    /** My channels' editing with the remote (M4): Options, Mine-options, Mine-reorder. */
    val editor = MineEditor(scope, data, mine = { _state.value.mine }, watch = ::watch, changed = ::afterEdit)

    private var previewJob: Job? = null
    private var listJob: Job? = null
    private var busy: Job? = null
    /** The lineup channel to start on once My channels has loaded (the one Simple mode was on). */
    private var startOn: String? = null
    /** Whether Sources was shown on the way in, so BACK from Categories returns to it. */
    private var viaSources = false
    private var lastSource: String? = null
    /** Per source: the category and the channel focus when Categories was left. */
    private val remembered = HashMap<String, Pair<String, Int>>()

    /**
     * Loaded pages of the open list, most recently used last. [listGen] counts the lists opened: a
     * page read for an earlier one, even of the same category, is dropped when it lands.
     */
    private var listGen = 0
    private val pages = LinkedHashMap<Int, List<LiveChannel>>()
    private val loading = HashSet<Int>()
    private val pageJobs = mutableListOf<Job>()
    /** What the filter's field holds, typed but not yet applied with Done. */
    private var filterDraft: String? = null

    /**
     * [navGen] counts the times the viewer left a screen (BACK, Home, another source); [hideGen] the
     * times categories may have been hidden (F4). A read of a source's categories that meets either
     * on its way is not shown: after BACK it is dropped, after a hide it is read again.
     */
    private var navGen = 0
    private var hideGen = 0

    /**
     * Typing on the TV (M7, F1): while the filter's field is open its QR code lets a phone fill it.
     * What the phone sends is applied as Done would apply it.
     */
    var form: TvForm? = null
        set(value) {
            field = value
            value?.filled = { kind, values ->
                if (kind == FormKind.FILTER) {
                    if (_state.value.browse?.editingFilter == true) setFilter(values[FormField.FILTER].orEmpty()) else value.close()
                }
            }
        }
    /** The PIN is showing hidden categories, as far as Live TV has been told ([hiddenShown], [hiddenHid]). */
    private var revealOn = false
    /** The subscription's channel in the window when the PIN began to show them, by key, while nothing has been tuned since. */
    private var beforeReveal: String? = null

    private var repeats = 0
    private var repeatKey: RemoteKey? = null

    init {
        // What plays full screen is what plays: back on Home, the window carries on with it.
        player.options = ::playerOptions
        scope.launch {
            var shown: String? = null
            player.state.collect { p ->
                // Full screen over an open dialog (a number typed just before MENU) leaves nothing behind
                // it; so does another channel coming full screen. Options opened over full screen stay
                // while the same channel plays on (its picture coming, its banner going).
                if (p != null && p.channel.key != shown) editor.close()
                shown = p?.channel?.key
                if (p != null && p.channel != _state.value.playing) _state.update { it.copy(playing = p.channel) }
            }
        }
    }

    /** Reads My channels again (at start, and whenever the lineup changes). */
    fun refreshMine(): Job = scope.launch {
        val mine = data.mine()
        _state.update { s ->
            // A channel just added carries on as its lineup entry (its key changes from the item's).
            // One taken out of My channels stops: Home then shows the cards left, or Empty-mine.
            val playing = s.playing?.let { p -> mine.firstOrNull { it.key == p.key } ?: mine.firstOrNull { it.sameItem(p) } ?: p.takeIf { it.lineupId == null } }
                ?: startOn?.let { id -> mine.firstOrNull { it.lineupId == id } }
            val focusKey = s.mine.getOrNull(s.homeFocus)?.key
            val focus = when {
                s.onBrowseCard && s.mine.isNotEmpty() -> mine.size
                else -> mine.indexOfFirst { it.key == focusKey }.takeIf { it >= 0 } ?: s.homeFocus.coerceAtMost(mine.size)
            }
            s.copy(mine = mine, playing = playing, homeFocus = focus, heroFocus = s.heroFocus?.coerceAtMost(heroButtons(playing, mine).lastIndex)?.takeIf { it >= 0 })
        }
        player.mineChanged()
    }

    /**
     * Reads Sources and the open categories again in place: the page has shown or hidden categories
     * (F4), or the PIN has shown hidden ones for the session.
     */
    fun refreshCategories(): Job {
        hideGen++
        return scope.launch { refreshCategoriesNow() }
    }

    private suspend fun refreshCategoriesNow() {
        // A subscription's channel from a category just hidden stops: full screen, the window, its options.
        // Each read takes a moment: what closes is what it was about, not a channel tuned since, a
        // number being typed or the options opened on another channel.
        val p = player.state.value?.channel ?: _state.value.playing
        // The channel list over full screen is read again: what may show has changed (F4).
        player.miniList.reload()
        if (p != null && p.lineupId == null && !shown(p)) closeChannel(gone = { it.key == p.key })
        editor.state.value.options?.channel?.let { ch ->
            if (ch.lineupId == null && !shown(ch) && editor.state.value.options?.channel?.key == ch.key) editor.close()
        }
        when (_state.value.screen) {
            LiveScreen.SOURCES -> {
                val all = runCatching { data.sources() }.getOrNull() ?: return
                _state.update {
                    val next = it.copy(sources = all, sourceFocus = it.sourceFocus.coerceAtMost(all.lastIndex).coerceAtLeast(0))
                    next.copy(sourceRetry = it.sourceRetry && next.offlineBar != null)
                }
            }
            LiveScreen.CATEGORIES -> {
                val all = runCatching { data.sources() }.getOrNull()
                if (all != null) _state.update { s ->
                    val b = s.browse
                    val next = s.copy(sources = all, browse = b?.copy(source = all.firstOrNull { it.id == b.source.id && it.kind == b.source.kind } ?: b.source))
                    next.copy(categoryRetry = s.categoryRetry && next.categoriesBar != null)
                }
                afterEdit(focusKey = null)
            }
            LiveScreen.HOME, LiveScreen.ENDED -> Unit
        }
    }

    private suspend fun shown(ch: LiveChannel) = runCatching { data.shown(ch) }.getOrDefault(true)

    /**
     * The channels [gone] picks leave the screen: full screen, the options, and the window where
     * [window] picks them too. Nothing else is touched: not what is on another channel, nor a number
     * being typed, which is for My channels and tunes when its time is up.
     */
    private fun closeChannel(gone: (LiveChannel) -> Boolean, window: (LiveChannel) -> Boolean = gone) {
        if (player.state.value?.channel?.let(gone) == true) player.dismiss()
        if (editor.state.value.options?.channel?.let(gone) == true) editor.close()
        _state.update { if (it.playing?.let(window) == true) it.copy(playing = null, heroFocus = null) else it }
    }

    /**
     * The PIN shows hidden categories from now on (F4). Told by the Settings item as it shows them and
     * again as word of it gets round: the first telling counts. The PIN is typed in Settings, with
     * nothing full screen and no options up, so whatever is full screen or has its options up when
     * they hide came with the PIN. Only the window may hold a channel from before: it is noted here,
     * and forgotten the moment anything is tuned ([watch], [play]).
     */
    fun hiddenShown() {
        if (revealOn) return
        revealOn = true
        beforeReveal = _state.value.playing?.takeIf { it.lineupId == null }?.key
    }

    /**
     * Hidden categories have hidden again (ADR-036): Telly left the screen, the TV's screen turned
     * off, the page changed the PIN, or the household hid them. A subscription's channel tuned, or
     * whose options were opened, while the PIN showed them leaves the screen here and now, whatever
     * category it is in and with no read of the database: its name is not left on the banner, the
     * hero or the options while one answers.
     *
     * What stays: My channels as they are now (the household's own list), though one playing full
     * screen gives up the subscription's list it was chosen from under the PIN
     * ([PlaybackController.backToMine]); and the window's channel from before the PIN, if nothing has
     * been tuned since: [refreshCategories] reads about that one. Told again with nothing shown
     * since, as every time Telly leaves the screen, it does nothing.
     */
    fun hiddenHid() {
        if (!revealOn) return
        revealOn = false
        hideGen++
        val keep = beforeReveal
        beforeReveal = null
        closeChannel(gone = { !inMine(it) }, window = { !inMine(it) && it.key != keep })
        player.backToMine()
    }

    /**
     * One of My channels as they are now. An entry the page took out while it played is a
     * subscription's channel again, whatever id it still carries.
     */
    private fun inMine(ch: LiveChannel) = ch.lineupId != null && _state.value.mine.any { it.lineupId == ch.lineupId }

    /** The channel for the window as Full mode opens (Simple mode's last channel), by lineup id. */
    fun startOn(lineupId: String?) {
        startOn = lineupId
        if (lineupId == null) return
        val s = _state.value
        s.mine.firstOrNull { it.lineupId == lineupId }?.let { ch -> _state.value = s.copy(playing = ch) }
    }

    /**
     * Focus comes down from the tab row. Home lands on the playing channel; Sources and Categories,
     * left upwards for the tab row, take focus back where it was.
     */
    fun enter() {
        val s = _state.value
        if (s.screen != LiveScreen.HOME) { _state.value = s.copy(active = true); return }
        val i = s.mine.indexOfFirst { it.key == s.playing?.key }
        _state.value = s.copy(active = true, homeFocus = if (i >= 0) i else 0, heroFocus = null)
    }

    /** Focus goes up to the tab row; the screen stays as it is drawn. */
    private fun leave(): LiveResult {
        previewJob?.cancel()
        busy?.cancel()
        _state.update { it.copy(active = false) }
        return LiveResult(true, toTabs = true)
    }

    /** Full mode opens again: Home, nothing remembered but what plays. */
    fun reset() {
        navGen++
        previewJob?.cancel(); busy?.cancel(); dropList(); player.close(); editor.close(); closeFilterForm()
        remembered.clear(); lastSource = null; viaSources = false
        _state.update { LiveState(mine = it.mine, playing = it.playing) }
    }

    /** The filter's field is open on Categories: the system keyboard and the field have the keys. */
    val editingFilter: Boolean
        get() = _state.value.browse?.editingFilter == true && _state.value.screen == LiveScreen.CATEGORIES

    fun onKey(key: RemoteKey?, rtl: Boolean, repeat: Boolean = false): LiveResult {
        if (key == null) return NOT_HANDLED
        // While the filter's field is open the system keyboard and the field have every key, held or
        // not; only BACK, once the keyboard has gone, closes the field and keeps what was typed.
        _state.value.browse?.takeIf { it.editingFilter && _state.value.screen == LiveScreen.CATEGORIES }?.let { b ->
            if ((key == RemoteKey.BACK || key == RemoteKey.ESCAPE) && !repeat) { setFilter(filterDraft ?: b.filter); return HANDLED }
            return NOT_HANDLED
        }
        // Options and the reorder list take every key while open; a number closes the options and tunes.
        if (editor.isOpen && editor.onKey(key, repeat)) return HANDLED
        // Full screen has every key while it is up.
        if (player.state.value != null) {
            val r = player.onKey(key, repeat, rtl)
            r.closed?.let(::returnFrom)
            return LiveResult(r.handled)
        }
        // Number keys tune My channels from every Live TV screen (F3); OK tunes them at once, BACK drops them.
        key.digit?.let { if (!repeat) player.digit(it); return HANDLED }
        // MENU drops them and still does what it does there (ADR-036 M4: a number typed just before MENU is dropped).
        if (player.digits.value.isNotEmpty() && key == RemoteKey.MENU && !repeat) player.cancelDigits()
        if (player.digits.value.isNotEmpty() && (key == RemoteKey.OK || key == RemoteKey.BACK || key == RemoteKey.ESCAPE)) {
            if (!repeat) { if (key == RemoteKey.OK) player.confirmDigits() else player.cancelDigits() }
            return HANDLED
        }
        // Only arrows and paging keys act on a held key's repeats.
        if (repeat && key !in MOVES) return LiveResult(key in KEPT)
        val step = step(key, repeat)
        val s = _state.value
        val forward = if (rtl) RemoteKey.LEFT else RemoteKey.RIGHT
        val backward = if (rtl) RemoteKey.RIGHT else RemoteKey.LEFT
        val dir = when (key) { forward -> 1; backward -> -1; else -> 0 }
        return when (s.screen) {
            LiveScreen.HOME -> homeKey(key, dir, step, s)
            LiveScreen.SOURCES -> sourcesKey(key, dir, s)
            LiveScreen.CATEGORIES -> when {
                s.categoryRetry && s.categoriesBar != null -> categoriesRetryKey(key, dir, s)
                else -> s.browse?.let { browseKey(key, dir, step, it) } ?: NOT_HANDLED
            }
            LiveScreen.ENDED -> endedKey(key, dir, s)
        }
    }

    /** Holding an arrow moves 1, then 3, then 10 rows at a time. */
    private fun step(key: RemoteKey, repeat: Boolean): Int {
        if (!repeat || key != repeatKey) { repeatKey = key; repeats = 0; return 1 }
        repeats++
        return when {
            repeats < ACCEL_AFTER -> 1
            repeats < FAST_AFTER -> 3
            else -> 10
        }
    }

    // Home

    private fun homeKey(key: RemoteKey, dir: Int, step: Int, s: LiveState): LiveResult {
        s.heroFocus?.let { return heroKey(key, dir, it, s) }
        return rowKey(key, dir, step, s)
    }

    /** The hero's buttons: Watch plays the window's channel full screen, Add puts it in My channels. */
    private fun heroKey(key: RemoteKey, dir: Int, at: Int, s: LiveState): LiveResult {
        val buttons = s.heroButtons
        val ch = s.playing
        return when {
            dir != 0 -> { _state.value = s.copy(heroFocus = (at + dir).coerceIn(0, (buttons.size - 1).coerceAtLeast(0))); HANDLED }
            key == RemoteKey.DOWN -> { _state.value = s.copy(heroFocus = null); HANDLED }
            key == RemoteKey.UP || key == RemoteKey.BACK || key == RemoteKey.ESCAPE -> leave()
            key == RemoteKey.OK && ch != null -> {
                when (buttons.getOrNull(at)) {
                    ChannelOption.WATCH -> watch(ch)
                    ChannelOption.ADD -> editor.add(ch)
                    else -> Unit
                }
                HANDLED
            }
            key == RemoteKey.MENU && ch != null -> { openOptions(ch, inMine = true); HANDLED }
            else -> if (key in KEPT || key == RemoteKey.MENU) HANDLED else NOT_HANDLED
        }
    }

    private fun rowKey(key: RemoteKey, dir: Int, step: Int, s: LiveState): LiveResult = when {
        dir != 0 -> { focusHome((s.homeFocus + dir * step).coerceIn(0, s.mine.size)); HANDLED }
        // Up to the hero's buttons, for the card in focus; from there up again to the tab row.
        key == RemoteKey.UP -> {
            val card = s.mine.getOrNull(s.homeFocus)
            if (card == null && s.playing == null) leave() else {
                previewJob?.cancel()
                _state.value = s.copy(heroFocus = 0, playing = card ?: s.playing)
                HANDLED
            }
        }
        key == RemoteKey.MENU -> { s.mine.getOrNull(s.homeFocus)?.let { openOptions(it, inMine = true) }; HANDLED }
        key == RemoteKey.BACK || key == RemoteKey.ESCAPE -> leave()
        key == RemoteKey.OK -> {
            val ch = s.mine.getOrNull(s.homeFocus)
            if (ch != null) watch(ch) else openBrowse()
            HANDLED
        }
        key == RemoteKey.DOWN -> HANDLED
        else -> NOT_HANDLED
    }

    /**
     * "Open in guide" in Live TV's channel options (M6, Q7): set by the shell when Full mode has the
     * Guide. It gets the channel and the list it was chosen in.
     */
    var openInGuide: ((LiveChannel, Place) -> Unit)? = null

    /** State-expired's Subscriptions: the shell opens Settings on its Subscriptions section. */
    var openSubscriptions: () -> Unit = {}

    /**
     * Options over full screen (board Options, M7b Q2): the channel's My channels choices without
     * Watch, which it already does; Open in guide only for playback from Live TV (M6 Q7), which
     * leaves full screen for the Guide on that channel; and Channel list.
     */
    private fun playerOptions(p: Player): Boolean {
        val fromLive = p.origin == null && p.place.category.kind != CategoryKind.SEARCH
        val guide = openInGuide?.takeIf { fromLive }?.let { open ->
            { c: LiveChannel ->
                val now = player.state.value
                player.close()
                now?.let(::returnFrom)
                open(c, now?.place ?: p.place)
            }
        }
        // One of My channels whichever list it plays from (Search's, or added a moment ago from these
        // options): its entry as My channels hold it now, so Move and Remove, not Add.
        val mine = _state.value.mine
        val entry = p.channel.lineupId?.let { id -> mine.firstOrNull { it.lineupId == id } } ?: mine.firstOrNull { it.sameItem(p.channel) }
        return editor.open(entry ?: p.channel, inMine = entry != null, guide = guide, list = { player.openList() })
    }

    /** A channel's options; a number typed just before is dropped, so it cannot tune under them. */
    private fun openOptions(ch: LiveChannel, inMine: Boolean) {
        val guide = openInGuide?.let { open -> { c: LiveChannel -> open(c, placeOf(c)) } }
        if (editor.open(ch, inMine, guide = guide)) player.cancelDigits()
    }

    /** The list [ch] is chosen in: the open category of Categories, else My channels. */
    private fun placeOf(ch: LiveChannel): Place {
        val s = _state.value
        val b = s.browse
        return if (s.screen == LiveScreen.CATEGORIES && b != null && b.open != null) {
            Place(b.source, b.open!!, b.filter, b.channel, b.total)
        } else {
            Place.mine(s.mine.indexOfFirst { it.key == ch.key }.coerceAtLeast(0), s.mine.size)
        }
    }

    /**
     * After an edit: My channels read again, focus on [focusKey] when given (a channel moved), and an
     * open list read again in place, so an added channel's row becomes its lineup entry.
     */
    private suspend fun afterEdit(focusKey: String?) {
        refreshMine().join()
        val s = _state.value
        when (s.screen) {
            LiveScreen.HOME -> focusKey?.let { k ->
                val i = s.mine.indexOfFirst { it.key == k }
                if (i >= 0) _state.value = s.copy(homeFocus = i, heroFocus = null)
            }
            LiveScreen.CATEGORIES -> {
                val b0 = s.browse ?: return
                val hide = hideGen
                val read = runCatching { data.categories(b0.source) }.getOrNull()
                // A channel moved in My channels: its place in the list as shown, filter and all.
                val moved = if (focusKey != null && b0.open?.kind == CategoryKind.MINE) {
                    runCatching { data.channels(b0.source, b0.open!!, b0.filter, 0, MyChannelsEdit.MAX_NUMBER) }.getOrNull()
                        ?.items?.indexOfFirst { it.key == focusKey }?.takeIf { it >= 0 }
                } else null
                // Categories hidden while the reads were on their way: the read that follows the hide shows them.
                if (hideGen != hide) return
                // Keys pressed while the reads were on their way win: start again from the screen as it is now.
                val now = _state.value
                val b = now.browse?.takeIf { now.screen == LiveScreen.CATEGORIES && it.source.id == b0.source.id && it.source.kind == b0.source.kind } ?: return
                val cats = read ?: b.categories
                val kept = cats.indexOfFirst { it.id == b.open?.id && it.kind == b.open?.kind }
                val c = if (kept >= 0) kept else b.category.coerceAtMost(cats.lastIndex)
                val sameOpen = b.open?.id == b0.open?.id && b.open?.kind == b0.open?.kind
                val focus = when {
                    kept < 0 -> 0
                    moved != null && sameOpen -> moved
                    else -> b.channel
                }
                // The open category gone (hidden from the page): focus goes back to the categories.
                val column = if (kept >= 0) b.column else LiveColumn.CATEGORIES
                val cc = c.coerceAtLeast(0)
                putBrowse(
                    b.copy(
                        categories = cats, category = cc, column = column, filter = if (kept >= 0) b.filter else "",
                        editingFilter = b.editingFilter && kept >= 0, firstCategory = window(cc, b.firstCategory, cats.size, VISIBLE_CATEGORIES),
                    ),
                )
                // The filter being typed went with its category: so does its QR code's form.
                if (b.editingFilter && kept < 0) closeFilterForm()
                loadList(focus)
            }
            LiveScreen.SOURCES, LiveScreen.ENDED -> Unit
        }
    }

    private fun focusHome(i: Int) {
        val s = _state.value
        if (i == s.homeFocus) return
        _state.value = s.copy(homeFocus = i)
        previewJob?.cancel()
        val ch = s.mine.getOrNull(i) ?: return
        if (ch.key == s.playing?.key) return
        previewJob = scope.launch {
            delay(previewDelayMs)
            _state.update { if (it.screen == LiveScreen.HOME && it.mine.getOrNull(it.homeFocus)?.key == ch.key) it.copy(playing = ch) else it }
        }
    }

    /**
     * Plays [ch] full screen from another tab (Search, the Guide): [place] is the list up and down move
     * through, [origin] the tab BACK returns to. Live TV's screens stay as they were; BACK there is the
     * other tab's to handle.
     */
    fun play(ch: LiveChannel, place: Place, origin: PlayOrigin? = null) {
        previewJob?.cancel()
        beforeReveal = null
        _state.update { it.copy(playing = ch) }
        player.open(ch, place, origin)
    }

    private fun watch(ch: LiveChannel) {
        previewJob?.cancel()
        beforeReveal = null
        val s = _state.value
        val b = s.browse
        // Leaving Categories this way keeps its place too, as BACK does.
        if (s.screen == LiveScreen.CATEGORIES && b != null && b.open != null) remembered[b.source.id] = b.open!!.id to b.channel
        val place = placeOf(ch)
        dropList()
        _state.value = s.copy(active = true, playing = ch)
        player.open(ch, place)
    }

    /**
     * BACK from full screen lands on the channel's row, wherever up and down took it: its row in the
     * category it was chosen from, else (a Home card, a number typed) its card on Home.
     */
    private fun returnFrom(p: Player) {
        val s = _state.value
        val b = s.browse
        // The list it came from is still open under it (not so for a number typed, or a Home card).
        if (s.screen == LiveScreen.CATEGORIES && b != null && b.source.id == p.place.source.id && b.open?.id == p.place.category.id) {
            remembered[b.source.id] = p.place.category.id to p.place.index
            _state.value = s.copy(screen = LiveScreen.CATEGORIES, active = true, playing = p.channel)
            putBrowse(b.copy(column = LiveColumn.CHANNELS, filter = p.place.filter))
            loadList(focus = p.place.index)
            return
        }
        dropList()
        val i = s.mine.indexOfFirst { it.key == p.channel.key }
        _state.value = s.copy(
            screen = LiveScreen.HOME, active = true, playing = p.channel, browse = null, heroFocus = null,
            homeFocus = if (i >= 0) i else s.mine.size,
        )
    }

    /** The Browse card: Sources when there is a choice, else the one source's categories. */
    private fun openBrowse() {
        if (busy?.isActive == true) return
        previewJob?.cancel()
        busy = scope.launch {
            val all = runCatching { data.sources() }.getOrNull() ?: return@launch
            val others = all.filter { it.kind != SourceKind.MINE }
            if (others.size >= 2) {
                viaSources = true
                val i = all.indexOfFirst { it.id == lastSource }.takeIf { it >= 0 }
                    ?: all.indexOfFirst { it.kind == SourceKind.SUBSCRIPTION }.coerceAtLeast(0)
                _state.update { it.copy(screen = LiveScreen.SOURCES, sources = all, sourceFocus = i) }
            } else {
                viaSources = false
                _state.update { it.copy(sources = all) }
                val only = others.singleOrNull() ?: all.firstOrNull() ?: return@launch
                openSourceNow(only)
            }
        }
    }

    // Sources

    /**
     * Sources: arrows along the cards, OK opens one. Under a card that is offline the bar's Try again
     * is one DOWN away (board Sources-offline); UP or BACK from it returns to the card, which OK still
     * opens on the categories saved last time.
     */
    private fun sourcesKey(key: RemoteKey, dir: Int, s: LiveState): LiveResult {
        if (s.sourceRetry && s.offlineBar != null) return when {
            key == RemoteKey.OK -> { s.offlineBar?.let(::retry); HANDLED }
            key == RemoteKey.UP || key == RemoteKey.BACK || key == RemoteKey.ESCAPE -> { _state.value = s.copy(sourceRetry = false); HANDLED }
            dir != 0 -> { _state.value = s.copy(sourceRetry = false, sourceFocus = (s.sourceFocus + dir).coerceIn(0, s.sources.lastIndex)); HANDLED }
            else -> if (key == RemoteKey.DOWN) HANDLED else NOT_HANDLED
        }
        return when {
            dir != 0 -> { _state.value = s.copy(sourceRetry = false, sourceFocus = (s.sourceFocus + dir).coerceIn(0, s.sources.lastIndex)); HANDLED }
            key == RemoteKey.OK -> { s.sources.getOrNull(s.sourceFocus)?.let(::openSource); HANDLED }
            key == RemoteKey.BACK || key == RemoteKey.ESCAPE -> { busy?.cancel(); backHome(); HANDLED }
            key == RemoteKey.UP -> leave()
            key == RemoteKey.DOWN -> { if (s.offlineBar != null) _state.value = s.copy(sourceRetry = true); HANDLED }
            else -> NOT_HANDLED
        }
    }

    /**
     * State-expired: Try again and Subscriptions, start to end. BACK returns to the card it was opened
     * from (Sources, or Home's Browse card); UP goes to the tab row.
     */
    private fun endedKey(key: RemoteKey, dir: Int, s: LiveState): LiveResult {
        val source = s.ended ?: return NOT_HANDLED
        return when {
            dir != 0 -> {
                val all = EndedButton.entries
                _state.value = s.copy(endedFocus = all[(s.endedFocus.ordinal + dir).coerceIn(0, all.lastIndex)])
                HANDLED
            }
            key == RemoteKey.OK -> {
                when (s.endedFocus) {
                    EndedButton.TRY_AGAIN -> retry(source)
                    EndedButton.SUBSCRIPTIONS -> openSubscriptions()
                }
                HANDLED
            }
            key == RemoteKey.BACK || key == RemoteKey.ESCAPE -> { leaveEnded(source); HANDLED }
            key == RemoteKey.UP -> leave()
            key == RemoteKey.DOWN -> HANDLED
            else -> NOT_HANDLED
        }
    }

    private fun leaveEnded(source: LiveSource) {
        navGen++
        if (viaSources) {
            _state.update { st ->
                st.copy(screen = LiveScreen.SOURCES, ended = null, sourceRetry = false, sourceFocus = st.sources.indexOfFirst { it.id == source.id }.coerceAtLeast(0))
            }
        } else {
            _state.update { it.copy(ended = null) }
            backHome()
        }
    }

    /**
     * Try again (boards Sources-offline, State-expired): refreshes [source] and, once that is done,
     * reads the sources again. A second press while it runs does nothing. On State-expired a
     * subscription that has come back opens on its categories.
     */
    private fun retry(source: LiveSource) {
        if (source.id in _state.value.retrying) return
        _state.update { it.copy(retrying = it.retrying + source.id) }
        scope.launch {
            try {
                runCatching { data.retry(source) }
            } finally {
                _state.update { it.copy(retrying = it.retrying - source.id) }
            }
            statusChanged().join()
        }
    }

    /**
     * A subscription's refresh has finished, here or elsewhere (the page, the daily update): the cards
     * and the open screen say what is so now. The offline bar goes when its card is no longer
     * offline, and focus with it back to the card; State-expired gives way to the categories of a
     * subscription that has come back.
     */
    fun statusChanged(): Job = scope.launch {
        val s0 = _state.value
        if (s0.screen == LiveScreen.HOME) return@launch
        val all = runCatching { data.sources() }.getOrNull() ?: return@launch
        val s = _state.value
        when (s.screen) {
            LiveScreen.SOURCES -> _state.update { st ->
                val focus = st.sourceFocus.coerceAtMost(all.lastIndex).coerceAtLeast(0)
                val next = st.copy(sources = all, sourceFocus = focus)
                next.copy(sourceRetry = st.sourceRetry && next.offlineBar != null)
            }
            LiveScreen.ENDED -> {
                val now = all.firstOrNull { it.id == s.ended?.id && it.kind == SourceKind.SUBSCRIPTION }
                _state.update { it.copy(sources = all) }
                when {
                    now == null -> s.ended?.let(::leaveEnded)
                    now.ended -> _state.update { if (it.screen == LiveScreen.ENDED) it.copy(ended = now) else it }
                    _state.value.screen == LiveScreen.ENDED -> openSourceNow(now)
                }
            }
            LiveScreen.CATEGORIES -> {
                val b = s.browse ?: return@launch
                val now = all.firstOrNull { it.id == b.source.id && it.kind == b.source.kind } ?: b.source
                if (now.ended) return@launch endCategories(now, all)
                _state.update { st ->
                    val next = st.copy(sources = all, browse = st.browse?.copy(source = now))
                    // The bar gone, focus is back on the categories.
                    next.copy(categoryRetry = st.categoryRetry && next.categoriesBar != null)
                }
            }
            LiveScreen.HOME -> Unit
        }
    }

    /** The provider has ended the subscription whose categories are open: State-expired at once. */
    private fun endCategories(source: LiveSource, all: List<LiveSource>) {
        val st = _state.value
        val b = st.browse?.takeIf { st.screen == LiveScreen.CATEGORIES && it.source.id == source.id } ?: return
        b.open?.let { remembered[source.id] = it.id to b.channel }
        dropList()
        closeFilterForm()
        lastSource = source.id
        _state.update {
            it.copy(
                screen = LiveScreen.ENDED, sources = all, ended = source, endedFocus = EndedButton.TRY_AGAIN, browse = null,
                categoryRetry = false, sourceRetry = false, endedViaSources = viaSources,
            )
        }
    }

    private fun backHome() {
        navGen++
        _state.update { it.copy(screen = LiveScreen.HOME, homeFocus = it.mine.size, browse = null) }
    }

    private fun openSource(source: LiveSource) {
        if (busy?.isActive == true) return
        navGen++
        busy = scope.launch { openSourceNow(source) }
    }

    private suspend fun openSourceNow(source: LiveSource) {
        val nav = navGen
        if (source.ended) {
            lastSource = source.id
            _state.update {
                it.copy(screen = LiveScreen.ENDED, ended = source, endedFocus = EndedButton.TRY_AGAIN, browse = null, sourceRetry = false, endedViaSources = viaSources)
            }
            return
        }
        var cats: List<LiveCategory>
        while (true) {
            val hide = hideGen
            cats = runCatching { data.categories(source) }.getOrNull() ?: return
            // BACK, or another source, while it was read: what it read is no longer wanted.
            if (navGen != nav) return
            // Categories hidden while it was read: read them again, so none just hidden shows (F4).
            if (hideGen == hide) break
        }
        lastSource = source.id
        val (catId, channel) = remembered[source.id] ?: (null to 0)
        val c = cats.indexOfFirst { it.id == catId && catId != null }.coerceAtLeast(0)
        val b = Browse(source, cats, category = c, firstCategory = window(c, 0, cats.size, VISIBLE_CATEGORIES))
        _state.update { it.copy(screen = LiveScreen.CATEGORIES, browse = b, ended = null, sourceRetry = false, categoryRetry = false) }
        loadList(focus = channel)
    }

    // Categories and channels

    /** The offline bar's Try again under the categories: OK runs it; UP or BACK returns to the categories. */
    private fun categoriesRetryKey(key: RemoteKey, dir: Int, s: LiveState): LiveResult = when {
        key == RemoteKey.OK -> { s.categoriesBar?.let(::retry); HANDLED }
        key == RemoteKey.UP || key == RemoteKey.BACK || key == RemoteKey.ESCAPE -> { _state.value = s.copy(categoryRetry = false); HANDLED }
        dir != 0 || key == RemoteKey.DOWN -> HANDLED
        else -> NOT_HANDLED
    }

    private fun browseKey(key: RemoteKey, dir: Int, step: Int, b: Browse): LiveResult {
        val page = key in PAGE_DOWN_KEYS || key in PAGE_UP_KEYS
        val down = if (key == RemoteKey.DOWN || key in PAGE_DOWN_KEYS) 1 else if (key == RemoteKey.UP || key in PAGE_UP_KEYS) -1 else 0
        return when (b.column) {
            LiveColumn.FILTER -> when {
                key == RemoteKey.OK -> { editFilter(); HANDLED }
                key == RemoteKey.UP -> leave()
                key == RemoteKey.DOWN -> { putBrowse(b.copy(column = if (b.total > 0 || b.empty) LiveColumn.CHANNELS else LiveColumn.CATEGORIES)); HANDLED }
                dir < 0 -> { putBrowse(b.copy(column = LiveColumn.CATEGORIES)); HANDLED }
                key == RemoteKey.BACK || key == RemoteKey.ESCAPE -> browseBack(b)
                else -> if (dir != 0 || page) HANDLED else NOT_HANDLED
            }
            LiveColumn.CATEGORIES -> when {
                down != 0 -> {
                    val amount = if (page) VISIBLE_CATEGORIES else step
                    if (down < 0 && b.category == 0 && !page) return leave()
                    // Past the last category: the offline bar's Try again, when there is one.
                    if (down > 0 && !page && b.category == b.categories.lastIndex) {
                        if (_state.value.categoriesBar != null) _state.update { it.copy(categoryRetry = true) }
                        return HANDLED
                    }
                    chooseCategory((b.category + down * amount).coerceIn(0, b.categories.lastIndex.coerceAtLeast(0)))
                    HANDLED
                }
                dir > 0 || key == RemoteKey.OK -> { if (b.total > 0 || b.empty) putBrowse(b.copy(column = LiveColumn.CHANNELS)); HANDLED }
                key == RemoteKey.BACK || key == RemoteKey.ESCAPE -> browseBack(b)
                dir < 0 -> HANDLED
                else -> NOT_HANDLED
            }
            // State-empty: its one button, Back to categories; BACK and the arrow back go there too. Up
            // and down move along the categories, as from the list, so a held arrow passes through.
            LiveColumn.CHANNELS -> if (b.empty) when {
                key == RemoteKey.OK || key == RemoteKey.BACK || key == RemoteKey.ESCAPE || dir < 0 -> {
                    putBrowse(b.copy(column = LiveColumn.CATEGORIES)); HANDLED
                }
                down != 0 -> {
                    val back = b.copy(column = LiveColumn.CATEGORIES)
                    putBrowse(back)
                    browseKey(key, dir, step, back)
                }
                dir > 0 || key == RemoteKey.MENU -> HANDLED
                else -> NOT_HANDLED
            } else when {
                down != 0 -> {
                    val amount = if (page) VISIBLE_CHANNELS else step
                    if (down < 0 && b.channel == 0 && !page) { putBrowse(b.copy(column = LiveColumn.FILTER)); return HANDLED }
                    focusChannel((b.channel + down * amount).coerceIn(0, (b.total - 1).coerceAtLeast(0)))
                    HANDLED
                }
                dir < 0 -> { putBrowse(b.copy(column = LiveColumn.CATEGORIES)); HANDLED }
                key == RemoteKey.OK -> { b.rows.getOrNull(b.channel - b.firstChannel)?.let(::watch); HANDLED }
                key == RemoteKey.MENU -> {
                    b.rows.getOrNull(b.channel - b.firstChannel)?.let { openOptions(it, inMine = b.open?.kind != CategoryKind.GROUP) }
                    HANDLED
                }
                key == RemoteKey.BACK || key == RemoteKey.ESCAPE -> browseBack(b)
                dir > 0 -> HANDLED
                else -> NOT_HANDLED
            }
        }
    }

    /** BACK clears a filter first; then Categories goes back to Sources, or to Home's Browse card. */
    private fun browseBack(b: Browse): LiveResult {
        if (b.filter.isNotEmpty()) { setFilter(""); return HANDLED }
        navGen++
        b.open?.let { remembered[b.source.id] = it.id to b.channel }
        dropList()
        if (viaSources) {
            _state.update { s ->
                s.copy(screen = LiveScreen.SOURCES, browse = null, sourceFocus = s.sources.indexOfFirst { it.id == b.source.id }.coerceAtLeast(0))
            }
        } else {
            backHome()
        }
        return HANDLED
    }

    private fun putBrowse(b: Browse) = _state.update { it.copy(browse = b) }

    private fun chooseCategory(i: Int) {
        val b = _state.value.browse ?: return
        if (i == b.category) return
        putBrowse(b.copy(category = i, firstCategory = window(i, b.firstCategory, b.categories.size, VISIBLE_CATEGORIES), filter = ""))
        loadList(focus = 0)
    }

    /** The filter typed with the system keyboard, applied to the open category; "" clears it. */
    fun setFilter(text: String) {
        val b = _state.value.browse ?: return
        val f = text.trim()
        filterDraft = null
        closeFilterForm()
        putBrowse(b.copy(filter = f, editingFilter = false, column = if (b.editingFilter) LiveColumn.FILTER else b.column))
        if (f != b.filter) loadList(focus = 0)
    }

    /** Forgets the open list's pages; reads still on their way are dropped when they land. */
    private fun dropList() {
        listGen++
        listJob?.cancel()
        pageJobs.forEach { it.cancel() }; pageJobs.clear()
        pages.clear(); loading.clear()
    }

    /**
     * Starts over the open category's list (another category, another filter), focus on [focus]. With
     * the category's size known, focus moves there at once, so keys pressed before the first page
     * lands are not undone by it.
     */
    private fun loadList(focus: Int) {
        val b = _state.value.browse ?: return
        val cat = b.open
        dropList()
        val known = if (b.filter.isEmpty()) cat?.count ?: 0 else 0
        val f = focus.coerceIn(0, (known - 1).coerceAtLeast(0))
        putBrowse(b.copy(total = known, channel = f, firstChannel = window(f, 0, known, VISIBLE_CHANNELS), rows = emptyList(), listed = false, empty = false))
        if (cat == null) return
        val gen = listGen
        loading += focus / PAGE
        listJob = scope.launch {
            val first = runCatching { data.channels(b.source, cat, b.filter, focus / PAGE * PAGE, PAGE) }.getOrNull()
            if (gen != listGen) return@launch
            loading -= focus / PAGE
            val cur = _state.value.browse ?: return@launch
            if (first == null) {
                // Not read: the rows stay empty and the next move asks again.
                putBrowse(cur.copy(rows = List((cur.total - cur.firstChannel).coerceIn(0, VISIBLE_CHANNELS)) { null }))
                return@launch
            }
            pages[first.offset / PAGE] = first.items
            // Empty only when the provider's category itself holds nothing: not a filter that matched nothing.
            val empty = first.total == 0 && b.filter.isEmpty() && cat.kind == CategoryKind.GROUP
            val keepColumn = cur.column != LiveColumn.CHANNELS || first.total > 0 || empty
            val column = when {
                // State-empty for the category in focus: focus lands on its one button, Back to categories.
                empty && cur.column == LiveColumn.CATEGORIES && !_state.value.categoryRetry -> LiveColumn.CHANNELS
                keepColumn -> cur.column
                else -> LiveColumn.CATEGORIES
            }
            putBrowse(cur.copy(total = first.total, listed = true, empty = empty, column = column))
            showChannels(if (known > 0) cur.channel else focus)
            if (empty) {
                val next = runCatching { data.nextUpdate() }.getOrNull()
                if (gen == listGen) _state.value.browse?.let { putBrowse(it.copy(nextUpdate = next)) }
            }
        }
    }

    private fun focusChannel(i: Int) = showChannels(i)

    /** Moves channel focus to [i], keeps it on screen, and loads the pages the screen needs. */
    private fun showChannels(at: Int) {
        val b = _state.value.browse ?: return
        val i = at.coerceIn(0, (b.total - 1).coerceAtLeast(0))
        val first = window(i, b.firstChannel, b.total, VISIBLE_CHANNELS)
        val last = (first + VISIBLE_CHANNELS).coerceAtMost(b.total)
        putBrowse(b.copy(channel = i, firstChannel = first, rows = (first until last).map(::cached)))
        val wanted = buildSet {
            for (r in first until last) add(r / PAGE)
            // The next page early, so a held arrow rarely meets a row still loading.
            if (last < b.total && (last + PREFETCH) / PAGE != (last - 1) / PAGE) add((last + PREFETCH).coerceAtMost(b.total - 1) / PAGE)
        }
        wanted.filter { it !in pages && it !in loading }.forEach(::loadPage)
    }

    private fun cached(i: Int): LiveChannel? = pages[i / PAGE]?.let { p ->
        // Touch: most recently used last, so the oldest page is the one dropped.
        pages.remove(i / PAGE); pages[i / PAGE] = p
        p.getOrNull(i % PAGE)
    }

    private fun loadPage(page: Int) {
        val b = _state.value.browse ?: return
        val cat = b.open ?: return
        val gen = listGen
        loading += page
        pageJobs.removeAll { !it.isActive }
        pageJobs += scope.launch {
            val got = runCatching { data.channels(b.source, cat, b.filter, page * PAGE, PAGE) }.getOrNull()
            if (gen != listGen) return@launch
            loading -= page
            if (got == null) return@launch
            pages[page] = got.items
            while (pages.size > KEPT_PAGES) pages.remove(pages.keys.first())
            val cur = _state.value.browse ?: return@launch
            if (got.total != cur.total) putBrowse(cur.copy(total = got.total))
            showChannels(cur.channel.coerceIn(0, (got.total - 1).coerceAtLeast(0)))
        }
    }

    // Touch and accessibility actions (ADR-035).

    fun chooseHome(i: Int) {
        val s = _state.value
        _state.value = s.copy(active = true, screen = LiveScreen.HOME, homeFocus = i.coerceIn(0, s.mine.size))
        s.mine.getOrNull(i)?.let(::watch) ?: openBrowse()
    }

    /** The hero's button [i] (Watch, Add) for the channel in the window. */
    fun chooseHero(i: Int) {
        val s = _state.value
        val ch = s.playing ?: return
        _state.value = s.copy(active = true, screen = LiveScreen.HOME, heroFocus = i)
        when (heroButtons(ch, s.mine).getOrNull(i)) {
            ChannelOption.WATCH -> watch(ch)
            ChannelOption.ADD -> editor.add(ch)
            else -> Unit
        }
    }

    fun chooseSource(i: Int) { _state.value.sources.getOrNull(i)?.let(::openSource) }

    /** A touch on the offline bar's Try again, under the card in focus. */
    fun chooseRetry() {
        val s = _state.value
        s.categoriesBar?.let { source ->
            _state.value = s.copy(active = true, categoryRetry = true)
            return retry(source)
        }
        val source = s.offlineBar ?: return
        _state.value = s.copy(active = true, sourceRetry = true)
        retry(source)
    }

    /** A touch on State-expired's Try again or Subscriptions. */
    fun chooseEnded(button: EndedButton) {
        val s = _state.value
        val source = s.ended?.takeIf { s.screen == LiveScreen.ENDED } ?: return
        _state.value = s.copy(active = true, endedFocus = button)
        when (button) {
            EndedButton.TRY_AGAIN -> retry(source)
            EndedButton.SUBSCRIPTIONS -> openSubscriptions()
        }
    }

    /** A touch on State-empty's Back to categories. */
    fun chooseEmptyBack() {
        val b = _state.value.browse?.takeIf { it.empty } ?: return
        _state.update { it.copy(active = true) }
        putBrowse(b.copy(column = LiveColumn.CATEGORIES))
    }

    fun chooseCategoryAt(i: Int) {
        val b = _state.value.browse ?: return
        if (i in b.categories.indices) { putBrowse(b.copy(column = LiveColumn.CATEGORIES)); chooseCategory(i) }
    }

    fun chooseChannel(i: Int) {
        val b = _state.value.browse ?: return
        val ch = b.rows.getOrNull(i - b.firstChannel) ?: return
        putBrowse(b.copy(column = LiveColumn.CHANNELS, channel = i))
        watch(ch)
    }

    fun editFilter() {
        val b = _state.value.browse ?: return
        filterDraft = b.filter
        putBrowse(b.copy(column = LiveColumn.FILTER, editingFilter = true))
        form?.open(FormKind.FILTER, mapOf(FormField.FILTER to b.filter))
    }

    private fun closeFilterForm() { form?.takeIf { it.state.value?.kind == FormKind.FILTER }?.close() }

    /** What the filter's field holds as it is typed, applied by BACK as Done would apply it. */
    fun typeFilter(text: String) { if (_state.value.browse?.editingFilter == true) filterDraft = text }

    companion object {
        const val PAGE = 50
        const val KEPT_PAGES = 4
        const val PREFETCH = 10
        const val VISIBLE_CHANNELS = 6
        const val VISIBLE_CATEGORIES = 7
        const val PREVIEW_DELAY_MS = 700L
        const val ACCEL_AFTER = 8
        const val FAST_AFTER = 24
        private val PAGE_DOWN_KEYS = setOf(RemoteKey.CHANNEL_DOWN, RemoteKey.PAGE_DOWN)
        private val PAGE_UP_KEYS = setOf(RemoteKey.CHANNEL_UP, RemoteKey.PAGE_UP)
        private val MOVES = setOf(RemoteKey.UP, RemoteKey.DOWN, RemoteKey.LEFT, RemoteKey.RIGHT) + PAGE_DOWN_KEYS + PAGE_UP_KEYS
        /** Keys Live TV takes, so their repeats are swallowed rather than passed on. */
        private val KEPT = setOf(RemoteKey.OK, RemoteKey.BACK, RemoteKey.ESCAPE, RemoteKey.MENU)
        private val HANDLED = LiveResult(true)
        private val NOT_HANDLED = LiveResult(false)

        /** The first row to draw so [focus] shows, moving the window as little as possible. */
        fun window(focus: Int, first: Int, total: Int, visible: Int): Int {
            if (total <= visible) return 0
            val f = when {
                focus < first -> focus
                focus >= first + visible -> focus - visible + 1
                else -> first
            }
            return f.coerceIn(0, total - visible)
        }
    }
}

/** The same subscription channel: a lineup entry and the catalog item it was added from. */
internal fun LiveChannel.sameItem(other: LiveChannel): Boolean =
    providerId != null && itemId != null && providerId == other.providerId && itemId == other.itemId
