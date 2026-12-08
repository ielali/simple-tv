package com.ielali.simpletv.tv

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Board Mini-list: the list a full-screen channel plays from, over the video on the start side.
 * [place]: that list (a category and its filter, My channels, the Guide's list or Search's live
 * results); [rows]: the [MiniListController.VISIBLE] rows from [first], null while one is read;
 * [focus]: the focused row's place in the whole list, [total] its length; [playing]: the channel
 * playing, by key.
 */
data class MiniList(
    val place: Place,
    val rows: List<LiveChannel?>,
    val first: Int,
    val focus: Int,
    val total: Int,
    val playing: String?,
)

/** What a key did to the list: [chosen] is the channel OK picked and its place in the list. */
data class MiniListResult(val handled: Boolean, val chosen: Pair<LiveChannel, Place>? = null)

/**
 * The channel list over full screen (M7b slice 3, board Mini-list). Pure: up and down move through
 * the list, wrapping as full screen's up and down do; channel and page up/down move a screenful; OK
 * picks; BACK, or the arrow toward the end side, closes. Rows are read [PAGE] at a time around the
 * focus, from the same [LiveData] as Live TV, so a hidden category is never in them (F4). [reload]
 * drops every row and every page still on its way (hiding changed what may show).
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
        _state.value = MiniList(place, emptyList(), LiveController.window(focus, 0, total, VISIBLE), focus, total, playing.key)
        fill()
    }

    fun close() {
        drop()
        _state.value = null
    }

    /** What may show has changed (F4): every row and page on its way goes, and the rows are read again. */
    fun reload() {
        if (_state.value == null) return
        drop()
        _state.update { it?.copy(rows = List(it.rows.size) { null }) }
        fill()
    }

    /** A key while the list is open: it takes every key but a number, which the player tunes. */
    fun onKey(key: RemoteKey, repeat: Boolean, rtl: Boolean): MiniListResult {
        val l = _state.value ?: return MiniListResult(false)
        val endSide = if (rtl) RemoteKey.LEFT else RemoteKey.RIGHT
        when (key) {
            RemoteKey.UP -> move(l, l.focus - 1, wrap = true)
            RemoteKey.DOWN -> move(l, l.focus + 1, wrap = true)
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
        val last = (l.first + VISIBLE - 1).coerceAtMost(l.total - 1)
        (l.first / PAGE..last / PAGE).forEach(::load)
        _state.value = l.copy(rows = (l.first..last).map(::row))
    }

    private fun load(page: Int) {
        if (page in pages || page in loading) return
        val l = _state.value ?: return
        val place = l.place
        val g = gen
        // My channels unfiltered are at hand, as full screen's up and down read them.
        if (place.mine && place.filter.isEmpty()) {
            pages[page] = mine().drop(page * PAGE).take(PAGE)
            return
        }
        loading += page
        jobs += scope.launch {
            val read = runCatching { data.channels(place.source, place.category, place.filter, page * PAGE, PAGE) }.getOrNull()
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
