package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.Years
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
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
    /** A film's length and score, as its catalog has them. */
    val minutes: Int? = null,
    val score: Double? = null,
    /** How much of a film was watched, 1 to 99 (slice 3; M4's Q8). */
    val percent: Int? = null,
    /** A live channel: the provider's own number (F3, M7b). */
    val providerNumber: Int? = null,
    /** A live channel that is a YouTube playlist, where the address was read (ADR-023). */
    val playlist: Boolean = false,
    /** A live channel on YouTube, where the address was read: it plays in YouTube's own player (A4). */
    val youtube: Boolean = false,
)

data class SearchPage(val total: Int, val items: List<SearchHit>)

/** A film or series result as Films and Series know a title, with the catalog's facts; the rest come with its details. */
fun SearchHit.toTitle() = LibraryItem(key, type, providerId, itemId, name, poster = logo, year = Years.parse(year), minutes = minutes, score = score)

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
 * - OK on a live result plays it full screen; up and down there move through the live results. A
 *   film opens its details ([opens], M5); a series says it opens in a later update, until it can.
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

    /**
     * OK on a film or series result: the shell opens it (a film's details, from M5 slice 2) and says
     * whether it did. Search stays as it is underneath, so BACK returns to this result.
     */
    var opens: (SearchHit) -> Boolean = { false }

    private var searchJob: Job? = null
    private var pageJob: Job? = null
    private var laterJob: Job? = null
    /** Counts the searches started: a page read for an earlier one is dropped when it lands. */
    private var generation = 0
    /** The column focus came from, kept while it moves up and down through wide keys. */
    private var column = 0
    /**
     * The result focus was on when the results were read again ([refresh]), and its row on screen:
     * focus returns to it when it is still among them. Any key in Search gives the place up.
     */
    private var keep: Kept? = null

    /** A result by its key and type (a live channel and a film can share a key), and the row it was on. */
    private data class Kept(val key: String, val type: CatalogType, val row: Int) {
        fun isAt(hit: SearchHit) = hit.key == key && hit.type == type
    }

    /** Focus comes down from the tab row: on the first key, the grid in the TV's language when nothing is typed. */
    fun enter(rtl: Boolean) {
        _state.update { s ->
            val letters = if (s.query.isEmpty()) (if (rtl) KeyLayout.ARABIC else KeyLayout.LATIN) else s.letters
            val layout = if (s.query.isEmpty()) letters else s.layout
            s.copy(area = SearchArea.KEYS, row = 0, key = 0, layout = layout, letters = letters)
        }
        column = 0
        keep = null
    }

    /** Full mode opens again: nothing typed. */
    fun reset() {
        searchJob?.cancel(); pageJob?.cancel(); laterJob?.cancel()
        generation++
        _state.value = SearchState()
        column = 0
        keep = null
    }

    /**
     * Reads the results again (a category was shown or hidden, the PIN showed or hid them, or a catalog
     * came). The rows shown go at once: one of them may be in a category just hidden (F4). Focus goes
     * back to the result it was on when that one is still there: a film's details may be open over it,
     * and BACK returns to it.
     */
    fun refresh() {
        val s = _state.value
        if (s.phase == SearchPhase.SHORT) return
        // A second refresh before the first has landed keeps the first one's place.
        val place = s.results.getOrNull(s.result)?.takeIf { s.area == SearchArea.RESULTS }?.let { Kept(it.key, it.type, s.result - s.firstResult) } ?: keep
        _state.update {
            it.copy(results = emptyList(), counts = emptyMap(), total = 0, result = 0, firstResult = 0, area = if (it.area == SearchArea.RESULTS) SearchArea.FILTERS else it.area)
        }
        search(immediately = true, place = place)
    }

    /** [rtl]: the screen reads right to left, so the arrows mirror. [repeat]: a held key's repeat. */
    fun onKey(key: RemoteKey?, rtl: Boolean, repeat: Boolean = false): SearchResult {
        if (key == null) return NOT_HANDLED
        keep = null
        val s0 = _state.value
        // The digits grid never mirrors (number pads read left to right in Arabic too, HANDOVER), so
        // on a right-to-left screen its arrows are as drawn and the results lie past its start.
        val digitsAsDrawn = rtl && s0.area == SearchArea.KEYS && s0.layout == KeyLayout.DIGITS
        val mirror = rtl && !digitsAsDrawn
        val forward = if (mirror) RemoteKey.LEFT else RemoteKey.RIGHT
        val backward = if (mirror) RemoteKey.RIGHT else RemoteKey.LEFT
        val dir = when (key) { forward -> 1; backward -> -1; else -> 0 }
        // Number keys type here, never tune (plan: Search).
        key.digit?.let { if (!repeat) type(it.toString()); return HANDLED }
        if (repeat && key !in MOVES) return SearchResult(key in KEPT)
        val s = _state.value
        return when (s.area) {
            SearchArea.KEYS -> keysKey(key, dir, s, towardResults = if (digitsAsDrawn) -1 else 1)
            SearchArea.FILTERS -> filtersKey(key, dir, s)
            SearchArea.RESULTS -> resultsKey(key, dir, s)
        }
    }

    private fun keysKey(key: RemoteKey, dir: Int, s: SearchState, towardResults: Int): SearchResult {
        val rows = s.rows
        val row = rows[s.row]
        return when {
            dir != 0 -> {
                val next = s.key + dir
                when {
                    next in row.indices -> moveKey(s.row, next, row)
                    // Past the row's edge nearer the results: the results side, when there is something there.
                    dir == towardResults && s.phase != SearchPhase.SHORT -> toResultsSide(s)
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

    /** A touch (or TalkBack's activate) on the grid's key [key] of row [row]: focus it and press it. */
    fun tapKey(row: Int, key: Int) {
        val k = _state.value.rows.getOrNull(row)?.getOrNull(key) ?: return
        keep = null
        _state.update { it.copy(area = SearchArea.KEYS, row = row, key = key) }
        column = SearchKeys.startColumn(_state.value.rows[row], key)
        press(k)
    }

    /** A touch on filter [i]: it shows that type, as OK on it does. */
    fun tapFilter(i: Int) {
        if (i !in FILTERS.indices) return
        keep = null
        _state.update { it.copy(area = SearchArea.FILTERS, filterFocus = i) }
        filtersKey(RemoteKey.OK, 0, _state.value)
    }

    /** A touch on the [i]-th result read: as OK on it (a live one plays, a film opens, a series says later). */
    fun tapResult(i: Int): SearchResult {
        val s = _state.value
        keep = null
        if (i !in s.results.indices) return HANDLED
        moveResult(i - s.result)
        _state.update { it.copy(area = SearchArea.RESULTS) }
        return resultsKey(RemoteKey.OK, 0, _state.value)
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
     * TV returns to the channel's row. A channel past the pages read is read on to (up to [RETURN_LIMIT] rows).
     */
    fun returnTo(key: String) {
        if (focusKey(key)) return
        pageJob?.cancel()
        val gen = generation
        pageJob = scope.launch {
            // Up and down full screen wrap, so the channel may be past the pages read: read on until it shows.
            var s = _state.value
            while (s.results.none { it.isChannel(key) } && s.phase == SearchPhase.DONE && s.results.size < s.total && s.results.size < RETURN_LIMIT) {
                val page = runCatching { data.find(s.query.trim(), FILTERS[s.filter], s.results.size, PAGE) }.getOrNull() ?: return@launch
                if (gen != generation || page.items.isEmpty()) return@launch
                s = _state.updateAndGet { it.copy(results = it.results + page.items, total = page.total) }
            }
            if (gen == generation) focusKey(key)
        }
    }

    /** The live channel with [key]: a film or a series of the same subscription can share it. */
    private fun SearchHit.isChannel(key: String) = type == CatalogType.LIVE && this.key == key

    private fun focusKey(key: String): Boolean {
        val i = _state.value.results.indexOfFirst { it.isChannel(key) }
        if (i < 0) return false
        _state.update { it.copy(area = SearchArea.RESULTS) }
        moveResult(i - _state.value.result)
        return true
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
            if (opens(hit)) return HANDLED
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
    private fun search(immediately: Boolean, place: Kept? = null) {
        searchJob?.cancel(); pageJob?.cancel()
        // New words or another filter: the old place means nothing. Only [refresh] brings one.
        keep = place
        val gen = ++generation
        val q = _state.value.query.trim()
        if (q.replace(" ", "").length < MIN_LETTERS) {
            keep = null
            _state.update { it.copy(phase = SearchPhase.SHORT, counts = emptyMap(), total = 0, results = emptyList(), result = 0, firstResult = 0, area = SearchArea.KEYS) }
            return
        }
        _state.update { it.copy(phase = SearchPhase.SEARCHING) }
        searchJob = scope.launch {
            if (!immediately) delay(pauseMs)
            val type = FILTERS[_state.value.filter]
            var found = runCatching { data.counts(q) to data.find(q, type, 0, PAGE) }.getOrNull()
            if (gen != generation) return@launch
            // The results were read again with focus on one of them: read on until it shows, as
            // [returnTo] does, unless the viewer has moved on meanwhile.
            val place = keep
            while (found != null && place != null && keep == place) {
                val page = found.second
                if (page.items.any(place::isAt) || page.items.size >= page.total || page.items.size >= RETURN_LIMIT) break
                val more = runCatching { data.find(q, type, page.items.size, PAGE) }.getOrNull()
                // Before anything else: a read that was called off (a newer search, the rows hidden
                // again) fails like any other, and what it had read must not reach the screen.
                if (gen != generation) return@launch
                if (more == null || more.items.isEmpty()) break
                found = found.first to SearchPage(more.total, page.items + more.items)
            }
            val at = if (place != null && keep == place) found?.second?.items?.indexOfFirst(place::isAt) ?: -1 else -1
            if (keep == place) keep = null
            _state.update { s ->
                if (found == null) return@update s.copy(phase = SearchPhase.FAILED, results = emptyList(), total = 0, result = 0, firstResult = 0, area = if (s.area == SearchArea.RESULTS) SearchArea.KEYS else s.area)
                val (counts, page) = found
                s.copy(
                    phase = SearchPhase.DONE, counts = counts, total = page.total, results = page.items,
                    result = at.coerceAtLeast(0),
                    firstResult = if (at >= 0) (at - (place?.row ?: 0)).coerceAtLeast(0) else 0,
                    area = when {
                        at >= 0 -> SearchArea.RESULTS
                        s.area == SearchArea.RESULTS && page.items.isEmpty() -> SearchArea.FILTERS
                        else -> s.area
                    },
                )
            }
        }
    }

    /** The next page, once focus is within [VISIBLE] rows of the end of what is read. */
    private fun loadMoreIfNear() {
        val s = _state.value
        // Not while a newer search waits: the page would be the new words' and land under the old rows.
        if (s.phase != SearchPhase.DONE || pageJob?.isActive == true || s.results.size >= s.total || s.result < s.results.size - VISIBLE) return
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

    private fun SearchHit.toChannel() = LiveViews.hit(this)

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
        /** How far BACK from full screen reads on to find the channel watched. */
        const val RETURN_LIMIT = 1_000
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
