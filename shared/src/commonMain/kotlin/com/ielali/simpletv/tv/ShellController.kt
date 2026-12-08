package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.TvMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Full mode's sections, in the tab row's order: Settings is its last item (ADR-036). */
enum class Tab { LIVE, GUIDE, FILMS, SERIES, SEARCH, SETTINGS }

/** Where focus is: the tab row, or the open tab's content. */
enum class ShellFocus { TABS, CONTENT }

/**
 * Settings' sections, top to bottom (board Settings, M7): the TV mode (M3) and hidden categories (M4),
 * and from M7 subscriptions, language, the PIN, the setup page and About. Which are there depends on
 * what the shell was given ([ShellController.settingsItems]).
 */
enum class SettingsItem { SUBSCRIPTIONS, LANGUAGE, TV_MODE, PIN, SETUP_PAGE, HIDDEN_CATEGORIES, ABOUT }

/** The TV mode dialog (board Mode): the focused card, and whether Simple waits for a second OK. */
data class ModeDialog(val focused: TvMode, val confirming: Boolean = false, val failed: Boolean = false)

data class ShellState(
    val tab: Tab = Tab.LIVE,
    val focus: ShellFocus = ShellFocus.TABS,
    val settingsItem: SettingsItem = SettingsItem.TV_MODE,
    val modeDialog: ModeDialog? = null,
)

enum class ShellAction {
    /** BACK on Live TV's tab: Telly leaves for the TV's home, as an ordinary app does (F5, Q1). */
    EXIT,
    /** The household chose Simple mode and confirmed it. No PIN: Simple mode only takes away (S6). */
    SWITCH_TO_SIMPLE,
}

data class ShellResult(val handled: Boolean, val action: ShellAction? = null)

/**
 * Full mode's shell (M3): the tab row, Settings with the TV mode, and BACK at the top level (Q1:
 * content → tab row, another tab → Live TV, Live TV → leave Telly). Pure: the screen draws [state]
 * and sends every remote key here; [ShellResult.handled] false lets the system have it.
 */
class ShellController(
    /** Live TV's content (slice 4); without it the tab says "later", as the other tabs do. */
    private val live: LiveController? = null,
    /** The PIN pad that shows hidden categories (M4); without it Settings has only the TV mode. */
    private val pad: PinPad? = null,
    private val reveal: HiddenReveal? = null,
    /** Search (M4); without it the tab says "later". */
    private val search: SearchController? = null,
    /** Films and Series (M5); without them the tabs say "later". */
    private val films: LibraryController? = null,
    private val series: LibraryController? = null,
    /** A film's details, and the film playing full screen (M5 slice 2); without them a film says "later". */
    private val details: FilmDetailsController? = null,
    private val film: FilmPlayerController? = null,
    /** A series' seasons and episodes (M5 slice 4); its episodes play in [film]. */
    private val seriesDetails: SeriesController? = null,
    /** The Guide (M6); without it the tab says "later". Plays through [live]'s player. */
    private val guide: GuideController? = null,
    /** Typing on the TV (M7): Add subscription's form; without it Subscriptions has no Add subscription. */
    private val form: TvForm? = null,
    /** Settings' lists and the setup page (M7 slice 4); without them Settings has only the TV mode and hidden categories. */
    val settings: SettingsController? = null,
    /** A film's trailer full screen over its details (M7b slice 5); without it the details offer none. */
    private val trailer: TrailerController? = null,
) {
    /** Settings' sections, top to bottom: focus lands on the first. */
    val settingsItems: List<SettingsItem> = buildList {
        if (settings != null && form != null) add(SettingsItem.SUBSCRIPTIONS)
        if (settings != null) add(SettingsItem.LANGUAGE)
        add(SettingsItem.TV_MODE)
        if (settings != null && pad?.canChange == true) add(SettingsItem.PIN)
        if (settings != null) add(SettingsItem.SETUP_PAGE)
        if (pad != null && reveal != null) add(SettingsItem.HIDDEN_CATEGORIES)
        if (settings != null) add(SettingsItem.ABOUT)
    }

    private val _state = MutableStateFlow(ShellState(settingsItem = settingsItems.first()))
    val state: StateFlow<ShellState> = _state.asStateFlow()

    /** Full screen was opened from Search: its BACK returns to Search, not to Live TV. */
    private var fromSearch = false

    init {
        // Live TV's channel options offer "Open in guide" when Full mode has the Guide (M6, Q7).
        if (live != null && guide != null) live.openInGuide = ::openGuide
        // State-expired's Subscriptions (M7b): Settings, on its Subscriptions section.
        live?.openSubscriptions = ::openSubscriptions
        films?.openSubscriptions = ::openSubscriptions
        series?.openSubscriptions = ::openSubscriptions
        // Films or Series lost everything it could focus (its categories hidden from the page while
        // focus was in its rows): the tab row has focus again.
        films?.lost = { contentLost(Tab.FILMS) }
        series?.lost = { contentLost(Tab.SERIES) }
        // OK on a film's poster or search result opens its details over Films or Search, which stay
        // as they are underneath: BACK returns to that poster or result.
        films?.opens = ::openTitle
        series?.opens = ::openTitle
        search?.opens = { openTitle(it.toTitle()) }
        // The film playing turned out to be one that is not played now (Q8), or may no longer be
        // shown (F4): it stops. So does an episode, for its series.
        details?.locked = { film?.close(); trailer?.close() }
        // Watch on YouTube hands the trailer off only while its title may be played (F4).
        trailer?.mayHandOff = {
            val d = details?.state?.value
            d != null && d.film == trailer?.state?.value?.film && !d.locked && !d.unsure
        }
        details?.gone = { film?.close(); trailer?.close() }
        seriesDetails?.locked = { film?.close() }
        seriesDetails?.gone = { film?.close() }
        // An episode ended: the next one of its series plays after "Next" (plan Q5).
        if (seriesDetails != null) film?.nextOf = seriesDetails::next
    }

    /**
     * A film's details or the film itself cover the shell: nothing under them takes a key or a touch.
     * So it is while a film just asked for is still being checked (F4), before its details show.
     */
    private val covered: Boolean
        get() = details?.state?.value != null || details?.opening == true || film?.state?.value != null || seriesOpen ||
            trailer?.state?.value != null

    /** A series' screen is open, or a series asked for is still being checked. */
    private val seriesOpen: Boolean get() = seriesDetails != null && (seriesDetails.state.value != null || seriesDetails.details.value != null || seriesDetails.opening)

    /** Opens [title]: a film's details or a series' screen; false for one this shell cannot open. */
    private fun openTitle(title: LibraryItem): Boolean {
        val opener: (LibraryItem) -> Unit = when (title.type) {
            CatalogType.FILM -> details?.let { it::open }
            CatalogType.SERIES -> seriesDetails?.let { it::open }
            else -> null
        } ?: return false
        // A number typed just before would tune a moment later, full screen over the details.
        live?.player?.cancelDigits()
        opener(title)
        return true
    }

    private fun closeTitles() { trailer?.close(); film?.close(); details?.close(); seriesDetails?.close() }

    /** What OK (or a touch) on a details button asked for: the film, or its trailer. */
    private fun play(r: FilmDetailsResult) {
        r.play?.let { playFilm(it, r.fromMs) }
        val id = r.trailer ?: return
        val of = r.trailerOf ?: return
        if (trailer == null || trailer.state.value != null || film?.state?.value != null) return
        live?.player?.cancelDigits()
        trailer.open(of, id)
    }

    private fun playFilm(title: LibraryItem, fromMs: Long) {
        if (film == null || film.state.value != null) return
        live?.player?.cancelDigits()
        film.open(title, fromMs)
    }

    /**
     * A film's details, or the film playing over them, have every key. A number closes both and tunes
     * My channels (F3), also when they were opened from Search, where a number would otherwise type.
     */
    private fun onTitleKey(key: RemoteKey?, s: ShellState, repeat: Boolean, rtl: Boolean): ShellResult {
        if (live != null && key?.digit != null) {
            if (repeat) return HANDLED
            closeTitles()
            return tune(key, s)
        }
        // BACK over the film or its trailer closes it: its details are still open underneath.
        if (film != null && film.state.value != null) return ShellResult(film.onKey(key, repeat).handled)
        if (trailer != null && trailer.state.value != null) return ShellResult(trailer.onKey(key, repeat).handled)
        val r = (if (seriesOpen) seriesDetails?.onKey(key, repeat, rtl) else details?.onKey(key, repeat, rtl)) ?: return NOT_HANDLED
        play(r)
        return ShellResult(r.handled)
    }

    /** "Open in guide" chosen in Live TV's options: the Guide's tab, focus in it, on [ch] in [place]'s list. */
    private fun openGuide(ch: LiveChannel, place: Place) {
        val guide = guide ?: return
        leaveLibraries()
        _state.value = _state.value.copy(tab = Tab.GUIDE, focus = ShellFocus.CONTENT, modeDialog = null)
        guide.openAt(place, ch)
    }

    /** Live TV takes focus and the number [key], and plays that channel of My channels full screen (F3, Q2). */
    private fun tune(key: RemoteKey, s: ShellState): ShellResult {
        val live = live ?: return NOT_HANDLED
        leaveLibraries()
        guide?.hide()
        settings?.close()
        live.enter()
        _state.value = s.copy(tab = Tab.LIVE, focus = ShellFocus.CONTENT, modeDialog = null)
        return ShellResult(live.onKey(key, rtl = false).handled)
    }

    private fun library(tab: Tab): LibraryController? = when (tab) {
        Tab.FILMS -> films
        Tab.SERIES -> series
        else -> null
    }

    private fun contentLost(tab: Tab) {
        val s = _state.value
        if (s.tab == tab && s.focus == ShellFocus.CONTENT) _state.value = s.copy(focus = ShellFocus.TABS)
    }

    /** Focus is going somewhere other than Films' or Series' rows. */
    private fun leaveLibraries() { films?.leave(); series?.leave() }

    /**
     * [rtl]: the TV reads right to left, so the arrows mirror. [repeat]: the key is held and this is
     * an auto-repeat; only the arrows act on it, so holding OK cannot pass the Simple confirmation
     * and holding BACK cannot run all the way out of Telly.
     */
    fun onKey(key: RemoteKey?, rtl: Boolean, repeat: Boolean = false): ShellResult {
        // Another key while OK is down (BACK closing the PIN pad...): that OK's release does nothing,
        // so it cannot act on whatever screen the other key opened.
        if (okDown && !okActed && key != RemoteKey.OK) okActed = true
        var s = _state.value
        // The PIN pad has every key while it is open: number keys type, and tune nothing (ADR-036).
        if (pad != null && pad.isOpen) return ShellResult(pad.onKey(key, repeat))
        // A form typed on the TV covers the shell and has every named key: numbers tune nothing (F1).
        if (form != null && form.hasKeys) return ShellResult(form.onKey(key, repeat))
        if (covered) return onTitleKey(key, s, repeat, rtl)
        if (live?.player?.state?.value == null) fromSearch = false
        // Full screen from Search: up and down move through the live results; BACK returns to Search.
        if (live != null && fromSearch) {
            if (s.tab != Tab.SEARCH || s.focus != ShellFocus.CONTENT || s.modeDialog != null) {
                _state.value = s.copy(tab = Tab.SEARCH, focus = ShellFocus.CONTENT, modeDialog = null)
            }
            // Options over the video have the keys while open (a number closes them and tunes).
            if (key != null && live.editor.isOpen && live.editor.onKey(key, repeat)) return HANDLED
            val r = live.player.onKey(key, repeat, rtl)
            r.closed?.let { fromSearch = false; search?.returnTo(it.channel.key) }
            return ShellResult(r.handled)
        }
        // Full screen from the Guide: up and down move through the Guide's list; BACK returns to the
        // Guide on the channel then playing. A number tuned meanwhile drops the origin, and Live TV
        // has full screen from then on (Q8).
        if (live != null && guide != null && live.player.state.value?.origin == PlayOrigin.GUIDE) {
            if (s.tab != Tab.GUIDE || s.focus != ShellFocus.CONTENT || s.modeDialog != null) {
                leaveLibraries()
                _state.value = s.copy(tab = Tab.GUIDE, focus = ShellFocus.CONTENT, modeDialog = null)
            }
            if (key != null && live.editor.isOpen && live.editor.onKey(key, repeat)) return HANDLED
            val r = live.player.onKey(key, repeat, rtl)
            r.closed?.let(guide::returnTo)
            return ShellResult(r.handled)
        }
        // Full screen has every key, wherever focus was when it opened (a number typed just before UP
        // took focus to the tab row tunes a moment later): BACK must close it, never leave Telly.
        if (live != null && live.player.state.value != null) {
            if (s.tab != Tab.LIVE || s.focus != ShellFocus.CONTENT || s.modeDialog != null) {
                leaveLibraries()
                s = s.copy(tab = Tab.LIVE, focus = ShellFocus.CONTENT, modeDialog = null)
                _state.value = s
            }
            return ShellResult(live.onKey(key, rtl, repeat).handled)
        }
        // Live TV's content takes every key, repeats included: channel up/down page its lists while held.
        if (live != null && s.modeDialog == null && s.focus == ShellFocus.CONTENT && s.tab == Tab.LIVE) {
            val r = live.onKey(key, rtl, repeat)
            if (r.toTabs) _state.value = s.copy(focus = ShellFocus.TABS)
            return ShellResult(r.handled)
        }
        // Search's content takes every key: number keys type there and tune nothing.
        if (search != null && s.modeDialog == null && s.focus == ShellFocus.CONTENT && s.tab == Tab.SEARCH) {
            val r = search.onKey(key, rtl, repeat)
            if (r.toTabs) _state.value = s.copy(focus = ShellFocus.TABS)
            playFromSearch(r)
            return ShellResult(r.handled)
        }
        // A number on the Search tab's own tab types there too: Search shows its grid, and tunes nothing.
        if (search != null && s.modeDialog == null && s.tab == Tab.SEARCH && key?.digit != null) {
            if (repeat) return HANDLED
            search.enter(rtl)
            _state.value = s.copy(focus = ShellFocus.CONTENT)
            return ShellResult(search.onKey(key, rtl).handled)
        }
        // The Guide's content takes every key but a number, which goes to Live TV as from any tab (Q8):
        // digits typed there are confirmed or dropped there too.
        if (guide != null && s.modeDialog == null && s.focus == ShellFocus.CONTENT && s.tab == Tab.GUIDE && key?.digit == null) {
            val r = guide.onKey(key, rtl, repeat)
            if (r.toTabs) _state.value = s.copy(focus = ShellFocus.TABS)
            return ShellResult(r.handled)
        }
        // A number from anywhere else in Full mode (the tab row, another tab) tunes My channels too
        // (F3, Q2): Live TV takes focus and the number, and plays the channel full screen. The TV mode
        // dialog has no typing, so a number closes it too.
        if (live != null && key?.digit != null) {
            if (repeat) return HANDLED
            return tune(key, s)
        }
        // Films' and Series' rows take every other key, repeats included: a held arrow speeds up there.
        library(s.tab)?.takeIf { s.modeDialog == null && s.focus == ShellFocus.CONTENT }?.let { lib ->
            val r = lib.onKey(key, rtl, repeat)
            if (r.toTabs) _state.value = s.copy(focus = ShellFocus.TABS)
            return ShellResult(r.handled)
        }
        if (repeat && key !in ARROWS) return if (key == null) NOT_HANDLED else ShellResult(onKeyDryRun(key, s))
        s.modeDialog?.let { return onDialogKey(key, it, rtl) }
        return when (s.focus) {
            ShellFocus.TABS -> onTabKey(key, s, rtl)
            ShellFocus.CONTENT -> onContentKey(key, s, rtl)
        }
    }

    private fun onTabKey(key: RemoteKey?, s: ShellState, rtl: Boolean): ShellResult {
        val next = if (rtl) RemoteKey.LEFT else RemoteKey.RIGHT
        val previous = if (rtl) RemoteKey.RIGHT else RemoteKey.LEFT
        val tabs = Tab.entries
        return when (key) {
            next -> { move(tabs[(s.tab.ordinal + 1).coerceAtMost(tabs.lastIndex)]); HANDLED }
            previous -> { move(tabs[(s.tab.ordinal - 1).coerceAtLeast(0)]); HANDLED }
            RemoteKey.DOWN, RemoteKey.OK -> {
                val lib = library(s.tab)
                if (lib != null) {
                    // Nothing to focus while it loads, or with no films: focus stays on the tab row.
                    if (lib.enter()) _state.value = s.copy(focus = ShellFocus.CONTENT)
                } else if (hasContent(s.tab)) {
                    if (s.tab == Tab.LIVE) live?.enter()
                    if (s.tab == Tab.SEARCH) search?.enter(rtl)
                    if (s.tab == Tab.GUIDE) guide?.enter()
                    _state.value = s.copy(focus = ShellFocus.CONTENT)
                }
                HANDLED
            }
            RemoteKey.UP -> HANDLED
            RemoteKey.BACK, RemoteKey.ESCAPE ->
                if (s.tab != Tab.LIVE) { move(Tab.LIVE); HANDLED } else ShellResult(true, ShellAction.EXIT)
            else -> NOT_HANDLED
        }
    }

    private fun onContentKey(key: RemoteKey?, s: ShellState, rtl: Boolean): ShellResult {
        // A section's list, or the setup page's confirmation, has the keys while open.
        if (settings != null && s.tab == Tab.SETTINGS && settings.isOpen) {
            val r = settings.onKey(key, rtl)
            if (r.action == SettingsAction.ADD_SUBSCRIPTION) openForm()
            return ShellResult(r.handled)
        }
        val i = settingsItems.indexOf(s.settingsItem).coerceAtLeast(0)
        val toEnd = if (rtl) RemoteKey.LEFT else RemoteKey.RIGHT
        return when (key) {
            // Up from Settings' top row, or BACK, goes back to the tab row.
            RemoteKey.UP -> {
                settings?.close()
                _state.value = if (i > 0) s.copy(settingsItem = settingsItems[i - 1]) else s.copy(focus = ShellFocus.TABS)
                HANDLED
            }
            RemoteKey.BACK, RemoteKey.ESCAPE -> { settings?.close(); _state.value = s.copy(focus = ShellFocus.TABS); HANDLED }
            RemoteKey.DOWN -> { settings?.close(); _state.value = s.copy(settingsItem = settingsItems[(i + 1).coerceAtMost(settingsItems.lastIndex)]); HANDLED }
            RemoteKey.OK -> { if (s.tab == Tab.SETTINGS) openItem(s.settingsItem, s); HANDLED }
            // Toward the end side: into the section's list, where it has one.
            toEnd -> { if (s.tab == Tab.SETTINGS) settings?.enter(s.settingsItem); HANDLED }
            RemoteKey.LEFT, RemoteKey.RIGHT -> HANDLED
            else -> NOT_HANDLED
        }
    }

    /**
     * OK on a Settings section. Subscriptions and Language: focus into their list. Hidden categories:
     * the PIN pad while they are hidden; once shown, OK hides them again, which needs no PIN. PIN:
     * the pad, to change it (Q7). Setup page: off after a confirmation, or on at once (Q6).
     */
    private fun openItem(item: SettingsItem, s: ShellState) {
        when (item) {
            SettingsItem.TV_MODE -> _state.value = s.copy(modeDialog = ModeDialog(focused = TvMode.FULL))
            SettingsItem.SUBSCRIPTIONS, SettingsItem.LANGUAGE -> settings?.enter(item)
            SettingsItem.HIDDEN_CATEGORIES -> if (reveal?.shown?.value == true) reveal.hide() else {
                // A number typed just before would tune a moment later, full screen over the pad.
                live?.player?.cancelDigits()
                pad?.open()
            }
            SettingsItem.PIN -> {
                live?.player?.cancelDigits()
                pad?.openChange()
            }
            SettingsItem.SETUP_PAGE -> settings?.page()
            SettingsItem.ABOUT -> Unit
        }
    }

    /** Add subscription's form (slice 3), over Settings; BACK returns to Subscriptions' list. */
    private fun openForm() {
        live?.player?.cancelDigits()
        form?.open(FormKind.ADD_SUBSCRIPTION)
    }

    /** The dialog keeps every named key while it is open; two cards, Full first. */
    private fun onDialogKey(key: RemoteKey?, d: ModeDialog, rtl: Boolean): ShellResult {
        val s = _state.value
        val toSimple = if (rtl) RemoteKey.LEFT else RemoteKey.RIGHT
        val toFull = if (rtl) RemoteKey.RIGHT else RemoteKey.LEFT
        return when (key) {
            null -> NOT_HANDLED
            // Pressing toward the card already focused changes nothing (a Simple confirmation stays).
            toSimple -> { if (d.focused != TvMode.SIMPLE) _state.value = s.copy(modeDialog = ModeDialog(TvMode.SIMPLE)); HANDLED }
            toFull -> { if (d.focused != TvMode.FULL) _state.value = s.copy(modeDialog = ModeDialog(TvMode.FULL)); HANDLED }
            RemoteKey.OK -> when {
                d.focused == TvMode.FULL -> { _state.value = s.copy(modeDialog = null); HANDLED }
                !d.confirming -> { _state.value = s.copy(modeDialog = d.copy(confirming = true)); HANDLED }
                else -> { _state.value = s.copy(modeDialog = null); ShellResult(true, ShellAction.SWITCH_TO_SIMPLE) }
            }
            RemoteKey.BACK, RemoteKey.ESCAPE -> {
                _state.value = s.copy(modeDialog = if (d.confirming) d.copy(confirming = false) else null)
                HANDLED
            }
            else -> HANDLED
        }
    }

    /** OK is down and has not acted yet, or has (a long press). */
    private var okDown = false
    private var okActed = false

    /**
     * OK pressed (ADR-039). Full mode's OK acts on release, so that holding it can mean MENU on remotes
     * without one, like the Kogan's: [onOkHeld] at the platform's long press, [onOkUp] on release.
     */
    fun onOkDown(): Boolean {
        // While the filter's field, or a form's, is open OK is the field's and the system keyboard's.
        if (form?.typing == true || (live?.editingFilter == true && _state.value.tab == Tab.LIVE && _state.value.focus == ShellFocus.CONTENT && form?.hasKeys != true)) {
            okDown = false
            return false
        }
        okDown = true
        okActed = false
        return true
    }

    /** The platform cancelled the press (focus left the window mid-press): its release does nothing. */
    fun onOkCancel(): Boolean { val had = okDown; okDown = false; return had }

    /**
     * OK held past the long-press time: a channel's options where MENU opens them, else plain OK, once.
     * Later repeats are swallowed, so holding OK cannot pass the Simple confirmation.
     */
    fun onOkHeld(rtl: Boolean): ShellResult {
        if (!okDown) return NOT_HANDLED
        if (okActed) return HANDLED
        okActed = true
        if (openOptionsByHold()) return HANDLED
        return onKey(RemoteKey.OK, rtl)
    }

    /** OK let go: OK, unless the hold already acted. */
    fun onOkUp(rtl: Boolean): ShellResult {
        if (!okDown) return NOT_HANDLED
        okDown = false
        if (okActed) return HANDLED
        okActed = true
        return onKey(RemoteKey.OK, rtl)
    }

    /** MENU where Live TV's content would open a channel's options, or a film's tracks; whether they opened. */
    private fun openOptionsByHold(): Boolean {
        if (form?.hasKeys == true) return false
        // Over a playing film: its subtitles and soundtrack (plan Q6).
        if (pad?.isOpen != true && film?.state?.value != null) return film.openTracks()
        // Over a channel full screen, from whichever tab: its options (board Options, M7b).
        if (live != null && pad?.isOpen != true && live.player.state.value != null) {
            if (live.editor.isOpen || live.player.miniList.isOpen) return false
            return live.player.openOptions()
        }
        val s = _state.value
        // The Guide's focused channel (ADR-039: the Kogan's remote has no MENU).
        if (guide != null && live != null && s.tab == Tab.GUIDE && s.focus == ShellFocus.CONTENT && s.modeDialog == null) {
            if (pad?.isOpen == true || live.player.state.value != null || live.editor.isOpen) return false
            return guide.openOptions()
        }
        if (live == null || pad?.isOpen == true || fromSearch || live.player.state.value != null) return false
        if (s.modeDialog != null || s.tab != Tab.LIVE || s.focus != ShellFocus.CONTENT) return false
        val edit = live.editor.state.value
        if (edit.options != null || edit.reorder != null) return false
        live.onKey(RemoteKey.MENU, rtl = false)
        return live.editor.state.value.options != null
    }

    /** Whether [key] is one the shell would take, without acting on it (for a held key's repeats). */
    private fun onKeyDryRun(key: RemoteKey, s: ShellState): Boolean =
        s.modeDialog != null || key in setOf(RemoteKey.OK, RemoteKey.BACK, RemoteKey.ESCAPE) ||
            // A Settings list or the confirmation takes every named key, held ones too.
            (s.tab == Tab.SETTINGS && s.focus == ShellFocus.CONTENT && settings?.isOpen == true)

    /** Full mode opens again (after Simple mode): on Live TV, the tab row focused, no dialog. */
    fun reset() {
        _state.value = ShellState(settingsItem = settingsItems.first()); fromSearch = false; okDown = false
        closeTitles()
        form?.close()
        settings?.close()
        pad?.close(); live?.reset(); search?.reset(); films?.reset(); series?.reset(); guide?.reset()
    }

    /** The switch to Simple did not save: the dialog comes back on Simple, saying so. */
    fun switchFailed() {
        _state.value = _state.value.copy(modeDialog = ModeDialog(TvMode.SIMPLE, failed = true))
    }

    // Touch and accessibility actions (ADR-035): what a tap, or TalkBack's activate, does.

    /** A touch on a button in a film's details: 0 Resume (or Play), 1 Start over. */
    fun tapPlay(button: Int = 0) {
        if (trailer?.state?.value != null) return
        val r = details?.tapButton(button) ?: return
        play(r)
    }

    /** A touch on a series' button (Resume, Play or Try again), or [episode] of the chosen season. */
    fun tapSeries(episode: Int? = null) {
        val c = seriesDetails ?: return
        if (film?.state?.value != null) return
        val r = if (episode == null) c.tapButton() else c.tapEpisode(episode)
        r.play?.let { playFilm(it, r.fromMs) }
    }

    /** A touch on a series' season chip [i]. */
    fun tapSeason(i: Int) { if (film?.state?.value == null) seriesDetails?.tapSeason(i) }

    /** A touch on Search's [i]-th result: a live one plays full screen, a film opens its details; BACK returns to Search. */
    fun tapSearchResult(i: Int) {
        val s = _state.value
        if (search == null || s.tab != Tab.SEARCH || s.modeDialog != null || pad?.isOpen == true || covered) return
        _state.value = s.copy(focus = ShellFocus.CONTENT)
        playFromSearch(search.tapResult(i))
    }

    private fun playFromSearch(r: SearchResult) {
        val (ch, place) = r.play ?: return
        if (live != null) { fromSearch = true; live.play(ch, place) }
    }

    /** Opens [tab]; focus stays on the tab row, as after moving to it with the arrows. */
    fun selectTab(tab: Tab) { if (_state.value.modeDialog == null && pad?.isOpen != true && form?.hasKeys != true && !covered) move(tab) }

    /**
     * A touch in Films or Series, while it is the open tab: [act] is what was touched (a poster, a
     * subscription's chip, Try again), and focus follows it into the rows.
     */
    fun touchLibrary(tab: Tab, act: LibraryController.() -> Unit) {
        val lib = library(tab) ?: return
        val s = _state.value
        if (s.tab != tab || s.modeDialog != null || pad?.isOpen == true || live?.player?.state?.value != null || covered) return
        lib.act()
        if (lib.state.value.active) _state.value = _state.value.copy(focus = ShellFocus.CONTENT)
    }

    /** A tap or TalkBack's activate in Live TV's content puts focus there. */
    fun focusLive() {
        val s = _state.value
        if (live == null || s.modeDialog != null || pad?.isOpen == true || covered) return
        if (s.tab != Tab.LIVE || s.focus != ShellFocus.CONTENT) live.enter()
        leaveLibraries()
        _state.value = s.copy(tab = Tab.LIVE, focus = ShellFocus.CONTENT)
    }

    /** Settings with focus in Subscriptions' list (State-expired's button), else on its first section. */
    private fun openSubscriptions() {
        if (SettingsItem.SUBSCRIPTIONS in settingsItems) return openSettingsItem(SettingsItem.SUBSCRIPTIONS)
        if (_state.value.modeDialog != null || pad?.isOpen == true || covered) return
        leaveLibraries()
        _state.value = ShellState(tab = Tab.SETTINGS, focus = ShellFocus.CONTENT, settingsItem = settingsItems.first())
    }

    /** Opens a Settings section (a tap): as OK on it does. */
    fun openSettingsItem(item: SettingsItem) {
        if (item !in settingsItems || _state.value.modeDialog != null || pad?.isOpen == true || form?.hasKeys == true || covered) return
        val s = ShellState(tab = Tab.SETTINGS, focus = ShellFocus.CONTENT, settingsItem = item)
        leaveLibraries()
        settings?.close()
        _state.value = s
        openItem(item, s)
    }

    /** A tap on [i] of a Settings section's list (Add subscription, a language). */
    fun tapSettingsList(item: SettingsItem, i: Int) {
        val c = settings ?: return
        if (item !in settingsItems || _state.value.modeDialog != null || pad?.isOpen == true || form?.hasKeys == true || covered) return
        leaveLibraries()
        _state.value = ShellState(tab = Tab.SETTINGS, focus = ShellFocus.CONTENT, settingsItem = item)
        if (c.tap(item, i).action == SettingsAction.ADD_SUBSCRIPTION) openForm()
    }

    /** A mode card chosen directly: Full closes the dialog, Simple asks for the same confirmation. */
    fun chooseMode(mode: TvMode): ShellResult {
        val d = _state.value.modeDialog ?: return NOT_HANDLED
        _state.value = _state.value.copy(modeDialog = d.copy(focused = mode, confirming = mode == TvMode.SIMPLE && d.confirming, failed = false))
        return onKey(RemoteKey.OK, rtl = false)
    }

    private fun move(tab: Tab) {
        leaveLibraries()
        if (tab == Tab.GUIDE) guide?.open() else guide?.hide()
        // Settings is left as it opens: no list or confirmation, and on its first section when next opened.
        settings?.close()
        val s = _state.value
        val item = if (tab == Tab.SETTINGS && s.tab != Tab.SETTINGS) settingsItems.first() else s.settingsItem
        _state.value = s.copy(tab = tab, focus = ShellFocus.TABS, settingsItem = item)
        // Films and Series read their rows as the tab is chosen, and again each time it is.
        library(tab)?.open()
    }

    /** Tabs with something to focus besides Films and Series: Settings, Live TV, Search and the Guide. */
    private fun hasContent(tab: Tab) = tab == Tab.SETTINGS || (tab == Tab.LIVE && live != null) || (tab == Tab.SEARCH && search != null) ||
        (tab == Tab.GUIDE && guide != null)

    private companion object {
        val ARROWS = setOf(RemoteKey.UP, RemoteKey.DOWN, RemoteKey.LEFT, RemoteKey.RIGHT)
        val HANDLED = ShellResult(true)
        val NOT_HANDLED = ShellResult(false)
    }
}
