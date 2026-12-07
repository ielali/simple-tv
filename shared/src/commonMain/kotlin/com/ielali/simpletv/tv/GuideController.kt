package com.ielali.simpletv.tv

import com.ielali.simpletv.data.Programme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone

/** What the Guide reads besides its rows (LiveData): which guide channels each row reads, and their programmes. */
interface GuideData {
    /** For each row (by [LiveChannel.key]) the guide channel keys it reads, first with programmes wins. */
    suspend fun keys(rows: List<LiveChannel>): Map<String, List<String>>

    /** Programmes of [keys] overlapping [from] to [to], each in start order. */
    suspend fun programmes(keys: Collection<String>, from: Long, to: Long): Map<String, List<Programme>>

    /** How far ahead the guide reaches (a day after the last read that worked). */
    fun keptUntil(): Long

    /**
     * Whether a guide [source]'s channels read is kept for My channels only (ADR-038: too big to keep
     * whole), so its channels outside My channels may find no listings in it.
     */
    fun limited(source: LiveSource): Boolean = false

    /**
     * Fetches the provider's short guide for [channel], a subscription's channel the XMLTV guides
     * leave empty (M6 slice 5); whether it found programmes, which [keys] then name.
     */
    suspend fun shortGuide(channel: LiveChannel): Boolean = false
}

/** A list the Guide can show (Q2): My channels, or one of a subscription's live categories. */
data class GuideCategory(val source: LiveSource, val category: LiveCategory)

/** The category switcher's list, open over the Guide, focus on [focus]. */
data class GuideSwitcher(val items: List<GuideCategory>, val focus: Int)

/** One row of the Guide: its channel and, once read, its cells over the window. */
data class GuideRow(val channel: LiveChannel, val cells: List<GuideCell>? = null)

/**
 * The Guide (board Guide). [rows] are the rows drawn, from [first]; null while their page is read.
 * [row] is the focused row (of [total]) and [time] the focused time: the focused cell is the one
 * covering it. [from] starts the window; [paged] once the viewer has moved it.
 */
data class GuideState(
    val active: Boolean = false,
    val source: LiveSource? = null,
    val category: LiveCategory? = null,
    val total: Int = 0,
    val row: Int = 0,
    val first: Int = 0,
    val rows: List<GuideRow?> = emptyList(),
    val from: Long = 0,
    val time: Long = 0,
    val now: Long = 0,
    val paged: Boolean = false,
    /** Focus on the category pill at the start of the time row (Q2). */
    val pill: Boolean = false,
    /** The category list, open from the pill. */
    val switcher: GuideSwitcher? = null,
    /** A subscription's category over a guide kept for My channels only: the screen notes rows may be empty. */
    val limited: Boolean = false,
    /**
     * What may be shown changed and the category is being checked (F4): its name, rows and programmes
     * are not drawn until it is known to be still shown.
     */
    val checking: Boolean = false,
) {
    val focusedRow: GuideRow? get() = rows.getOrNull(row - first)
    val cell: Int? get() = focusedRow?.cells?.let { GuideGrid.cellAt(it, time) }
    val focusedCell: GuideCell? get() = focusedRow?.cells?.let { it.getOrNull(GuideGrid.cellAt(it, time)) }
    /** The focused cell's programme is on now: OK watches it; on a later one OK watches the channel all the same (Q3). */
    val onNow: Boolean get() = focusedCell?.let { it.programme != null && it.start <= now && now < it.stop } == true
}

/** [toTabs]: focus leaves the Guide for the tab row (UP from the pill, BACK). */
data class GuideResult(val handled: Boolean, val toTabs: Boolean = false)

/**
 * The Guide (M6 slice 2, plan Q1–Q8). Pure: the screen draws [state] and the shell hands it the keys
 * while focus is in the Guide's content.
 *
 * - It opens on My channels, on the channel playing, on the programme airing now.
 * - Up and down move a row and keep the focused time; across moves a programme, taking its visible
 *   start as the time; past the window's end it moves an hour later, back to where it started at the
 *   most (GuideGrid). Held arrows speed up as in Live TV; channel up/down move a screenful.
 * - The window moves on by itself on the half hour while the viewer has not paged it.
 * - OK plays the row's channel full screen from the Guide (any programme: Q3); up and down there move
 *   through the Guide's list, BACK returns here on the channel then playing ([returnTo]).
 * - MENU (or a long OK, ADR-039) opens the channel's options, whose Watch plays from the Guide.
 * - BACK and UP from the top row go to the tab row. Number keys are the shell's: they go to Live TV (Q8).
 *
 * Rows come [PAGE] at a time from [data] and [KEPT_PAGES] pages are kept, as in Live TV; programmes
 * are read for the rows on screen and [LOOKAHEAD] each side, for the window shown only.
 */
class GuideController(
    private val scope: CoroutineScope,
    private val live: LiveController,
    private val data: LiveData,
    private val guide: GuideData,
    private val clock: () -> Long,
    private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
) {
    private val _state = MutableStateFlow(GuideState())
    val state: StateFlow<GuideState> = _state.asStateFlow()

    /** Counts the lists opened and windows shown: a read for an earlier one is dropped when it lands. */
    private var gen = 0
    private val pages = LinkedHashMap<Int, List<LiveChannel>>()
    private val loadingPages = HashSet<Int>()
    /** Cells of the rows read for the window shown, by channel key. */
    private val cells = HashMap<String, List<GuideCell>>()
    /** Cells of the guide before it changed: drawn until the new ones are read, so nothing blanks. */
    private val stale = HashMap<String, List<GuideCell>>()
    private val loadingCells = HashSet<String>()
    private val jobs = mutableListOf<Job>()
    private var ticker: Job? = null
    /** After paging back the focused time is the end of the window left; set it to its cell's start once read. */
    private var reanchor = false
    /** After paging on: the programme focus was on, passed over to the next once the new cells are read. */
    private var skip: Programme? = null
    /** A list just opened focuses this row once its first page lands, unless the viewer has moved since. */
    private var listFocus: Int? = null
    /** Whether a page of the open list has been read: until then entering, moving and the clock ask again. */
    private var listRead = false

    private var repeats = 0
    private var repeatKey: RemoteKey? = null
    /** Counts the category lists asked for: one answering after it was closed is dropped. */
    private var switcherGen = 0
    /** A channel to focus once its list is read ("Open in guide" from a filtered list). */
    private var want: String? = null
    /**
     * Counts the checks of what may be shown (a category still shown, a channel still playable): one
     * answering after the Guide has moved on is dropped. Kept apart from [jobs], which a refresh
     * cancels, so a check always answers.
     */
    private var checkGen = 0
    /** Asks the provider's short guide for the rows on screen once focus rests (slice 5). */
    private var shortJob: Job? = null
    /** Where focus rested ([GuideState.row], [GuideState.first] and [gen]) for [shortJob]: a move starts it over. */
    private var shortAnchor: Triple<Int, Int, Int>? = null
    /** Rows asked for while focus has rested there: each is asked once per rest. */
    private val shortTried = HashSet<String>()
    /** Counts the plays asked for: a subscription's channel checked (F4) plays only if nothing has happened since. */
    private var playGen = 0

    /** Focus comes into the Guide: the first time (or after [reset]) on My channels, on the channel playing now. */
    fun enter() = show(active = true)

    /**
     * The Guide's tab is chosen, focus still on the tab row: the grid is drawn already, as [enter]
     * will find it, so the tab never shows an empty Guide.
     */
    fun open() = show(active = _state.value.active)

    private fun show(active: Boolean) {
        val s = _state.value
        if (s.category == null) {
            val now = clock()
            val playing = live.state.value.playing
            val mine = live.state.value.mine
            val row = mine.indexOfFirst { it.key == playing?.key || (it.lineupId != null && it.lineupId == playing?.lineupId) }.coerceAtLeast(0)
            val place = Place.mine(row, mine.size)
            _state.value = GuideState(
                active = active, source = place.source, category = place.category, total = mine.size, row = row,
                from = GuideGrid.liveStart(now, zone()), time = now, now = now,
            )
            openList(row)
        } else {
            _state.value = s.copy(active = active)
            if (!listRead && !loadingAny()) openList(s.row)
            if (!s.paged) rollOver()
        }
        tick()
        restShort()
    }

    /** Focus leaves the Guide's content (to the tab row, full screen); the grid stays drawn and on time. */
    fun leave() {
        switcherGen++
        playGen++
        // Focus no longer rests on the grid: no short guide is asked (Q5).
        shortJob?.cancel(); shortAnchor = null
        _state.value = _state.value.copy(active = false, pill = false, switcher = null)
    }

    /** Another tab is chosen: the Guide is not drawn and stops keeping time until [open] or [enter]. */
    fun hide() {
        ticker?.cancel()
        shortJob?.cancel(); shortAnchor = null
        leave()
    }

    /** Full mode opens again: the Guide starts over on My channels next time. */
    fun reset() {
        ticker?.cancel()
        switcherGen++
        checkGen++
        playGen++
        want = null
        drop()
        _state.value = GuideState()
    }

    /** The guide changed (a source swapped in, a match edited): the rows' programmes are read again. */
    fun guideChanged() {
        val s = _state.value
        val source = s.source ?: return
        val category = s.category ?: return
        // A guide swapped in may have been kept whole, or no longer.
        _state.value = s.copy(limited = limitedFor(source, category))
        if (s.checking) return
        val shown = HashMap(stale).apply { putAll(cells) }
        dropCells()
        stale += shown
        showRows(_state.value.row)
    }

    /** My channels changed (an edit, the page): rows are read again where focus is. */
    fun refresh() {
        val s = _state.value
        if (s.category == null || s.checking) return
        openList(s.row)
    }

    fun onKey(key: RemoteKey?, rtl: Boolean, repeat: Boolean = false): GuideResult {
        if (key == null) return NOT_HANDLED
        if (live.editor.isOpen && live.editor.onKey(key, repeat)) return HANDLED
        if (repeat && key !in MOVES) return GuideResult(key in KEPT)
        val s = _state.value
        val step = step(key, repeat)
        s.switcher?.let { return switcherKey(key, it, step, repeat) }
        if (s.pill) return pillKey(key, repeat)
        val forward = if (rtl) RemoteKey.LEFT else RemoteKey.RIGHT
        val backward = if (rtl) RemoteKey.RIGHT else RemoteKey.LEFT
        return when (key) {
            RemoteKey.UP -> if (s.row == 0) { if (!repeat) { _state.value = s.copy(pill = true); restShort() }; HANDLED } else { focusRow(s.row - step); HANDLED }
            RemoteKey.DOWN -> { focusRow(s.row + step); HANDLED }
            in PAGE_UP_KEYS -> { focusRow(s.row - VISIBLE_ROWS); HANDLED }
            in PAGE_DOWN_KEYS -> { focusRow(s.row + VISIBLE_ROWS); HANDLED }
            forward -> { across(step); HANDLED }
            backward -> { across(-step); HANDLED }
            RemoteKey.OK -> { if (!repeat) s.focusedRow?.channel?.let(::play); HANDLED }
            RemoteKey.MENU -> { if (!repeat) openOptions(); HANDLED }
            RemoteKey.BACK, RemoteKey.ESCAPE -> { if (!repeat) leave(); GuideResult(true, toTabs = !repeat) }
            else -> NOT_HANDLED
        }
    }

    /** The category pill (Q2): OK opens the list, DOWN returns to the grid, UP and BACK go to the tab row. */
    private fun pillKey(key: RemoteKey, repeat: Boolean): GuideResult = when (key) {
        RemoteKey.DOWN -> { _state.value = _state.value.copy(pill = false); restShort(); HANDLED }
        RemoteKey.OK -> { if (!repeat) openSwitcher(); HANDLED }
        RemoteKey.UP, RemoteKey.BACK, RemoteKey.ESCAPE -> { if (!repeat) leave(); GuideResult(true, toTabs = !repeat) }
        RemoteKey.LEFT, RemoteKey.RIGHT, RemoteKey.MENU -> HANDLED
        else -> NOT_HANDLED
    }

    /** The category list: up and down move, OK shows the category, BACK closes it (focus stays on the pill). */
    private fun switcherKey(key: RemoteKey, sw: GuideSwitcher, step: Int, repeat: Boolean): GuideResult {
        when (key) {
            RemoteKey.UP, RemoteKey.DOWN -> {
                val to = (sw.focus + if (key == RemoteKey.DOWN) step else -step).coerceIn(0, sw.items.lastIndex)
                _state.value = _state.value.copy(switcher = sw.copy(focus = to))
            }
            in PAGE_UP_KEYS, in PAGE_DOWN_KEYS -> {
                val by = if (key in PAGE_DOWN_KEYS) SWITCHER_ROWS else -SWITCHER_ROWS
                _state.value = _state.value.copy(switcher = sw.copy(focus = (sw.focus + by).coerceIn(0, sw.items.lastIndex)))
            }
            RemoteKey.OK -> if (!repeat) choose(sw.items[sw.focus])
            RemoteKey.BACK, RemoteKey.ESCAPE -> if (!repeat) { switcherGen++; _state.value = _state.value.copy(switcher = null) }
            RemoteKey.LEFT, RemoteKey.RIGHT, RemoteKey.MENU -> Unit
            else -> return NOT_HANDLED
        }
        return HANDLED
    }

    /** Reads the lists the Guide can show and opens them, focus on the one shown. */
    private fun openSwitcher() {
        val g = ++switcherGen
        jobs += scope.launch {
            val items = runCatching { categories() }.getOrNull() ?: return@launch
            val s = _state.value
            if (g != switcherGen || !s.pill || items.isEmpty()) return@launch
            val at = items.indexOfFirst { it.source.id == s.source?.id && it.category.id == s.category?.id }.coerceAtLeast(0)
            _state.value = s.copy(switcher = GuideSwitcher(items, at))
        }
    }

    /** My channels, then each subscription's live categories in its order; hidden ones and YouTube are left out (F4, Q2). */
    private suspend fun categories(): List<GuideCategory> = data.sources().flatMap { src ->
        when (src.kind) {
            SourceKind.MINE -> data.categories(src).filter { it.kind == CategoryKind.MINE }.take(1).map { GuideCategory(src, it) }
            SourceKind.SUBSCRIPTION -> data.categories(src).filter { it.kind == CategoryKind.GROUP }.map { GuideCategory(src, it) }
            SourceKind.YOUTUBE -> emptyList()
        }
    }

    /** Shows [c] from its first row, on what is on now (Q2). */
    private fun choose(c: GuideCategory) {
        switcherGen++
        val s = _state.value
        if (c.source.id == s.source?.id && c.category.id == s.category?.id) {
            _state.value = s.copy(switcher = null, pill = false)
            return
        }
        start(c.source, c.category, 0, c.category.count, active = s.active)
    }

    /** The Guide on [category] of [source] from scratch, focus on row [row]. */
    private fun start(source: LiveSource, category: LiveCategory, row: Int, total: Int, active: Boolean) {
        drop()
        playGen++
        want = null
        val now = clock()
        _state.value = GuideState(
            active = active, source = source, category = category, total = total, row = row,
            from = GuideGrid.liveStart(now, zone()), time = now, now = now,
            limited = limitedFor(source, category),
        )
        openList(row)
        tick()
    }

    /**
     * "Open in guide" from Live TV's options (Q7): the Guide on the list [place] names, focused on [ch]'s
     * programme now. A filtered list opens the whole category, where the channel is looked for; YouTube
     * (no guide of its own) opens My channels.
     */
    fun openAt(place: Place, ch: LiveChannel) {
        val g = ++checkGen
        val mine = {
            val list = live.state.value.mine
            val row = list.indexOfFirst { it.key == ch.key || (it.lineupId != null && it.lineupId == ch.lineupId) }.coerceAtLeast(0)
            val p = Place.mine(row, list.size)
            start(p.source, p.category, row, list.size, active = true)
        }
        if (place.category.kind != CategoryKind.GROUP) { mine(); return }
        // Options opened just before the category hid (F4): its name is never drawn, My channels open instead.
        _state.value = _state.value.copy(active = true, switcher = null, pill = false)
        scope.launch {
            val shown = shownNow(place.source, place.category)
            if (g != checkGen) return@launch
            if (!shown) { mine(); return@launch }
            val whole = place.filter.isEmpty()
            start(place.source, place.category, if (whole) place.index else 0, if (whole) place.total else place.category.count, active = true)
            // Read when the first page lands: the channel may have moved since Live TV's list was read.
            want = ch.key
        }
    }

    /**
     * What may be shown has changed (F4): the page hid or showed a category, the PIN's reveal began or
     * ended, or a catalog refresh moved channels. The category list closes. My channels carry on (the
     * household's own list, ADR-036 M4 Q6). A subscription's category gives up at once every name and
     * programme read under the old rules, and every read on its way; then it is read again, or, now
     * hidden, the Guide goes back to My channels.
     */
    fun visibilityChanged() {
        val s = _state.value
        val source = s.source ?: return
        val category = s.category ?: return
        switcherGen++
        _state.value = s.copy(switcher = null)
        if (category.kind != CategoryKind.GROUP) return
        drop()
        playGen++
        _state.value = _state.value.copy(rows = s.rows.map { null }, checking = true)
        val g = ++checkGen
        scope.launch {
            val shown = shownNow(source, category)
            if (g != checkGen) return@launch
            val now = _state.value
            if (shown) {
                _state.value = now.copy(checking = false)
                openList(now.row)
            } else {
                val mine = live.state.value.mine
                val p = Place.mine(0, mine.size)
                start(p.source, p.category, 0, mine.size, active = now.active)
                _state.value = _state.value.copy(pill = now.pill)
            }
        }
    }

    /** Whether [category] of [source] is a category the TV shows now (F4); false when that cannot be read. */
    private suspend fun shownNow(source: LiveSource, category: LiveCategory): Boolean =
        runCatching { data.categories(source).any { it.kind == CategoryKind.GROUP && it.id == category.id } }.getOrDefault(false)

    private fun limitedFor(source: LiveSource, category: LiveCategory) =
        category.kind == CategoryKind.GROUP && guide.limited(source)

    /** The focused row's options (MENU, or a long OK); whether they opened. Watch plays from the Guide. */
    fun openOptions(): Boolean {
        val s = _state.value
        if (s.pill || s.switcher != null || s.checking) return false
        val ch = s.focusedRow?.channel ?: return false
        return live.editor.open(ch, inMine = s.category?.kind == CategoryKind.MINE, watch = ::play)
    }

    /**
     * Full screen from the Guide closed ([p]): focus on the channel then playing, on what is on now,
     * the window back where it starts by itself.
     */
    fun returnTo(p: Player) {
        val s = _state.value
        val now = clock()
        val sameList = s.source?.id == p.place.source.id && s.category?.id == p.place.category.id
        // Where the channel is now (My channels may have changed meanwhile), else where it was.
        val row = if (!sameList) s.row else indexOf(p.channel) ?: p.place.index
        val from = GuideGrid.liveStart(now, zone())
        if (from != s.from) dropCells()
        _state.value = s.copy(active = true, row = row, time = now, now = now, from = from, paged = false)
        showRows(row)
        tick()
    }

    // Touch and accessibility actions (ADR-035).

    /** A tap, or TalkBack's activate, on [cell] of row [row]: focus it and watch its channel. */
    fun chooseCell(row: Int, cell: Int) {
        val s = _state.value
        val r = s.rows.getOrNull(row - s.first) ?: return
        val c = r.cells?.getOrNull(cell)
        _state.value = s.copy(active = true, row = row, time = c?.let { GuideGrid.anchor(it, s.from) } ?: s.time)
        play(r.channel)
    }

    /** A swipe across the timeline: the window an hour later or earlier. */
    fun pageTime(later: Boolean) = page(if (later) 1 else -1)

    /** A tap, or TalkBack's activate, on the category pill: the category list opens. */
    fun tapPill() {
        val s = _state.value
        if (s.category == null || s.checking) return
        _state.value = s.copy(active = true, pill = true)
        openSwitcher()
    }

    /** A tap on row [i] of the category list: that category is shown. */
    fun chooseCategoryAt(i: Int) {
        val sw = _state.value.switcher ?: return
        sw.items.getOrNull(i)?.let(::choose)
    }

    /** The category list closed by a tap outside it, or TalkBack's dismiss. */
    fun closeSwitcher() {
        if (_state.value.switcher == null) return
        switcherGen++
        _state.value = _state.value.copy(switcher = null)
    }

    // Moving

    private fun step(key: RemoteKey, repeat: Boolean): Int {
        if (!repeat || key != repeatKey) { repeatKey = key; repeats = 0; return 1 }
        repeats++
        return when {
            repeats < LiveController.ACCEL_AFTER -> 1
            repeats < LiveController.FAST_AFTER -> 3
            else -> 10
        }
    }

    private fun focusRow(to: Int) {
        val s = _state.value
        listFocus = null
        // Nothing to move through yet: a list never read is asked again, focus where it was.
        if (s.total == 0) { if (!listRead && !loadingAny()) openList(s.row); return }
        reanchor = false; skip = null
        showRows(to.coerceIn(0, s.total - 1))
    }

    /** [by] programmes across (positive later), paging the window once past its ends. */
    private fun across(by: Int) {
        val dir = if (by > 0) 1 else -1
        val s = _state.value
        // Not read yet: half-hour steps, so quick presses on a slow TV do not skip hours.
        val list = s.focusedRow?.cells ?: (0 until (GuideGrid.LENGTH / GuideGrid.SLOT).toInt()).map {
            GuideCell(s.from + it * GuideGrid.SLOT, s.from + (it + 1) * GuideGrid.SLOT, null)
        }
        val i = GuideGrid.cellAt(list, s.time)
        val to = (i + by).coerceIn(0, list.lastIndex)
        if (to != i) {
            reanchor = false; skip = null
            _state.value = s.copy(time = GuideGrid.anchor(list[to], s.from))
            return
        }
        // Past the window's end: the window's old end, and the programme there is passed over if it is
        // the one left (shown once its cells are read). Past its start: what precedes the first.
        if (dir > 0) {
            val last = list.last()
            page(dir, last.stop)
            skip = last.programme
        } else {
            page(dir, list.first().let { it.programme?.start?.takeIf { start -> start < it.start } ?: (it.start - 1) })
        }
    }

    /** The window an hour later or earlier; focus on the time [at] (default: the window's near edge). */
    private fun page(dir: Int, at: Long? = null) {
        val s = _state.value
        val now = clock()
        val tz = zone()
        val from = if (dir > 0) GuideGrid.later(s.from, now, tz, guide.keptUntil()) else GuideGrid.earlier(s.from, now, tz)
        if (from == s.from) return
        val end = GuideGrid.end(from)
        val time = (at ?: if (dir > 0) GuideGrid.end(s.from) else s.from - 1).coerceIn(from, end - 1)
        reanchor = dir < 0
        skip = null
        dropCells()
        _state.value = s.copy(from = from, time = time, now = now, paged = from != GuideGrid.liveStart(now, tz))
        showRows(s.row)
    }

    /** Each minute: the now line moves, and on the half hour the window too, unless paged. */
    private fun tick() {
        ticker?.cancel()
        ticker = scope.launch {
            while (true) {
                delay(TICK_MS - clock().mod(TICK_MS))
                rollOver()
            }
        }
    }

    private fun rollOver() {
        val s = _state.value
        if (s.category == null) return
        if (!listRead && !loadingAny()) openList(s.row)
        val now = clock()
        val live = GuideGrid.liveStart(now, zone())
        if (!s.paged && live != s.from) {
            dropCells()
            // A focused time the window has moved past comes along with it.
            _state.value = s.copy(from = live, now = now, time = maxOf(s.time, live))
            showRows(s.row)
        } else {
            _state.value = s.copy(now = now)
            // Programmes whose read failed (or a new guide's, while the old one shows) are asked for again.
            if (s.rows.any { it != null && it.channel.key !in cells && it.channel.key !in loadingCells }) showRows(s.row)
        }
    }

    private fun play(ch: LiveChannel) {
        val s = _state.value
        val source = s.source ?: return
        val category = s.category ?: return
        if (s.checking) return
        val index = s.rows.getOrNull(s.row - s.first)?.takeIf { it.channel.key == ch.key }?.let { s.row }
            ?: (s.rows.indexOfFirst { it?.channel?.key == ch.key }.takeIf { it >= 0 }?.plus(s.first)) ?: s.row
        val place = Place(source, category, "", index, s.total)
        // My channels' entries always play (plan Q6). A subscription's channel is checked first: Watch
        // in options opened just before its category hid must not play it (F4).
        if (ch.lineupId != null) { leave(); live.play(ch, place, origin = PlayOrigin.GUIDE); return }
        val g = ++playGen
        scope.launch {
            val shown = runCatching { data.shown(ch) }.getOrDefault(false)
            if (g != playGen || !shown) return@launch
            leave()
            live.play(ch, place, origin = PlayOrigin.GUIDE)
        }
    }

    // Reading

    /** Forgets everything read; reads on their way are dropped when they land. */
    private fun drop() {
        gen++
        jobs.forEach { it.cancel() }; jobs.clear()
        shortJob?.cancel(); shortAnchor = null
        shortTried.clear()
        pages.clear(); loadingPages.clear()
        cells.clear(); loadingCells.clear(); stale.clear()
        listRead = false
    }

    /** The window moved: the cells read go, the rows stay. */
    private fun dropCells() {
        gen++
        jobs.forEach { it.cancel() }; jobs.clear()
        loadingPages.clear()
        cells.clear(); loadingCells.clear(); stale.clear()
    }

    /** Starts the list over (opened, or My channels changed), focus on [focus]. */
    private fun openList(focus: Int) {
        if (_state.value.checking) return
        drop()
        listFocus = focus
        val s = _state.value
        val source = s.source ?: return
        val category = s.category ?: return
        val g = gen
        loadingPages += focus.coerceAtLeast(0) / PAGE
        jobs += scope.launch {
            val got = runCatching { data.channels(source, category, "", focus.coerceAtLeast(0) / PAGE * PAGE, PAGE) }.getOrNull()
            if (g != gen) return@launch
            loadingPages -= focus.coerceAtLeast(0) / PAGE
            if (got == null) return@launch
            pages[got.offset / PAGE] = got.items
            listRead = true
            _state.value = _state.value.copy(total = got.total)
            // "Open in guide": the channel's row when this page has it, else it is looked for.
            want?.let { key ->
                want = null
                val at = got.items.indexOfFirst { it.key == key }
                if (at >= 0) { if (listFocus != null) listFocus = got.offset + at } else if (listFocus != null) locate(key, got.offset / PAGE, listFocus!!)
            }
            // The row asked for, unless the viewer has moved since it was asked.
            showRows(listFocus ?: _state.value.row)
            listFocus = null
        }
        showRows(focus)
    }

    /**
     * Looks for [key] page by page through the whole category, skipping [read], and focuses it if the
     * viewer is still on row [from], where the Guide opened.
     */
    private fun locate(key: String, read: Int, from: Int) {
        val s = _state.value
        val source = s.source ?: return
        val category = s.category ?: return
        val g = gen
        jobs += scope.launch {
            var p = 0
            while (p * PAGE < _state.value.total) {
                if (p != read) {
                    val got = runCatching { data.channels(source, category, "", p * PAGE, PAGE) }.getOrNull() ?: return@launch
                    if (g != gen) return@launch
                    val at = got.items.indexOfFirst { it.key == key }
                    if (at >= 0) {
                        pages[p] = got.items
                        while (pages.size > KEPT_PAGES) pages.remove(pages.keys.first())
                        if (_state.value.row == from) showRows(p * PAGE + at)
                        return@launch
                    }
                }
                p++
            }
        }
    }

    /** Focus on row [at]; the rows on screen drawn from what is read, and what is missing asked for. */
    private fun showRows(at: Int) {
        val s = _state.value
        val i = at.coerceIn(0, (s.total - 1).coerceAtLeast(0))
        val first = LiveController.window(i, s.first, s.total, VISIBLE_ROWS)
        val last = (first + VISIBLE_ROWS).coerceAtMost(s.total)
        val rows = (first until last).map { r -> channelAt(r)?.let { GuideRow(it, cells[it.key] ?: stale[it.key]) } }
        var time = s.time
        if (reanchor) rows.getOrNull(i - first)?.cells?.let { c ->
            time = GuideGrid.anchor(c[GuideGrid.cellAt(c, time)], s.from)
            reanchor = false
        }
        skip?.let { left -> rows.getOrNull(i - first)?.cells?.let { c ->
            val at = GuideGrid.cellAt(c, time)
            if (c[at].programme == left && at < c.lastIndex) time = GuideGrid.anchor(c[at + 1], s.from)
            skip = null
        } }
        _state.value = s.copy(row = i, first = first, rows = rows, time = time)
        val wanted = buildSet { for (r in first until last) add(r / PAGE) }
        wanted.filter { it !in pages && it !in loadingPages }.forEach(::loadPage)
        prune(first, last)
        loadCells(first, last)
        restShort()
    }

    /**
     * Once focus has rested on a row of the grid for [SHORT_REST_MS], asks the provider's short guide,
     * one row at a time, for each subscription's channel on screen the XMLTV guides left empty (Q5).
     * Any move, another list or window, or focus leaving the grid drops the wait and whatever answers
     * after it. A row whose answer failed is asked again at a later rest (the service backs off).
     */
    private fun restShort() {
        val s0 = _state.value
        if (!s0.active || s0.pill || s0.switcher != null || s0.checking) { shortJob?.cancel(); shortAnchor = null; return }
        val anchor = Triple(s0.row, s0.first, gen)
        if (anchor == shortAnchor && shortJob?.isActive == true) return
        if (anchor != shortAnchor) { shortJob?.cancel(); shortAnchor = anchor; shortTried.clear() }
        shortJob = scope.launch {
            delay(SHORT_REST_MS)
            while (true) {
                if (!resting(anchor)) return@launch
                val ch = _state.value.rows.firstOrNull { it != null && wantsShort(it) }?.channel ?: return@launch
                shortTried += ch.key
                val found = try { guide.shortGuide(ch) } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
                if (!resting(anchor)) return@launch
                if (found) {
                    // Read again with the short guide among its keys.
                    cells.remove(ch.key); stale.remove(ch.key)
                    showRows(_state.value.row)
                }
            }
        }
    }

    /** Focus still rests where [anchor] says, in the grid. */
    private fun resting(anchor: Triple<Int, Int, Int>): Boolean {
        val s = _state.value
        return anchor == shortAnchor && Triple(s.row, s.first, gen) == anchor && s.active && !s.pill && s.switcher == null && !s.checking
    }
    /** A subscription's own channel whose programmes are read and empty, not yet asked for. */
    private fun wantsShort(r: GuideRow): Boolean {
        val ch = r.channel
        return ch.lineupId == null && ch.providerId != null && ch.itemId != null && !ch.youtube && !ch.queue &&
            ch.key !in shortTried && ch.key in cells && r.cells?.all { it.programme == null } == true
    }

    /** Keeps only the cells of rows near the screen: a long list visited row by row holds no more. */
    private fun prune(first: Int, last: Int) {
        if (cells.size <= KEPT_CELLS) return
        val near = ((first - 2 * LOOKAHEAD).coerceAtLeast(0) until (last + 2 * LOOKAHEAD)).mapNotNull { r ->
            pages[r / PAGE]?.getOrNull(r % PAGE)?.key
        }.toSet()
        cells.keys.retainAll(near)
        stale.keys.retainAll(near)
    }

    private fun indexOf(ch: LiveChannel): Int? =
        pages.entries.firstNotNullOfOrNull { (page, list) -> list.indexOfFirst { it.key == ch.key }.takeIf { it >= 0 }?.plus(page * PAGE) }

    private fun loadingAny() = loadingPages.isNotEmpty()

    private fun channelAt(i: Int): LiveChannel? = pages[i / PAGE]?.let { p ->
        pages.remove(i / PAGE); pages[i / PAGE] = p
        p.getOrNull(i % PAGE)
    }

    private fun loadPage(page: Int) {
        val s = _state.value
        if (s.checking) return
        val source = s.source ?: return
        val category = s.category ?: return
        val g = gen
        loadingPages += page
        jobs.removeAll { !it.isActive }
        jobs += scope.launch {
            val got = runCatching { data.channels(source, category, "", page * PAGE, PAGE) }.getOrNull()
            if (g != gen) return@launch
            loadingPages -= page
            if (got == null) return@launch
            pages[page] = got.items
            listRead = true
            while (pages.size > KEPT_PAGES) pages.remove(pages.keys.first())
            val cur = _state.value
            if (got.total != cur.total) _state.value = cur.copy(total = got.total)
            showRows(cur.row)
        }
    }

    /** Reads the programmes of the rows on screen and [LOOKAHEAD] each side that have none yet. */
    private fun loadCells(first: Int, last: Int) {
        val s = _state.value
        val around = ((first - LOOKAHEAD).coerceAtLeast(0) until (last + LOOKAHEAD).coerceAtMost(s.total))
        val missing = around.mapNotNull { r -> pages[r / PAGE]?.getOrNull(r % PAGE) }
            .filter { it.key !in cells && it.key !in loadingCells }
        if (missing.isEmpty()) return
        val from = s.from
        val to = GuideGrid.end(from)
        val g = gen
        loadingCells += missing.map { it.key }
        jobs.removeAll { !it.isActive }
        jobs += scope.launch {
            val read = runCatching {
                val keys = guide.keys(missing)
                val programmes = guide.programmes(keys.values.flatten().toSet(), from, to)
                missing.associate { ch ->
                    val list = keys[ch.key].orEmpty().firstNotNullOfOrNull { k -> programmes[k]?.takeIf { it.isNotEmpty() } }.orEmpty()
                    ch.key to GuideGrid.cells(list, from)
                }
            }.getOrNull()
            if (g != gen) return@launch
            loadingCells -= missing.map { it.key }.toSet()
            if (read == null) return@launch
            cells += read
            stale -= read.keys
            showRows(_state.value.row)
        }
    }

    companion object {
        const val PAGE = 50
        const val KEPT_PAGES = 4
        /** Rows the board draws (Guide: five channels of 52 dp). */
        const val VISIBLE_ROWS = 5
        /** Rows read ahead each side of the screen, so a moved focus rarely meets a row still empty. */
        const val LOOKAHEAD = 5
        /** Cells kept before those far from the screen are let go. */
        const val KEPT_CELLS = 4 * LOOKAHEAD + VISIBLE_ROWS
        const val TICK_MS = 60_000L
        /** How long the rows on screen rest before their short guides are asked for. */
        const val SHORT_REST_MS = 700L
        /** Rows the category list draws, and pages by. */
        const val SWITCHER_ROWS = 6
        private val PAGE_DOWN_KEYS = setOf(RemoteKey.CHANNEL_DOWN, RemoteKey.PAGE_DOWN)
        private val PAGE_UP_KEYS = setOf(RemoteKey.CHANNEL_UP, RemoteKey.PAGE_UP)
        private val MOVES = setOf(RemoteKey.UP, RemoteKey.DOWN, RemoteKey.LEFT, RemoteKey.RIGHT) + PAGE_DOWN_KEYS + PAGE_UP_KEYS
        private val KEPT = setOf(RemoteKey.OK, RemoteKey.BACK, RemoteKey.ESCAPE, RemoteKey.MENU)
        private val HANDLED = GuideResult(true)
        private val NOT_HANDLED = GuideResult(false)
    }
}
