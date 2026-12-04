package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A search result: a live channel, film or series of one subscription, without its address. */
data class SearchHit(
    val key: String,
    val type: CatalogType,
    val name: String,
    val chips: List<String> = emptyList(),
    val year: String? = null,
    val logo: String? = null,
    val providerId: String,
    val itemId: String,
)

data class SearchPage(val total: Int, val items: List<SearchHit>)

/** What Search reads: every subscription's catalog, hidden categories left out unless shown (F4). */
interface SearchData {
    /** How many results [query] has of each type. */
    suspend fun counts(query: String): Map<CatalogType, Int>

    /** Results of [query] of [type] (null: every type), from [offset], at most [limit]. */
    suspend fun find(query: String, type: CatalogType?, offset: Int, limit: Int): SearchPage
}

/** Where focus is on Search: the key grid, the result filters (All, Live, Films, Series) or the results. */
enum class SearchArea { KEYS, FILTERS, RESULTS }

/** What the results side says: type more, searching, the results (or none), or that reading failed. */
enum class SearchPhase { SHORT, SEARCHING, DONE, FAILED }

data class SearchState(
    val query: String = "",
    val layout: KeyLayout = KeyLayout.LATIN,
    /** The letters the digits grid goes back to. */
    val letters: KeyLayout = KeyLayout.LATIN,
    val area: SearchArea = SearchArea.KEYS,
    val row: Int = 0,
    val key: Int = 0,
    /** The filter shown, and the one focused while focus is on the filters (index into [SearchController.FILTERS]). */
    val filter: Int = 0,
    val filterFocus: Int = 0,
    val counts: Map<CatalogType, Int> = emptyMap(),
    val phase: SearchPhase = SearchPhase.SHORT,
    val total: Int = 0,
    /** The results read so far, from the first; more are read as focus nears their end. */
    val results: List<SearchHit> = emptyList(),
    val result: Int = 0,
    val firstResult: Int = 0,
    /** A film or series was chosen: they open in a later update (until M5). */
    val later: Boolean = false,
) {
    val rows: List<List<SearchKey>> get() = SearchKeys.rows(layout)
    val focusedKey: SearchKey? get() = rows.getOrNull(row)?.getOrNull(key)
}

/**
 * [play]: a live result to play full screen, and the list up and down move through (the live results).
 * [toTabs]: focus leaves Search for the tab row.
 */
data class SearchResult(val handled: Boolean, val toTabs: Boolean = false, val play: Pair<LiveChannel, Place>? = null)

/**
 * Full mode's Search (M4, board Search). Pure: the screen draws [state] and the shell hands it the
 * remote keys while focus is in Search.
 *
 * - Focus lands on the first key. The grid is English or Arabic (ع and EN switch), with 123, space
 *   and delete. Number keys type digits and tune nothing.
 * - From [MIN_LETTERS] letters, a pause of [pauseMs] after the last key searches every subscription's
 *   names; results come [PAGE] at a time, the next page read as focus nears the end.
 * - Results can be filtered: All, Live, Films, Series, each with its count.
 * - OK on a live result plays it full screen; up and down there move through the live results. Films
 *   and series are listed, and say they open in a later update (plan Q8, M5).
 * - BACK goes from the results to the keys, and from the keys to the tab row.
 */
class SearchController(
    private val scope: CoroutineScope,
    private val data: SearchData,
    private val pauseMs: Long = PAUSE_MS,
    private val laterMs: Long = LATER_MS,
) {
    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state.asStateFlow()

    private var searchJob: Job? = null
    private var pageJob: Job? = null
    private var laterJob: Job? = null
    /** Counts the searches started: a page read for an earlier one is dropped when it lands. */
    private var generation = 0
    /** The column focus came from, kept while it moves up and down through wide keys. */
    private var column = 0

    /** Focus comes down from the tab row: on the first key, the grid in the TV's language when nothing is typed. */
    fun enter(rtl: Boolean) {
        _state.update { s ->
            val letters = if (s.query.isEmpty()) (if (rtl) KeyLayout.ARABIC else KeyLayout.LATIN) else s.letters
            val layout = if (s.query.isEmpty()) letters else s.layout
            s.copy(area = SearchArea.KEYS, row = 0, key = 0, layout = layout, letters = letters)
        }
        column = 0
    }

    /** Full mode opens again: nothing typed. */
    fun reset() {
        searchJob?.cancel(); pageJob?.cancel(); laterJob?.cancel()
        generation++
        _state.value = SearchState()
        column = 0
    }

    /** Reads the results again (a category was shown or hidden, or the PIN showed hidden ones). */
    fun refresh() {
        if (_state.value.phase != SearchPhase.SHORT) search(immediately = true)
    }

    /** [rtl]: the screen reads right to left, so the arrows mirror. [repeat]: a held key's repeat. */
    fun onKey(key: RemoteKey?, rtl: Boolean, repeat: Boolean = false): SearchResult {
        if (key == null) return NOT_HANDLED
        val forward = if (rtl) RemoteKey.LEFT else RemoteKey.RIGHT
        val backward = if (rtl) RemoteKey.RIGHT else RemoteKey.LEFT
        val dir = when (key) { forward -> 1; backward -> -1; else -> 0 }
        // Number keys type here, never tune (plan: Search).
        key.digit?.let { if (!repeat) type(it.toString()); return HANDLED }
        if (repeat && key !in MOVES) return SearchResult(key in KEPT)
        val s = _state.value
        return when (s.area) {
            SearchArea.KEYS -> keysKey(key, dir, s)
            SearchArea.FILTERS -> filtersKey(key, dir, s)
            SearchArea.RESULTS -> resultsKey(key, dir, s)
        }
    }

    private fun keysKey(key: RemoteKey, dir: Int, s: SearchState): SearchResult {
        val rows = s.rows
        val row = rows[s.row]
        return when {
            dir != 0 -> {
                val next = s.key + dir
                when {
                    next in row.indices -> moveKey(s.row, next, row)
                    // Past the row's end: the results side, when there is something there.
                    dir > 0 && s.phase != SearchPhase.SHORT -> toResultsSide(s)
                    else -> Unit
                }
                HANDLED
            }
            key == RemoteKey.UP -> {
                if (s.row == 0) return SearchResult(true, toTabs = true)
                _state.update { it.copy(row = s.row - 1, key = SearchKeys.keyAt(rows[s.row - 1], column)) }
                HANDLED
            }
            key == RemoteKey.DOWN -> {
                if (s.row < rows.lastIndex) _state.update { it.copy(row = s.row + 1, key = SearchKeys.keyAt(rows[s.row + 1], column)) }
                HANDLED
            }
            key == RemoteKey.OK -> { s.focusedKey?.let(::press); HANDLED }
            key == RemoteKey.BACK || key == RemoteKey.ESCAPE -> SearchResult(true, toTabs = true)
            key == RemoteKey.CHANNEL_UP || key == RemoteKey.CHANNEL_DOWN || key == RemoteKey.PAGE_UP || key == RemoteKey.PAGE_DOWN -> HANDLED
            else -> NOT_HANDLED
        }
    }

    private fun moveKey(r: Int, k: Int, row: List<SearchKey>) {
        column = SearchKeys.startColumn(row, k)
        _state.update { it.copy(row = r, key = k) }
    }

    private fun toResultsSide(s: SearchState) {
        _state.update {
            if (s.results.isNotEmpty()) it.copy(area = SearchArea.RESULTS, result = it.result.coerceIn(0, s.results.lastIndex))
            else it.copy(area = SearchArea.FILTERS, filterFocus = s.filter)
        }
    }

    private fun filtersKey(key: RemoteKey, dir: Int, s: SearchState): SearchResult = when {
        dir != 0 -> {
            val next = s.filterFocus + dir
            if (next in FILTERS.indices) _state.update { it.copy(filterFocus = next) }
            else if (dir < 0) backToKeys()
            HANDLED
        }
        key == RemoteKey.OK -> {
            if (s.filterFocus != s.filter) {
                _state.update { it.copy(filter = s.filterFocus) }
                search(immediately = true)
            }
            HANDLED
        }
        key == RemoteKey.DOWN -> { if (s.results.isNotEmpty()) _state.update { it.copy(area = SearchArea.RESULTS) }; HANDLED }
        key == RemoteKey.UP -> SearchResult(true, toTabs = true)
        key == RemoteKey.BACK || key == RemoteKey.ESCAPE -> { backToKeys(); HANDLED }
        else -> HANDLED
    }

    private fun resultsKey(key: RemoteKey, dir: Int, s: SearchState): SearchResult = when {
        dir < 0 -> { backToKeys(); HANDLED }
        dir > 0 -> HANDLED
        key == RemoteKey.UP -> {
            if (s.result == 0) _state.update { it.copy(area = SearchArea.FILTERS, filterFocus = s.filter) } else moveResult(-1)
            HANDLED
        }
        key == RemoteKey.DOWN -> { moveResult(1); HANDLED }
        key == RemoteKey.CHANNEL_UP || key == RemoteKey.PAGE_UP -> { moveResult(-VISIBLE); HANDLED }
        key == RemoteKey.CHANNEL_DOWN || key == RemoteKey.PAGE_DOWN -> { moveResult(VISIBLE); HANDLED }
        key == RemoteKey.OK -> s.results.getOrNull(s.result)?.let { open(it, s) } ?: HANDLED
        key == RemoteKey.BACK || key == RemoteKey.ESCAPE -> { backToKeys(); HANDLED }
        else -> NOT_HANDLED
    }

    /**
     * Full screen closed on [key] after up and down moved through the results: focus that row, as Live
     * TV returns to the channel's row. A channel past the loaded pages leaves focus where it was.
     */
    fun returnTo(key: String) {
        val i = _state.value.results.indexOfFirst { it.key == key }
        if (i < 0) return
        _state.update { it.copy(area = SearchArea.RESULTS) }
        moveResult(i - _state.value.result)
    }

    private fun backToKeys() = _state.update { it.copy(area = SearchArea.KEYS) }

    private fun moveResult(by: Int) {
        _state.update { s ->
            if (s.results.isEmpty()) return@update s
            val i = (s.result + by).coerceIn(0, s.results.lastIndex)
            val first = when {
                i < s.firstResult -> i
                i >= s.firstResult + VISIBLE -> i - VISIBLE + 1
                else -> s.firstResult
            }
            s.copy(result = i, firstResult = first)
        }
        loadMoreIfNear()
    }

    private fun open(hit: SearchHit, s: SearchState): SearchResult {
        if (hit.type != CatalogType.LIVE) {
            laterJob?.cancel()
            _state.update { it.copy(later = true) }
            laterJob = scope.launch { delay(laterMs); _state.update { it.copy(later = false) } }
            return HANDLED
        }
        // Up and down full screen move through the live results; the place counts only those.
        val liveBefore = s.results.take(s.result).count { it.type == CatalogType.LIVE }
        val total = s.counts[CatalogType.LIVE] ?: (liveBefore + 1)
        val place = Place(
            LiveSource(SEARCH_ID, SourceKind.SUBSCRIPTION, "", total),
            LiveCategory(SEARCH_ID, s.query.trim(), total, CategoryKind.SEARCH),
            s.query.trim(), liveBefore, total,
        )
        return SearchResult(true, play = hit.toChannel() to place)
    }

    private fun press(k: SearchKey) {
        when (k.kind) {
            KeyKind.CHAR -> type(k.text)
            KeyKind.SPACE -> { val q = _state.value.query; if (q.isNotBlank() && !q.endsWith(' ')) type(" ") }
            KeyKind.DELETE -> edit(_state.value.query.dropLast(1))
            KeyKind.DIGITS -> switchTo(KeyLayout.DIGITS)
            KeyKind.ARABIC -> switchTo(KeyLayout.ARABIC)
            KeyKind.LATIN -> switchTo(KeyLayout.LATIN)
            KeyKind.LETTERS -> switchTo(_state.value.letters)
        }
    }

    /** Another grid: focus stays on the key that switches back, where the new grid has one. */
    private fun switchTo(layout: KeyLayout) {
        _state.update { s ->
            val letters = if (layout == KeyLayout.DIGITS) s.letters else layout
            val rows = SearchKeys.rows(layout)
            val back = when (layout) {
                KeyLayout.DIGITS -> KeyKind.LETTERS
                KeyLayout.ARABIC -> KeyKind.LATIN
                KeyLayout.LATIN -> KeyKind.ARABIC
            }
            val r = rows.indexOfFirst { row -> row.any { it.kind == back } }.takeIf { it >= 0 } ?: rows.lastIndex
            val k = rows[r].indexOfFirst { it.kind == back }.coerceAtLeast(0)
            column = SearchKeys.startColumn(rows[r], k)
            s.copy(layout = layout, letters = letters, row = r, key = k)
        }
    }

    private fun type(text: String) {
        val q = _state.value.query
        if (q.length >= MAX_LENGTH) return
        edit(q + text)
    }

    private fun edit(q: String) {
        if (q == _state.value.query) return
        _state.update { it.copy(query = q) }
        search(immediately = false)
    }

    /** Searches what is typed after the pause (or at once); under [MIN_LETTERS] letters clears the results. */
    private fun search(immediately: Boolean) {
        searchJob?.cancel(); pageJob?.cancel()
        val gen = ++generation
        val q = _state.value.query.trim()
        if (q.replace(" ", "").length < MIN_LETTERS) {
            _state.update { it.copy(phase = SearchPhase.SHORT, counts = emptyMap(), total = 0, results = emptyList(), result = 0, firstResult = 0, area = SearchArea.KEYS) }
            return
        }
        _state.update { it.copy(phase = SearchPhase.SEARCHING) }
        searchJob = scope.launch {
            if (!immediately) delay(pauseMs)
            val type = FILTERS[_state.value.filter]
            val found = runCatching { data.counts(q) to data.find(q, type, 0, PAGE) }.getOrNull()
            if (gen != generation) return@launch
            _state.update { s ->
                if (found == null) return@update s.copy(phase = SearchPhase.FAILED, results = emptyList(), total = 0, result = 0, firstResult = 0, area = if (s.area == SearchArea.RESULTS) SearchArea.KEYS else s.area)
                val (counts, page) = found
                s.copy(
                    phase = SearchPhase.DONE, counts = counts, total = page.total, results = page.items, result = 0, firstResult = 0,
                    area = if (s.area == SearchArea.RESULTS && page.items.isEmpty()) SearchArea.FILTERS else s.area,
                )
            }
        }
    }

    /** The next page, once focus is within [VISIBLE] rows of the end of what is read. */
    private fun loadMoreIfNear() {
        val s = _state.value
        if (pageJob?.isActive == true || s.results.size >= s.total || s.result < s.results.size - VISIBLE) return
        val gen = generation
        val q = s.query.trim()
        val type = FILTERS[s.filter]
        val from = s.results.size
        pageJob = scope.launch {
            val page = runCatching { data.find(q, type, from, PAGE) }.getOrNull() ?: return@launch
            if (gen != generation) return@launch
            _state.update { it.copy(results = it.results + page.items, total = page.total) }
        }
    }

    private fun SearchHit.toChannel() = LiveChannel(key = key, name = name, chips = chips, logo = logo, providerId = providerId, itemId = itemId)

    companion object {
        /** The filters' order: All, then Live, Films, Series. */
        val FILTERS: List<CatalogType?> = listOf(null, CatalogType.LIVE, CatalogType.FILM, CatalogType.SERIES)
        const val PAUSE_MS = 400L
        const val LATER_MS = 4_000L
        const val MIN_LETTERS = 2
        const val MAX_LENGTH = 40
        const val PAGE = 50
        /** Result rows on screen at once. */
        const val VISIBLE = 5
        const val SEARCH_ID = "search"
        private val MOVES = setOf(
            RemoteKey.UP, RemoteKey.DOWN, RemoteKey.LEFT, RemoteKey.RIGHT,
            RemoteKey.CHANNEL_UP, RemoteKey.CHANNEL_DOWN, RemoteKey.PAGE_UP, RemoteKey.PAGE_DOWN,
        )
        private val KEPT = setOf(RemoteKey.OK, RemoteKey.BACK, RemoteKey.ESCAPE)
        private val HANDLED = SearchResult(true)
        private val NOT_HANDLED = SearchResult(false)
    }
}
