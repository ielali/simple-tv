package com.ielali.simpletv.tv

import com.ielali.simpletv.data.RefreshFailure
import com.ielali.simpletv.data.SourceProblem

import com.ielali.simpletv.data.CatalogType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * A subscription as Films or Series offers it: how many titles of the tab's kind the TV shows from it.
 * [loaded] false before its catalog first comes; [hidden]: some of its categories are hidden (F4).
 */
data class LibrarySource(
    val id: String,
    val name: String,
    val count: Int,
    val loaded: Boolean = true,
    val hidden: Boolean = false,
    /** Its last refresh failed (M7b); an ended one shows State-expired in place of its rows. */
    val problem: SourceProblem? = null,
) {
    val ended: Boolean get() = problem?.kind == RefreshFailure.ENDED
}

/**
 * What a row of posters holds: the titles stopped part way in every subscription (slice 3), the
 * titles the provider added last, or one of its categories.
 */
enum class LibraryRowKind { CONTINUE, RECENT, CATEGORY }

/** A row of posters. [id] is the category ("" is "No category"); [count] how many titles it holds. */
data class LibraryRow(val kind: LibraryRowKind, val id: String, val count: Int) {
    val key: String get() = "${kind.name}:$id"
}

/**
 * A film or a series as its poster and the hero show it. Lists carry no address: a title is found by
 * [providerId] and [itemId] when it plays. [genres] and [backdrop] only when its details are already
 * on the TV: resting on a poster asks the provider for nothing (plan Q2).
 */
data class LibraryItem(
    val key: String,
    val type: CatalogType,
    val providerId: String,
    val itemId: String,
    val name: String,
    val poster: String? = null,
    val year: Int? = null,
    val minutes: Int? = null,
    val score: Double? = null,
    val genres: List<String> = emptyList(),
    val backdrop: String? = null,
    /** Where it stopped last time (slice 3): the hero's Resume pill. */
    val resumeMs: Long? = null,
    /** How much of it was watched, 1 to 99: the bar on its poster. */
    val percent: Int? = null,
    /** One episode of the series this is (slice 4): what the player plays and the banner names. */
    val episode: EpisodeTag? = null,
)

/** An episode as the player names it, "S2 E3 · title". */
data class EpisodeTag(val id: String, val season: Int, val number: Int, val title: String = "")

/** One page of a row: the [total] it comes from and the titles from [offset]. */
data class LibraryPage(val total: Int, val offset: Int, val items: List<LibraryItem>)

/** A subscription's rows, top to bottom; [hidden]: some categories were left out (F4). */
data class LibraryRows(val rows: List<LibraryRow>, val hidden: Boolean)

/** What Films and Series read; the app answers from the cache database (ADR-038). */
interface LibraryData {
    /** Every subscription, with how many titles of [type] the TV shows from it. */
    suspend fun sources(type: CatalogType): List<LibrarySource>

    /** Continue watching, Added recently, then each category in the provider's order; hidden categories left out. */
    suspend fun rows(source: LibrarySource, type: CatalogType): LibraryRows

    suspend fun page(source: LibrarySource, type: CatalogType, row: LibraryRow, offset: Int, limit: Int): LibraryPage

    /** Try again on State-expired (M7b): refreshes [source] and returns when done, joining one already running. */
    suspend fun retry(source: LibrarySource) {}
}

/**
 * [WAITING]: a subscription is there but its catalog has not come yet. [EMPTY]: no subscription has a
 * title of this kind the TV shows. [FAILED]: the list could not be read; OK tries again. [ENDED]: the
 * subscription chosen has been ended by its provider (board State-expired); its chip stays.
 */
enum class LibraryStatus { LOADING, READY, EMPTY, WAITING, FAILED, ENDED }

/** Where focus is: the subscriptions' chips (only with two or more), or the rows of posters. */
enum class LibraryArea { SOURCES, ROWS }

/**
 * A row as it is drawn: [focus] is the poster its focus rests on, [first] the first poster drawn and
 * [items] the posters from there (null while their page loads), one more than fits so the next peeks in.
 */
data class ShownRow(val row: LibraryRow, val focus: Int, val first: Int, val total: Int, val items: List<LibraryItem?>)

data class LibraryState(
    val type: CatalogType,
    val status: LibraryStatus = LibraryStatus.LOADING,
    /** Whether focus is in the tab's content at all (false while the tab row has it). */
    val active: Boolean = false,
    val area: LibraryArea = LibraryArea.ROWS,
    /** Subscriptions with titles to show; chips are drawn for two or more. */
    val sources: List<LibrarySource> = emptyList(),
    val source: Int = 0,
    val sourceFocus: Int = 0,
    /** The first chip drawn: only a few fit, and the one in focus, or else the one in use, is among them. */
    val sourceFirst: Int = 0,
    val rows: List<LibraryRow> = emptyList(),
    /** The row in focus, drawn first; the rows under it follow in [shown]. */
    val row: Int = 0,
    val shown: List<ShownRow> = emptyList(),
    /** Some categories are hidden (F4): the screen says so, never which. */
    val hidden: Boolean = false,
    /** OK on a poster before details and series screens exist: the screen says they come later. */
    val later: Boolean = false,
    /** State-expired's button in focus, and the subscriptions whose Try again is running, by id. */
    val endedFocus: EndedButton = EndedButton.TRY_AGAIN,
    val retrying: Set<String> = emptySet(),
) {
    /** State-expired's Try again is running for the subscription it is about. */
    val endedRetrying: Boolean get() = ended?.id?.let { it in retrying } == true

    /** The subscription State-expired is about. */
    val ended: LibrarySource? get() = sources.getOrNull(source)?.takeIf { status == LibraryStatus.ENDED }

    val chips: Boolean get() = sources.size >= 2

    /** The chips drawn, [LibraryController.VISIBLE_SOURCES] at most. */
    val shownSources: IntRange get() = sourceFirst until (sourceFirst + LibraryController.VISIBLE_SOURCES).coerceAtMost(sources.size)

    /** "Some categories are hidden" follows the last row, so it is drawn once that row is on screen. */
    val hiddenNote: Boolean get() = hidden && status == LibraryStatus.READY && row + shown.size >= rows.size

    /** The title the hero describes: the poster in focus, or the one focus will land on. */
    val hero: LibraryItem? get() = shown.firstOrNull()?.let { it.items.getOrNull(it.focus - it.first) }
}

/** [toTabs]: focus leaves the content for the tab row (UP at the top, BACK). */
data class LibraryResult(val handled: Boolean, val toTabs: Boolean = false)

/**
 * Films and Series (M5, board Films): one subscription at a time, as rows of posters read [PAGE] at a
 * time from the database. Pure: the screen draws [state] and the shell hands it the remote keys while
 * focus is in the tab's content.
 *
 * - Focus lands on the first poster of the first row. Left and right move along a row, up and down
 *   between rows; each row keeps its place, and so does each subscription.
 * - The row in focus is drawn first, the next ones under it. Only posters on screen are kept, with a
 *   few pages around them.
 * - With two or more subscriptions, chips above the rows pick one. The one chosen last opens next
 *   time, also after a restart: [remember] keeps it and [remembered] gives it back.
 * - Held arrows speed up; channel and page up/down move a screenful of rows. BACK goes to the tab row.
 */
class LibraryController(
    private val scope: CoroutineScope,
    private val data: LibraryData,
    val type: CatalogType,
    /** The subscription chosen last, kept across restarts by the app; a TV's own memory, in no backup. */
    private val remembered: () -> String? = { null },
    private val remember: (String) -> Unit = {},
) {
    private val _state = MutableStateFlow(LibraryState(type))
    val state: StateFlow<LibraryState> = _state.asStateFlow()

    /** A refresh left nothing to focus while focus was here: the shell takes it back to the tab row. */
    var lost: () -> Unit = {}

    /**
     * OK on a poster: the shell opens the title (a film's details, from slice 2) and says whether it
     * did. Until a title can be opened (series, until slice 4) the screen says it comes later.
     */
    var opens: (LibraryItem) -> Boolean = { false }

    /** State-expired's Subscriptions: the shell opens Settings on its Subscriptions section. */
    var openSubscriptions: () -> Unit = {}

    /** A subscription's row in focus, and each row's focus and first poster drawn. */
    private class Places {
        var row: String? = null
        val at = HashMap<String, Pair<Int, Int>>()
    }

    private val places = HashMap<String, Places>()
    private var lastSource: String? = null

    /** A chip was picked and its rows are still on their way: a read started meanwhile keeps the choice. */
    private var choosing: String? = null
    private var opened = false

    /** Counts the reads of subscriptions and rows: one overtaken by a later one is dropped when it lands. */
    private var loadGen = 0
    private var loadJob: Job? = null

    /**
     * Loaded pages by row and page number, most recently used last. [pageGen] counts the lists shown:
     * a page read for an earlier one, even of the same row, is dropped when it lands.
     */
    private var pageGen = 0
    private val pages = LinkedHashMap<Pair<String, Int>, List<LibraryItem>>()
    private val loading = HashSet<Pair<String, Int>>()
    private val pageJobs = mutableListOf<Job>()

    /** Pages that could not be read are asked for again by one timer, each wait twice the last. */
    private var retryJob: Job? = null
    private var pageFailures = 0

    private var laterJob: Job? = null
    private var repeats = 0
    private var repeatKey: RemoteKey? = null

    /** The tab is selected: reads its subscriptions and rows, or reads them again in place. */
    fun open() {
        opened = true
        reload()
    }

    /**
     * Reads everything again in place: the page has shown or hidden categories (F4), the PIN has shown
     * hidden ones for the session, or a catalog has come. Nothing to do before the tab was first opened.
     */
    fun refresh() {
        if (opened) reload()
    }

    /**
     * A film played and stopped or ended (slice 3): Continue watching is read again in place. The film
     * just watched is at its front now, so its focus goes back to the first poster; other rows keep
     * theirs.
     */
    fun watchedChanged() {
        places.values.forEach { it.at.remove(CONTINUE_KEY) }
        refresh()
    }

    /**
     * What the TV may show has changed (F4): the PIN's reveal has ended, or the page has hidden or
     * shown a category. Unlike [refresh], nothing read under the old rule stays on screen while the
     * rows are read again; focus, if it is here, comes back on the same row and poster.
     */
    fun visibilityChanged() {
        if (!opened) return
        val s = _state.value
        if (s.status == LibraryStatus.READY) {
            dropPages()
            laterJob?.cancel()
            _state.value = s.copy(status = LibraryStatus.LOADING, rows = emptyList(), shown = emptyList(), hidden = false, later = false)
        }
        reload()
    }

    /**
     * Catalogs have come, loaded again or gone for subscriptions [ids] (see [changed]). When the one
     * on screen is among them its titles leave the screen until the rows are read again, as in
     * [visibilityChanged]: a refresh may have moved one into a category the TV hides (F4). So it is
     * while Continue watching is on screen, which holds every subscription's films. Otherwise another
     * subscription's catalog only reads the chips and rows again in place.
     */
    fun catalogChanged(ids: Set<String>) {
        val s = _state.value
        val mine = s.sources.getOrNull(s.source)?.id in ids
        if (mine || s.rows.any { it.kind == LibraryRowKind.CONTINUE }) visibilityChanged() else refresh()
    }

    /** Focus comes down from the tab row; false when there is nothing to focus. */
    fun enter(): Boolean {
        val s = _state.value
        if (s.status != LibraryStatus.READY && s.status != LibraryStatus.FAILED && s.status != LibraryStatus.ENDED) return false
        _state.value = s.copy(active = true)
        return true
    }

    /** Focus goes elsewhere (the tab row, another tab); the screen stays as it is drawn. */
    fun leave() {
        laterJob?.cancel()
        _state.update { it.copy(active = false, area = LibraryArea.ROWS, later = false).chipOn(it.source) }
    }

    /** Full mode opens again: nothing remembered, read again when the tab is next opened. */
    fun reset() {
        loadGen++
        loadJob?.cancel()
        dropPages()
        laterJob?.cancel()
        places.clear()
        lastSource = null
        choosing = null
        opened = false
        repeats = 0
        repeatKey = null
        _state.value = LibraryState(type)
    }

    fun onKey(key: RemoteKey?, rtl: Boolean, repeat: Boolean = false): LibraryResult {
        if (key == null) return NOT_HANDLED
        val s = _state.value
        if (!s.active) return NOT_HANDLED
        // Only arrows and paging keys act on a held key's repeats.
        if (repeat && key !in MOVES) return LibraryResult(key in KEPT)
        if (s.status == LibraryStatus.ENDED) return endedKey(key, rtl, s)
        if (s.status != LibraryStatus.READY) return when (key) {
            RemoteKey.UP, RemoteKey.BACK, RemoteKey.ESCAPE -> toTabs()
            RemoteKey.OK -> { if (s.status == LibraryStatus.FAILED) reload(); HANDLED }
            else -> LibraryResult(key in KEPT || key in MOVES)
        }
        val step = step(key, repeat)
        val forward = if (rtl) RemoteKey.LEFT else RemoteKey.RIGHT
        val backward = if (rtl) RemoteKey.RIGHT else RemoteKey.LEFT
        val dir = when (key) { forward -> 1; backward -> -1; else -> 0 }
        return when (s.area) {
            LibraryArea.SOURCES -> sourcesKey(key, dir, s)
            LibraryArea.ROWS -> rowsKey(key, dir, step, s)
        }
    }

    /** Holding an arrow moves 1, then 3, then 10 at a time, as Live TV's lists do. */
    private fun step(key: RemoteKey, repeat: Boolean): Int {
        if (!repeat || key != repeatKey) { repeatKey = key; repeats = 0; return 1 }
        repeats++
        return when {
            repeats < LiveController.ACCEL_AFTER -> 1
            repeats < LiveController.FAST_AFTER -> 3
            else -> 10
        }
    }

    private fun toTabs(): LibraryResult {
        leave()
        return LibraryResult(true, toTabs = true)
    }

    /**
     * State-expired (M7b): Try again and Subscriptions along the row; UP reaches the chips when there
     * is a choice, else the tab row, as from the first row of posters; BACK goes to the tab row.
     */
    private fun endedKey(key: RemoteKey, rtl: Boolean, s: LibraryState): LibraryResult {
        val forward = if (rtl) RemoteKey.LEFT else RemoteKey.RIGHT
        val backward = if (rtl) RemoteKey.RIGHT else RemoteKey.LEFT
        val dir = when (key) { forward -> 1; backward -> -1; else -> 0 }
        if (s.area == LibraryArea.SOURCES) return sourcesKey(key, dir, s)
        val all = EndedButton.entries
        return when {
            dir != 0 -> { _state.value = s.copy(endedFocus = all[(s.endedFocus.ordinal + dir).coerceIn(0, all.lastIndex)]); HANDLED }
            key == RemoteKey.OK -> {
                when (s.endedFocus) {
                    EndedButton.TRY_AGAIN -> retryEnded()
                    EndedButton.SUBSCRIPTIONS -> openSubscriptions()
                }
                HANDLED
            }
            key == RemoteKey.UP -> if (s.chips) { _state.value = s.copy(area = LibraryArea.SOURCES).chipOn(s.source); HANDLED } else toTabs()
            key == RemoteKey.BACK || key == RemoteKey.ESCAPE -> toTabs()
            else -> LibraryResult(key in KEPT || key in MOVES)
        }
    }

    /** Try again on State-expired: once the refresh is done the chips and rows are read again. */
    private fun retryEnded() {
        val s = _state.value
        val source = s.ended ?: return
        if (source.id in s.retrying) return
        _state.value = s.copy(retrying = s.retrying + source.id)
        scope.launch {
            try {
                runCatching { data.retry(source) }
            } finally {
                _state.update { it.copy(retrying = it.retrying - source.id) }
            }
            reload()
        }
    }

    /** A subscription's refresh has finished, here or elsewhere: an ended one, or one back, shows so. */
    fun statusChanged() = refresh()

    private fun sourcesKey(key: RemoteKey, dir: Int, s: LibraryState): LibraryResult = when {
        dir != 0 -> { _state.value = s.chipOn((s.sourceFocus + dir).coerceIn(0, s.sources.lastIndex)); HANDLED }
        key == RemoteKey.OK -> { pick(s.sourceFocus); HANDLED }
        key == RemoteKey.DOWN -> { _state.value = s.copy(area = LibraryArea.ROWS).chipOn(s.source); HANDLED }
        key == RemoteKey.UP || key == RemoteKey.BACK || key == RemoteKey.ESCAPE -> toTabs()
        else -> LibraryResult(key in KEPT || key in MOVES)
    }

    private fun rowsKey(key: RemoteKey, dir: Int, step: Int, s: LibraryState): LibraryResult = when {
        dir != 0 -> { s.shown.firstOrNull()?.let { focusItem(it, it.focus + dir * step) }; HANDLED }
        key == RemoteKey.DOWN -> { focusRow(s.row + step); HANDLED }
        // Up from the first row: the chips when there is a choice of subscription, else the tab row.
        key == RemoteKey.UP -> when {
            s.row > 0 -> { focusRow(s.row - step); HANDLED }
            s.chips -> { _state.value = s.copy(area = LibraryArea.SOURCES).chipOn(s.source); HANDLED }
            else -> toTabs()
        }
        key in PAGE_DOWN_KEYS -> { focusRow(s.row + VISIBLE_ROWS); HANDLED }
        key in PAGE_UP_KEYS -> { focusRow(s.row - VISIBLE_ROWS); HANDLED }
        key == RemoteKey.OK -> { openFocused(); HANDLED }
        key == RemoteKey.BACK || key == RemoteKey.ESCAPE -> toTabs()
        key == RemoteKey.MENU -> HANDLED
        else -> NOT_HANDLED
    }

    /** OK on a poster: the title opens ([opens]); one that cannot be opened yet says so. */
    private fun openFocused() {
        // Its poster has not come (its page could not be read): asked for again now, not opened.
        val title = _state.value.hero ?: return show()
        if (opens(title)) return
        laterJob?.cancel()
        _state.update { it.copy(later = true) }
        laterJob = scope.launch {
            delay(LATER_MS)
            _state.update { it.copy(later = false) }
        }
    }

    /** OK on a chip: that subscription's rows, focus on them. */
    private fun pick(i: Int) {
        val s = _state.value
        val source = s.sources.getOrNull(i) ?: return
        if (i == s.source) {
            _state.value = s.copy(area = LibraryArea.ROWS)
            // Another was chosen a moment ago and its rows are still on their way: this choice is the
            // later one, so that one is dropped and the rows on screen are read again in its place.
            if (choosing != null) { choosing = null; reload() }
            return
        }
        choosing = source.id
        reload()
    }

    /** Focus, or the mark of the one in use, on chip [i], and the chips drawn moved to hold it. */
    private fun LibraryState.chipOn(i: Int): LibraryState =
        copy(sourceFocus = i, sourceFirst = LiveController.window(i, sourceFirst, sources.size, VISIBLE_SOURCES))

    private fun place(): Places? {
        val s = _state.value
        return s.sources.getOrNull(s.source)?.let { places.getOrPut(it.id) { Places() } }
    }

    private fun focusRow(i: Int) {
        val s = _state.value
        val r = i.coerceIn(0, s.rows.lastIndex.coerceAtLeast(0))
        if (r == s.row) return
        _state.value = s.copy(row = r)
        show()
    }

    private fun focusItem(row: ShownRow, i: Int) {
        val f = i.coerceIn(0, (row.total - 1).coerceAtLeast(0))
        place()?.at?.put(row.row.key, f to LiveController.window(f, row.first, row.total, VISIBLE_ITEMS))
        show()
    }

    /**
     * Reads the subscriptions and one's rows: the one a chip just picked, else the one on screen, else
     * the one used last, else the one chosen before the restart. What is on screen stays until the
     * read lands, and keys pressed meanwhile are kept: the rows come back with focus on the same row
     * and poster.
     */
    private fun reload() {
        val token = ++loadGen
        loadJob?.cancel()
        loadJob = scope.launch {
            val all = runCatching { data.sources(type) }.getOrNull()
            if (token != loadGen) return@launch
            if (all == null) return@launch failed()
            // Subscriptions with nothing to show are not offered: one still loading, one without films.
            // One its provider has ended stays, to say so (State-expired), whatever it still holds.
            val offered = all.filter { it.count > 0 || it.ended }
            if (offered.isEmpty()) {
                return@launch nothing(if (all.any { !it.loaded }) LibraryStatus.WAITING else LibraryStatus.EMPTY, all.any { it.hidden })
            }
            val before = _state.value
            // A state with nothing on it (empty, failed) has no subscriptions, so none is "on screen".
            val onScreen = before.sources.getOrNull(before.source)?.id
            val chosen = choosing
            // With nothing chosen, an ended subscription is not the one landed on while another has titles.
            val at = listOfNotNull(chosen, onScreen, lastSource, remembered())
                .firstNotNullOfOrNull { id -> offered.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
                ?: offered.indexOfFirst { !it.ended }.takeIf { it >= 0 } ?: 0
            if (offered[at].ended) return@launch landEnded(offered, at, picked = offered[at].id == chosen)
            val read = runCatching { data.rows(offered[at], type) }.getOrNull()
            if (token != loadGen) return@launch
            if (read == null) return@launch failed()
            if (read.rows.isEmpty()) return@launch nothing(LibraryStatus.EMPTY, read.hidden)
            land(offered, at, read, picked = offered[at].id == chosen)
        }
    }

    private fun land(offered: List<LibrarySource>, at: Int, read: LibraryRows, picked: Boolean) {
        val s = _state.value
        val source = offered[at]
        val same = s.sources.getOrNull(s.source)?.id == source.id
        val place = places.getOrPut(source.id) { Places() }
        val row = if (same) {
            // The row in focus by name (kept in its place while the rows were off the screen); when it
            // has gone (hidden from the page), the row that took its place.
            val key = s.rows.getOrNull(s.row)?.key ?: place.row
            read.rows.indexOfFirst { it.key == key }.takeIf { it >= 0 } ?: s.row.coerceAtMost(read.rows.lastIndex)
        } else {
            read.rows.indexOfFirst { it.key == place.row }.coerceAtLeast(0)
        }
        val onChips = !picked && s.area == LibraryArea.SOURCES && offered.size >= 2
        val chip = if (onChips) offered.indexOfFirst { it.id == s.sources.getOrNull(s.sourceFocus)?.id }.takeIf { it >= 0 } ?: at else at
        lastSource = source.id
        choosing = null
        // Only a choice is kept for the next start: a subscription landed on while another's catalog
        // was still coming must not replace it.
        if (picked) remember(source.id)
        dropPages()
        _state.value = s.copy(
            status = LibraryStatus.READY, area = if (onChips) LibraryArea.SOURCES else LibraryArea.ROWS,
            sources = offered, source = at, rows = read.rows, row = row, hidden = read.hidden,
        ).chipOn(chip)
        show()
    }

    /**
     * State-expired for the subscription at [at]: its chip stays with the others, focus on Try again
     * (or on its chip, while the chips have focus).
     */
    private fun landEnded(offered: List<LibrarySource>, at: Int, picked: Boolean) {
        val s = _state.value
        val source = offered[at]
        val onChips = !picked && s.area == LibraryArea.SOURCES && offered.size >= 2
        val chip = if (onChips) offered.indexOfFirst { it.id == s.sources.getOrNull(s.sourceFocus)?.id }.takeIf { it >= 0 } ?: at else at
        val same = s.status == LibraryStatus.ENDED && s.sources.getOrNull(s.source)?.id == source.id
        lastSource = source.id
        choosing = null
        if (picked) remember(source.id)
        dropPages()
        laterJob?.cancel()
        _state.value = s.copy(
            status = LibraryStatus.ENDED, area = if (onChips) LibraryArea.SOURCES else LibraryArea.ROWS,
            sources = offered, source = at, rows = emptyList(), row = 0, shown = emptyList(), hidden = false, later = false,
            endedFocus = if (same) s.endedFocus else EndedButton.TRY_AGAIN,
        ).chipOn(chip)
    }

    /** Nothing to draw or to focus: the tab row has focus again if it was here. */
    private fun nothing(status: LibraryStatus, hidden: Boolean) {
        val was = _state.value.active
        choosing = null
        dropPages()
        laterJob?.cancel()
        _state.value = LibraryState(type, status = status, hidden = hidden)
        if (was) lost()
    }

    /** Not read: focus, if it is here, stays for "Try again". */
    private fun failed() {
        dropPages()
        laterJob?.cancel()
        _state.update { LibraryState(type, status = LibraryStatus.FAILED, active = it.active) }
    }

    /** Forgets the loaded pages; reads still on their way are dropped when they land. */
    private fun dropPages() {
        pageGen++
        pageJobs.forEach { it.cancel() }
        pageJobs.clear()
        retryJob?.cancel()
        retryJob = null
        pageFailures = 0
        pages.clear()
        loading.clear()
    }

    /**
     * Draws the row in focus and the rows under it from what is loaded, keeps each row's focus on
     * screen, and reads the pages the screen needs. A row's size is known from the start, so focus
     * moves at once and keys pressed before a page lands are not undone by it.
     */
    private fun show() {
        val s = _state.value
        if (s.status != LibraryStatus.READY) return
        val source = s.sources.getOrNull(s.source) ?: return
        val place = places.getOrPut(source.id) { Places() }
        place.row = s.rows.getOrNull(s.row)?.key
        val wanted = LinkedHashSet<Pair<LibraryRow, Int>>()
        val shown = (s.row until (s.row + VISIBLE_ROWS).coerceAtMost(s.rows.size)).map { r ->
            val row = s.rows[r]
            val (keptFocus, keptFirst) = place.at[row.key] ?: (0 to 0)
            val focus = keptFocus.coerceIn(0, (row.count - 1).coerceAtLeast(0))
            val first = LiveController.window(focus, keptFirst, row.count, VISIBLE_ITEMS)
            // One more than fits: the next poster peeks in at the screen's edge.
            val last = (first + VISIBLE_ITEMS + 1).coerceAtMost(row.count)
            for (i in first until last) wanted += row to i / PAGE
            // The next page early, so a held arrow rarely meets a poster still loading.
            if (last < row.count && (last + PREFETCH) / PAGE != (last - 1) / PAGE) {
                wanted += row to (last + PREFETCH).coerceAtMost(row.count - 1) / PAGE
            }
            ShownRow(row, focus, first, row.count, (first until last).map { cached(row, it) })
        }
        _state.value = s.copy(shown = shown)
        wanted.filter { (row, page) -> (row.key to page).let { it !in pages && it !in loading } }
            .forEach { (row, page) -> loadPage(source, row, page) }
    }

    private fun cached(row: LibraryRow, i: Int): LibraryItem? {
        val k = row.key to i / PAGE
        val page = pages[k] ?: return null
        // Touch: most recently used last, so the oldest page is the one dropped.
        pages.remove(k)
        pages[k] = page
        return page.getOrNull(i % PAGE)
    }

    private fun loadPage(source: LibrarySource, row: LibraryRow, page: Int) {
        val gen = pageGen
        val k = row.key to page
        loading += k
        pageJobs.removeAll { !it.isActive }
        pageJobs += scope.launch {
            val got = runCatching { data.page(source, type, row, page * PAGE, PAGE) }.getOrNull()
            if (gen != pageGen) return@launch
            loading -= k
            // Not read: its places stay empty until it is asked for again, by the next move or by itself.
            if (got == null) return@launch retryLater()
            pageFailures = 0
            pages[k] = got.items
            while (pages.size > KEPT_PAGES) pages.remove(pages.keys.first())
            // The row has changed size since its rows were read (a refresh on its way will read them again).
            if (got.total != row.count) {
                _state.update { s -> s.copy(rows = s.rows.map { if (it.key == row.key) it.copy(count = got.total) else it }) }
            }
            show()
        }
    }

    /**
     * Asks again for the pages the screen is missing, after a wait that doubles up to about half a
     * minute: a row with one film has no other poster to move to, so it cannot wait for a key.
     */
    private fun retryLater() {
        if (retryJob?.isActive == true) return
        val gen = pageGen
        val wait = RETRY_MS shl pageFailures.coerceAtMost(MAX_RETRY_DOUBLINGS)
        pageFailures++
        retryJob = scope.launch {
            delay(wait)
            retryJob = null
            if (gen == pageGen) show()
        }
    }

    // Touch and accessibility actions (ADR-035).

    /** A touch on a poster: [rowOnScreen] counts from the row in focus, [index] along its row. */
    fun choose(rowOnScreen: Int, index: Int) {
        val s = _state.value
        if (s.status != LibraryStatus.READY) return
        val row = s.shown.getOrNull(rowOnScreen) ?: return
        _state.value = s.copy(active = true, area = LibraryArea.ROWS, row = s.row + rowOnScreen)
        focusItem(row, index)
        openFocused()
    }

    /** A touch on a subscription's chip. */
    fun chooseSource(i: Int) {
        val s = _state.value
        if ((s.status != LibraryStatus.READY && s.status != LibraryStatus.ENDED) || i !in s.sources.indices) return
        _state.value = s.copy(active = true, area = LibraryArea.SOURCES).chipOn(i)
        pick(i)
    }

    /** A touch on State-expired's Try again or Subscriptions. */
    fun chooseEnded(button: EndedButton) {
        val s = _state.value
        if (s.status != LibraryStatus.ENDED) return
        _state.value = s.copy(active = true, area = LibraryArea.ROWS, endedFocus = button)
        when (button) {
            EndedButton.TRY_AGAIN -> retryEnded()
            EndedButton.SUBSCRIPTIONS -> openSubscriptions()
        }
    }

    /** A touch on "Try again". */
    fun retry() {
        val s = _state.value
        if (s.status != LibraryStatus.FAILED) return
        _state.value = s.copy(active = true)
        reload()
    }

    companion object {
        /** The subscriptions whose catalog came, loaded again or went between two readings of when each last loaded. */
        fun changed(before: Map<String, Long>, after: Map<String, Long>): Set<String> =
            (before.keys + after.keys).filterTo(HashSet()) { before[it] != after[it] }

        private val CONTINUE_KEY = LibraryRow(LibraryRowKind.CONTINUE, "", 0).key
        const val PAGE = 50
        const val KEPT_PAGES = 6
        const val PREFETCH = 10
        /** Rows of posters on screen under the hero. */
        const val VISIBLE_ROWS = 2
        /** Whole posters across a row; one more is drawn, cut by the screen's edge. */
        const val VISIBLE_ITEMS = 7
        const val LATER_MS = 4_000L
        /** Chips drawn at once: three of the longest allowed fit across the screen at font scale 1.3. */
        const val VISIBLE_SOURCES = 3
        /** The first wait before a page that could not be read is asked for again. */
        const val RETRY_MS = 2_000L
        private const val MAX_RETRY_DOUBLINGS = 4
        private val PAGE_DOWN_KEYS = setOf(RemoteKey.CHANNEL_DOWN, RemoteKey.PAGE_DOWN)
        private val PAGE_UP_KEYS = setOf(RemoteKey.CHANNEL_UP, RemoteKey.PAGE_UP)
        private val MOVES = setOf(RemoteKey.UP, RemoteKey.DOWN, RemoteKey.LEFT, RemoteKey.RIGHT) + PAGE_DOWN_KEYS + PAGE_UP_KEYS
        /** Keys the tab takes, so their repeats are swallowed rather than passed on. */
        private val KEPT = setOf(RemoteKey.OK, RemoteKey.BACK, RemoteKey.ESCAPE, RemoteKey.MENU)
        private val HANDLED = LibraryResult(true)
        private val NOT_HANDLED = LibraryResult(false)
    }
}
