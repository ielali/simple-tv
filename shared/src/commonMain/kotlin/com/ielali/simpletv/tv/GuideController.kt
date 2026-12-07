package com.ielali.simpletv.tv

import com.ielali.simpletv.data.Programme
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
}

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
) {
    val focusedRow: GuideRow? get() = rows.getOrNull(row - first)
    val cell: Int? get() = focusedRow?.cells?.let { GuideGrid.cellAt(it, time) }
    val focusedCell: GuideCell? get() = focusedRow?.cells?.let { it.getOrNull(GuideGrid.cellAt(it, time)) }
    /** The focused cell's programme is on now: OK watches it; on a later one OK watches the channel all the same (Q3). */
    val onNow: Boolean get() = focusedCell?.let { it.programme != null && it.start <= now && now < it.stop } == true
}

/** [toTabs]: focus leaves the Guide for the tab row (UP at the top, BACK). */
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
    }

    /** Focus leaves the Guide's content (to the tab row, full screen); the grid stays drawn and on time. */
    fun leave() {
        _state.value = _state.value.copy(active = false)
    }

    /** Another tab is chosen: the Guide is not drawn and stops keeping time until [open] or [enter]. */
    fun hide() {
        ticker?.cancel()
        leave()
    }

    /** Full mode opens again: the Guide starts over on My channels next time. */
    fun reset() {
        ticker?.cancel()
        drop()
        _state.value = GuideState()
    }

    /** The guide changed (a source swapped in, a match edited): the rows' programmes are read again. */
    fun guideChanged() {
        if (_state.value.category == null) return
        val shown = HashMap(stale).apply { putAll(cells) }
        dropCells()
        stale += shown
        showRows(_state.value.row)
    }

    /** My channels changed (an edit, the page): rows are read again where focus is. */
    fun refresh() {
        val s = _state.value
        if (s.category == null) return
        openList(s.row)
    }

    fun onKey(key: RemoteKey?, rtl: Boolean, repeat: Boolean = false): GuideResult {
        if (key == null) return NOT_HANDLED
        if (live.editor.isOpen && live.editor.onKey(key, repeat)) return HANDLED
        if (repeat && key !in MOVES) return GuideResult(key in KEPT)
        val s = _state.value
        val step = step(key, repeat)
        val forward = if (rtl) RemoteKey.LEFT else RemoteKey.RIGHT
        val backward = if (rtl) RemoteKey.RIGHT else RemoteKey.LEFT
        return when (key) {
            RemoteKey.UP -> if (s.row == 0) { leave(); GuideResult(true, toTabs = true) } else { focusRow(s.row - step); HANDLED }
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

    /** The focused row's options (MENU, or a long OK); whether they opened. Watch plays from the Guide. */
    fun openOptions(): Boolean {
        val s = _state.value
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
        val index = s.rows.getOrNull(s.row - s.first)?.takeIf { it.channel.key == ch.key }?.let { s.row }
            ?: (s.rows.indexOfFirst { it?.channel?.key == ch.key }.takeIf { it >= 0 }?.plus(s.first)) ?: s.row
        leave()
        live.play(ch, Place(source, category, "", index, s.total), origin = PlayOrigin.GUIDE)
    }

    // Reading

    /** Forgets everything read; reads on their way are dropped when they land. */
    private fun drop() {
        gen++
        jobs.forEach { it.cancel() }; jobs.clear()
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
            // The row asked for, unless the viewer has moved since it was asked.
            showRows(listFocus ?: _state.value.row)
            listFocus = null
        }
        showRows(focus)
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
        private val PAGE_DOWN_KEYS = setOf(RemoteKey.CHANNEL_DOWN, RemoteKey.PAGE_DOWN)
        private val PAGE_UP_KEYS = setOf(RemoteKey.CHANNEL_UP, RemoteKey.PAGE_UP)
        private val MOVES = setOf(RemoteKey.UP, RemoteKey.DOWN, RemoteKey.LEFT, RemoteKey.RIGHT) + PAGE_DOWN_KEYS + PAGE_UP_KEYS
        private val KEPT = setOf(RemoteKey.OK, RemoteKey.BACK, RemoteKey.ESCAPE, RemoteKey.MENU)
        private val HANDLED = GuideResult(true)
        private val NOT_HANDLED = GuideResult(false)
    }
}
