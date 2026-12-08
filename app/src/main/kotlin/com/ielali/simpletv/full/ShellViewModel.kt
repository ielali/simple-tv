package com.ielali.simpletv.full

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ielali.simpletv.SimpleTvApp
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.data.ModeRules
import com.ielali.simpletv.data.RefreshJoin
import com.ielali.simpletv.data.NowNext
import com.ielali.simpletv.data.TvLanguage
import com.ielali.simpletv.data.TvMode
import com.ielali.simpletv.tv.FilmDetailsController
import com.ielali.simpletv.tv.FirstRunController
import com.ielali.simpletv.tv.FirstRunHost
import com.ielali.simpletv.tv.FormKind
import com.ielali.simpletv.tv.PinChange
import com.ielali.simpletv.tv.RunStep
import com.ielali.simpletv.tv.FilmPlayerController
import com.ielali.simpletv.tv.GuideController
import com.ielali.simpletv.tv.LibraryController
import com.ielali.simpletv.tv.LibraryItem
import com.ielali.simpletv.tv.LiveChannel
import com.ielali.simpletv.tv.LiveController
import com.ielali.simpletv.tv.PinPad
import com.ielali.simpletv.tv.SearchController
import com.ielali.simpletv.tv.SeriesController
import com.ielali.simpletv.tv.SettingsController
import com.ielali.simpletv.tv.ShellController
import com.ielali.simpletv.tv.TrailerController
import com.ielali.simpletv.tv.StatusWatch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps Full mode's shell (the open tab, focus, the TV mode dialog) and Live TV across a language
 * change's recreation.
 */
class ShellViewModel(app: Application) : AndroidViewModel(app) {
    private val tv = app as SimpleTvApp

    val catalog = LiveCatalog(
        lineup = { tv.channels.current().channels },
        save = tv.channels::update,
        providers = tv.providers,
        catalogs = tv.catalogs,
        logo = { ch -> tv.logos.found.value[ch.id]?.takeIf { !it.off }?.url },
        choices = { tv.settings.current().categoryChoices },
        revealed = { tv.reveal.shown.value },
        places = { tv.watch.current() },
        adultLocked = { provider, type, id -> adultLocked() && tv.meta.cached(provider, type, id)?.adult == true },
        refresh = ::refreshNow,
        nextRefresh = { tv.catalog.nextRefresh() },
    )
    val live = LiveController(viewModelScope, catalog)

    /** YouTube channels full screen (M7b slice 4): their own player, apart from Simple mode's channel. */
    val youtube = FullYouTubeSession(viewModelScope, live.player) { tv.ytProgress }

    /** The PIN pad that shows hidden categories for the session (F4); tries count with the page's. */
    val pad = PinPad(
        viewModelScope,
        clock = System::currentTimeMillis,
        pinSet = { !tv.secrets.current().pin.isNullOrEmpty() },
        lockedUntil = tv.pinAuth::lockedUntil,
        verify = tv::checkPin,
        // Live TV hears first: the channel on screen as they show was put there without the PIN.
        onUnlock = { live.hiddenShown(); tv.reveal.show() },
        // Settings' PIN (M7 Q7): under the lock the page's PIN changes take.
        change = tv::changePin,
    )

    /** Settings' lists and the setup page (M7 slice 4). */
    val settings = SettingsController(
        viewModelScope,
        language = { tv.settings.current().language },
        // The screen is built again in the new language, as after the page changes it.
        // A write that fails (a full disk) leaves the language as it was; the app stays up.
        setLanguage = { tag -> viewModelScope.launch { runCatching { tv.settings.update { it.copy(language = TvLanguage.normalise(tag)) } } } },
        pageOn = { ModeRules.pageRuns(tv.settings.current()) },
        setPage = tv::setPageFromTv,
    )
    /** Search (M4): every subscription's names, hidden categories left out unless shown. */
    val search = SearchController(viewModelScope, catalog)

    /** Films and Series (M5): one subscription's titles as rows of posters, from the cache database. */
    private val library = LibraryCatalog(
        providers = tv.providers,
        catalogs = tv.catalogs,
        choices = { tv.settings.current().categoryChoices },
        revealed = { tv.reveal.shown.value },
        // Only what the TV already holds: resting on a poster asks the provider for nothing (plan Q2).
        details = { provider, type, id -> tv.meta.cached(provider, type, id) },
        places = { tv.watch.current() },
        adultLocked = ::adultLocked,
        refresh = ::refreshNow,
    )
    /** The subscription each tab was last put on: this TV's own memory, in no backup. */
    private val memory = app.getSharedPreferences("full", Context.MODE_PRIVATE)
    val films = libraryTab(CatalogType.FILM, "films_source")
    val series = libraryTab(CatalogType.SERIES, "series_source")

    /** A film's details and the film playing full screen (M5 slice 2). */
    private val filmCatalog = FilmCatalog(
        providers = tv.providers,
        catalogs = tv.catalogs,
        meta = tv.meta,
        catalog = tv.catalog,
        choices = { tv.settings.current().categoryChoices },
        revealed = { tv.reveal.shown.value },
        hideAdult = { tv.settings.current().hideAdult },
        places = { tv.watch.current() },
    )
    val details = FilmDetailsController(viewModelScope, filmCatalog)
    /** A series' seasons and episodes (M5 slice 4); its episodes play in [film]. */
    val show = SeriesController(viewModelScope, filmCatalog)
    val film = FilmPlayerController(viewModelScope).also { player ->
        // Where the film or episode is, kept every 15 s, at a pause, when it closes or ends, and when
        // Telly leaves (slice 3). Kept in memory at once, written to the file after (WatchStore).
        player.saved = { p ->
            tv.watch.record(p.film.providerId, p.film.type, p.film.itemId, p.positionMs, p.durationMs, p.ended, episode = p.film.episode?.id)
        }
    }
    /** The Guide (M6): My channels across time, from the guide the banner reads. */
    val guide = GuideController(viewModelScope, live, catalog, GuideCatalog(tv.guide), System::currentTimeMillis)
    /** A film's trailer full screen over its details (M7b slice 5): YouTube's player, never the film's. */
    val trailer = TrailerController(viewModelScope)
    /** The trailer's pages: built and let go on the main thread, their reports heard there too. */
    val trailerPages = TrailerPages(
        shown = trailer::pageShown, gone = trailer::pageGone,
        report = { token, state -> viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main) { trailer.report(token, state) } },
    )
    val shell = ShellController(live, pad, tv.reveal, search, films, series, details, film, show, guide = guide, form = tv.tvForm, settings = settings, trailer = trailer)

    /**
     * First run (M7 slice 5), built only on a TV that has not been through it. It lives here, not in
     * the activity, so the language it changes rebuilds the screen and not first run.
     */
    val firstRun: FirstRunController by lazy {
        val saved = tv.settings.current()
        FirstRunController(
            viewModelScope, FirstRunApp(), catalog,
            saved = saved.firstRunStep?.let { s -> RunStep.entries.firstOrNull { it.name == s } },
            mode = saved.firstRunMode,
        ).also { run ->
            run.start()
            // What the phone does meanwhile (a subscription saved, its channels in) moves first run on.
            viewModelScope.launch {
                while (!tv.firstRunDone()) { delay(1_000); run.changed() }
            }
        }
    }

    /** What first run reads from and does to the TV. */
    private inner class FirstRunApp : FirstRunHost {
        override val languages: List<String> = TvLanguage.SUPPORTED.keys.toList()

        /** The TV's language, or until one is chosen the device's, if Telly has it. */
        override fun language(): String = tv.settings.current().language.ifEmpty {
            val device = android.content.res.Resources.getSystem().configuration.locales[0].language
            TvLanguage.normalise(device).ifEmpty { languages.first() }
        }

        override fun setLanguage(tag: String) {
            // The screen is built again in the new language, as after the page changes it.
            viewModelScope.launch { runCatching { tv.settings.update { it.copy(language = TvLanguage.normalise(tag)) } } }
        }

        private fun providers() = tv.providers.current().providers

        override fun subscriptions(): Int = providers().size

        override fun downloadingName(): String? = providers().let { ps -> ps.firstOrNull { tv.catalog.isRunning(it.id) } ?: ps.firstOrNull() }?.name

        override fun downloaded(): Boolean? {
            val ps = providers()
            if (ps.isEmpty()) return null
            val statuses = ps.map { tv.catalogs.status(it.id) }
            return when {
                statuses.any { it.lastGood > 0 } -> true
                ps.any { tv.catalog.isRunning(it.id) } -> null
                statuses.any { it.lastRefresh > 0 } -> false
                // Never tried (a restart cut the first try short): try now rather than wait for the schedule.
                else -> { ps.forEach { tv.catalog.refreshAsync(it.id) }; null }
            }
        }

        override fun retryDownload() { providers().forEach { tv.catalog.refreshAsync(it.id) } }

        override fun hasLineup(): Boolean = tv.channels.current().channels.isNotEmpty()

        override fun pinSet(): Boolean = !tv.secrets.current().pin.isNullOrEmpty()

        override fun openForm() = tv.tvForm.open(FormKind.ADD_SUBSCRIPTION)

        override fun closeForm() { if (tv.tvForm.hasKeys) tv.tvForm.close() }

        override suspend fun save(step: RunStep, mode: TvMode?) {
            // A write that fails only means a restart resumes a step earlier.
            runCatching { tv.settings.update { it.copy(firstRunStep = step.name, firstRunMode = mode) } }
        }

        // A write that fails is the pad's to say (PinNote.FAILED).
        override suspend fun setPin(pin: String): PinChange = tv.setFirstPin(pin)

        override suspend fun finish(mode: TvMode): Boolean = tv.finishFirstRun(mode)
    }

    /** The key of a channel Live TV was asked to play but cannot (gone from the catalog, no address). */
    val unplayable = MutableStateFlow<String?>(null)

    /** Bumped when the guide changes, so now and next are read again. */
    val guideVersion: StateFlow<Int> = tv.guide.version

    /** Places changed while a film played: Films and Search are read again when it closes. */
    private var placesWaiting = false

    init {
        // Typing on the TV (M7): the filter's field opens its phone half, and hears what the phone sends.
        live.form = tv.tvForm
        viewModelScope.launch {
            // A guide was read, or a match changed: the Guide reads its rows' programmes again.
            tv.guide.version.drop(1).collect { guide.guideChanged() }
        }
        // Full mode starts on the channel Simple mode was on.
        live.startOn(tv.tv.current.value?.id)
        viewModelScope.launch {
            tv.channels.channels.map { it.channels }.distinctUntilChanged().collect { live.refreshMine(); guide.refresh() }
        }
        viewModelScope.launch {
            // The page shows or hides a category (F4): the TV's lists follow without a restart.
            tv.settings.settings.map { it.categoryChoices }.distinctUntilChanged().drop(1).collect {
                live.refreshCategories(); search.refresh(); recheckLibrary(); recheckTitles(); guide.visibilityChanged()
            }
        }
        viewModelScope.launch {
            // "Never play adult titles" or the rating country changed on the page: the open film follows.
            // Continue watching and Search's percent follow too: a locked title's place is not shown.
            tv.settings.settings.map { it.hideAdult to it.ratingCountry }.distinctUntilChanged().drop(1).collect {
                recheckTitles(); recheckLibrary(); search.refresh()
            }
        }
        viewModelScope.launch {
            // The PIN shows hidden categories, or they hide again: the lists follow at once.
            tv.reveal.shown.drop(1).collect { shown ->
                // A channel tuned while they were shown leaves the screen now; the lists are read again.
                if (shown) live.hiddenShown() else live.hiddenHid()
                live.refreshCategories()
                // The Guide gives up what it read under the old rules at once (F4).
                guide.visibilityChanged()
                search.refresh()
                // More to show: the rows fill in place. Less: what was shown leaves the screen first.
                if (shown) refreshLibrary() else recheckLibrary()
                // A film or series from a hidden category, or one marked adult, closes or loses Play with them.
                recheckTitles()
            }
        }
        viewModelScope.launch {
            // A film's place was kept: its details say so at once. Continue watching and Search's
            // results are read again once, when no film plays: at once, or as the film closes. A film
            // closed without a change of place leaves them, and their focus, as they were.
            tv.watch.file.drop(1).collect {
                details.placeChanged()
                show.placeChanged()
                if (film.state.value == null) placesChanged() else placesWaiting = true
            }
        }
        viewModelScope.launch {
            // The film has closed: its last place is already in memory (WatchStore), so Continue
            // watching and Search show it however long the file takes to write.
            film.state.map { it != null }.distinctUntilChanged().drop(1).collect { open ->
                if (!open && placesWaiting) placesChanged()
            }
        }
        viewModelScope.launch {
            // TMDB has marked a title adult, or taken the mark off (Q8): the film open locks (its player
            // stops) or unlocks, and where titles stopped hides or shows. Nothing changes on screen while
            // the PIN shows hidden categories: their end reads the lists again.
            tv.meta.adultMarks.drop(1).collect {
                if (!tv.settings.current().hideAdult) return@collect
                recheckTitles()
                if (adultLocked()) { recheckLibrary(); search.refresh() }
            }
        }
        viewModelScope.launch {
            // A refresh has ended, well or not, here or on the page (M7b): Sources' cards, the offline
            // bar and State-expired say what is so now, and so do Films and Series.
            StatusWatch.follow(tv.catalogs.statuses, live, films, series)
        }
        viewModelScope.launch {
            // A catalog has come, or a subscription has gone: Films and Series read their rows again.
            // The subscription on screen clears first: a refresh may have moved a title it shows
            // into a hidden category (F4).
            var last: Map<String, Long>? = null
            tv.catalogs.loadedAt.collect { now ->
                last?.let { before ->
                    val ids = LibraryController.changed(before, now)
                    films.catalogChanged(ids)
                    series.catalogChanged(ids)
                    // Search reads every subscription: a result on screen may have left, or moved into a
                    // hidden category (F4). Focus returns to the result it was on if that one is still there.
                    if (ids.isNotEmpty()) search.refresh()
                    // The Guide's category may have lost a channel, or one moved into a hidden category.
                    // Live TV's checks also close the options or full screen of a channel now hidden,
                    // opened from the Guide as from anywhere.
                    if (ids.isNotEmpty()) { live.refreshCategories(); guide.visibilityChanged() }
                    // The film open, or being opened, may have left its subscription or moved into a hidden category.
                    if (details.target?.providerId in ids) details.recheck()
                    if (show.target?.providerId in ids) show.recheck()
                }
                last = now
            }
        }
    }

    private fun libraryTab(type: CatalogType, key: String) = LibraryController(
        viewModelScope, library, type,
        remembered = { memory.getString(key, null) },
        remember = { memory.edit { putString(key, it) } },
    )

    /**
     * The film to play, read with its address now that Play was pressed; null when the TV may not play
     * it (gone, hidden, marked adult while such titles are not played).
     */
    suspend fun playable(film: LibraryItem): Channel? = filmCatalog.playable(film)

    private fun refreshLibrary() { films.refresh(); series.refresh() }

    /** Try again on the TV (M7b): a refresh of [providerId] now, or the one already running, to its end. */
    private suspend fun refreshNow(providerId: String) =
        RefreshJoin.refreshOrJoin(running = { tv.catalog.isRunning(providerId) }, refresh = { tv.catalog.refresh(providerId) })

    private fun placesChanged() {
        placesWaiting = false
        films.watchedChanged()
        series.watchedChanged()
        search.refresh()
    }

    /** What may be shown or played has changed: the film or series open is checked again. */
    fun recheckTitles() { details.recheck(); show.recheck() }

    /** Titles TMDB marks adult are not played now: "never play adult titles" is on and hidden ones are not shown (Q8). */
    private fun adultLocked(): Boolean = tv.settings.current().hideAdult && !tv.reveal.shown.value

    /** What may be shown has changed (F4): nothing read under the old rule stays on screen. */
    private fun recheckLibrary() { films.visibilityChanged(); series.visibilityChanged() }

    /** Now and next for a My channels entry; other channels have none in M3 (the guide grid is M6). */
    fun nowNext(ch: LiveChannel?): NowNext? {
        val id = ch?.lineupId ?: return null
        val lineup: Channel = tv.channels.current().channels.firstOrNull { it.id == id } ?: return null
        return tv.guide.nowNext(lineup)
    }

    /** Asks the provider for a lineup channel's now and next when what the TV has is old. */
    fun touchGuide(ch: LiveChannel?) {
        val id = ch?.lineupId ?: return
        val lineup = tv.channels.current().channels.firstOrNull { it.id == id } ?: return
        viewModelScope.launch { runCatching { tv.guide.touch(lineup) } }
    }
}
