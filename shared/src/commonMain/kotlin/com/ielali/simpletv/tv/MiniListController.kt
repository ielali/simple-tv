package com.ielali.simpletv.tv

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Board Mini-list: the list a full-screen channel plays from, over the video on the start side.
 * [place]: that list (a category and its filter, My channels, the Guide's list or Search's live
 * results); [rows]: the [MiniListController.VISIBLE] rows from [first], null while one is read;
 * [focus]: the focused row's place in the whole list, [total] its length; [playing]: the channel
 * playing, by key; [checking]: the list is being checked against what may show (F4), so the view
 * draws neither its title nor its rows until it is (a category hidden meanwhile closes it); keys
 * still move the focus meanwhile, and OK, with no row read, does nothing.
 */
data class MiniList(
    val place: Place,
    val rows: List<LiveChannel?>,
    val first: Int,
    val focus: Int,
    val total: Int,
    val playing: String?,
    val checking: Boolean = false,
)

/** What a key did to the list: [chosen] is the channel OK picked and its place in the list. */
data class MiniListResult(val handled: Boolean, val chosen: Pair<LiveChannel, Place>? = null)

/**
 * The channel list over full screen (M7b slice 3, board Mini-list). Pure: up and down move through
 * the list, wrapping as full screen's up and down do; channel and page up/down move a screenful; OK
 * picks; BACK, or the arrow toward the end side, closes. Rows are read [PAGE] at a time around the
 * focus, from the same [LiveData] as Live TV, so a hidden category is never in them (F4). [reload]
 * drops every row and every page still on its way (hiding changed what may show, or My channels
 * changed), reads the list again and keeps the focus on the channel it was on. A subscription's
 * category is checked before its list shows, on opening and on every reload: one hidden, or left
 * with no channels, closes the list, so its name never stays up.
 */
class MiniListController(
    private val scope: CoroutineScope,
    private val data: LiveData,
    private val mine: () -> List<LiveChannel>,
) {
    private val _state = MutableStateFlow<MiniList?>(null)
    val state: StateFlow<MiniList?> = _state.asStateFlow()

    val isOpen: Boolean get() = _state.value != null

    /** Lists opened or read again: a page read for an earlier one is dropped when it lands. */
    private var gen = 0
    private val pages = HashMap<Int, List<LiveChannel>>()
    private val loading = HashSet<Int>()
    private val jobs = mutableListOf<Job>()

    /** Opens [place]'s list with focus on the channel playing, [playing]. */
    fun open(place: Place, playing: LiveChannel) {
        drop()
        val total = place.total.coerceAtLeast(1)
        val focus = place.index.coerceIn(0, total - 1)
        val group = place.category.kind == CategoryKind.GROUP
        _state.value = MiniList(place, emptyList(), LiveController.window(focus, 0, total, VISIBLE), focus, total, playing.key, checking = group)
        if (group) check(playing.key) else fill()
    }

    fun close() {
        drop()
        _state.value = null
    }

    /**
     * What may show has changed (F4), or My channels have: every row and page on its way goes, and the
     * list is checked and read again, its focus kept on the channel it was on.
     */
    fun reload() {
        val l = _state.value ?: return
        val focused = row(l.focus)?.key
        drop()
        _state.value = l.copy(rows = List(l.rows.size) { null }, checking = true)
        check(focused)
    }

    /** A key while the list is open: it takes every key but a number, which the player tunes. */
    fun onKey(key: RemoteKey, repeat: Boolean, rtl: Boolean): MiniListResult {
        val l = _state.value ?: return MiniListResult(false)
        val endSide = if (rtl) RemoteKey.LEFT else RemoteKey.RIGHT
        // Held, up and down speed up as in Categories (1, then 3, then 10 rows) and stop at the ends.
        val n = step(key, repeat)
        when (key) {
            RemoteKey.UP -> move(l, l.focus - n, wrap = !repeat)
            RemoteKey.DOWN -> move(l, l.focus + n, wrap = !repeat)
            RemoteKey.CHANNEL_UP, RemoteKey.PAGE_UP -> move(l, l.focus - VISIBLE, wrap = false)
            RemoteKey.CHANNEL_DOWN, RemoteKey.PAGE_DOWN -> move(l, l.focus + VISIBLE, wrap = false)
            RemoteKey.OK -> if (!repeat) return choose(l, l.focus)
            RemoteKey.BACK, RemoteKey.ESCAPE, endSide -> if (!repeat) close()
            else -> Unit
        }
        return MiniListResult(true)
    }

    /** A tap or TalkBack's activate on the row [i] of the whole list. */
    fun tap(i: Int): MiniListResult {
        val l = _state.value ?: return MiniListResult(false)
        return choose(l, i)
    }

    private var repeats = 0
    private var repeatKey: RemoteKey? = null

    /** Holding an arrow moves 1, then 3, then 10 rows at a time, as Live TV's lists do. */
    private fun step(key: RemoteKey, repeat: Boolean): Int {
        if (!repeat || key != repeatKey) { repeatKey = key; repeats = 0; return 1 }
        repeats++
        return when {
            repeats < LiveController.ACCEL_AFTER -> 1
            repeats < LiveController.FAST_AFTER -> 3
            else -> 10
        }
    }

    private fun choose(l: MiniList, i: Int): MiniListResult {
        val ch = row(i) ?: return MiniListResult(true)
        close()
        return MiniListResult(true, ch to l.place.copy(index = i, total = l.total))
    }

    private fun move(l: MiniList, to: Int, wrap: Boolean) {
        val i = if (wrap) to.mod(l.total) else to.coerceIn(0, l.total - 1)
        if (i == l.focus) return
        _state.value = l.copy(focus = i, first = LiveController.window(i, l.first, l.total, VISIBLE))
        fill()
    }

    private fun row(i: Int): LiveChannel? = pages[i / PAGE]?.getOrNull(i % PAGE)

    /** The rows on screen from what is read; the pages they need are asked for. */
    private fun fill() {
        val l = _state.value ?: return
        if (l.checking) return
        val last = (l.first + VISIBLE - 1).coerceAtMost(l.total - 1)
        (l.first / PAGE..last / PAGE).forEach(::load)
        _state.value = l.copy(rows = (l.first..last).map(::row))
    }

    /**
     * Checks the list may show and reads it around its focus, then shows it on [focused] (by key) where
     * it still is, else on the row now in its place. A subscription's category gone from its
     * categories (hidden, F4), or a list now empty, closes it.
     */
    private fun check(focused: String?) {
        val l = _state.value ?: return
        val place = l.place
        val g = gen
        jobs += scope.launch {
            val allowed = place.category.kind != CategoryKind.GROUP ||
                runCatching { data.categories(place.source).any { it.id == place.category.id && it.kind == CategoryKind.GROUP } }.getOrDefault(false)
            if (g != gen) return@launch
            if (!allowed) { close(); return@launch }
            // The focused channel moves back when channels before it go: the page before is read too.
            val at = l.focus / PAGE
            val read = listOf(at - 1, at).filter { it >= 0 }.map { it to read(place, it) }
            if (g != gen) return@launch
            val total = read.lastOrNull()?.second?.total
            if (read.any { it.second == null } || total == null || total <= 0) { close(); return@launch }
            read.forEach { (page, r) -> pages[page] = r!!.items }
            val found = focused?.let { k -> read.firstNotNullOfOrNull { (page, r) -> r!!.items.indexOfFirst { it.key == k }.takeIf { it >= 0 }?.plus(page * PAGE) } }
            val now = _state.value ?: return@launch
            // Moved while it was checked: the focus stays where the viewer took it.
            val focus = (if (now.focus != l.focus) now.focus else found ?: l.focus).coerceIn(0, total - 1)
            _state.value = now.copy(total = total, focus = focus, first = LiveController.window(focus, now.first, total, VISIBLE), checking = false)
            fill()
        }
    }

    /** One page of the list; My channels unfiltered are at hand, as full screen's up and down read them. */
    private suspend fun read(place: Place, page: Int): LivePage? {
        if (place.mine && place.filter.isEmpty()) {
            val all = mine()
            return LivePage(all.size, page * PAGE, all.drop(page * PAGE).take(PAGE))
        }
        return runCatching { data.channels(place.source, place.category, place.filter, page * PAGE, PAGE) }.getOrNull()
    }

    private fun load(page: Int) {
        if (page in pages || page in loading) return
        val l = _state.value ?: return
        if (l.checking) return
        val place = l.place
        val g = gen
        if (place.mine && place.filter.isEmpty()) {
            pages[page] = mine().drop(page * PAGE).take(PAGE)
            return
        }
        loading += page
        jobs += scope.launch {
            val read = read(place, page)
            if (g != gen) return@launch
            loading -= page
            if (read == null) return@launch
            pages[page] = read.items
            val now = _state.value ?: return@launch
            if (read.total != now.total && read.total > 0) {
                val focus = now.focus.coerceAtMost(read.total - 1)
                _state.value = now.copy(total = read.total, focus = focus, first = LiveController.window(focus, now.first, read.total, VISIBLE))
            }
            fill()
        }
    }

    private fun drop() {
        gen++
        jobs.forEach { it.cancel() }
        jobs.clear()
        pages.clear()
        loading.clear()
    }

    companion object {
        /** Rows the panel shows at once (board Mini-list). */
        const val VISIBLE = 6
        /** Rows read at a time, as Categories reads them. */
        const val PAGE = 50
    }
}
