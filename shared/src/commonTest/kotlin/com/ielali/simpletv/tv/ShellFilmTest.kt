package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.Episode
import com.ielali.simpletv.data.WatchPlace
import com.ielali.simpletv.player.PlaybackState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The shell with a film's details and the film player in it (M5 slice 2): what opens them, BACK, numbers. */
@OptIn(ExperimentalCoroutinesApi::class)
class ShellFilmTest {

    /** My channels 1 to 3, and a search that finds a film and a series. */
    private class Channels : LiveData, SearchData {
        private val mine = (1..3).map { LiveChannel("m$it", "Mine $it", number = it, lineupId = "l$it") }
        private val hits = listOf(
            SearchHit("item:sub:9", CatalogType.FILM, "Orbit One", year = "2021", logo = "poster-9", providerId = "sub", itemId = "9", minutes = 98, score = 6.8),
            SearchHit("item:sub:s1", CatalogType.SERIES, "Orbit Show", providerId = "sub", itemId = "s1"),
        )
        override suspend fun mine() = mine
        override suspend fun sources() = listOf(LiveSource("mine", SourceKind.MINE, "My channels", 3))
        override suspend fun categories(source: LiveSource) = listOf(LiveCategory("mine", "", 3, CategoryKind.MINE))
        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int) =
            LivePage(3, offset, mine.drop(offset).take(limit))
        override suspend fun counts(query: String) = hits.groupingBy { it.type }.eachCount()
        override suspend fun find(query: String, type: CatalogType?, offset: Int, limit: Int): SearchPage {
            val found = hits.filter { type == null || it.type == type }
            return SearchPage(found.size, found.drop(offset).take(limit))
        }
    }

    /** One subscription, two rows of twenty titles each. */
    private object Titles : LibraryData {
        override suspend fun sources(type: CatalogType) = listOf(LibrarySource("sub", "Sub", 40))
        override suspend fun rows(source: LibrarySource, type: CatalogType) =
            LibraryRows(listOf("One", "Two").map { LibraryRow(LibraryRowKind.CATEGORY, it, 20) }, hidden = false)
        override suspend fun page(source: LibrarySource, type: CatalogType, row: LibraryRow, offset: Int, limit: Int) =
            LibraryPage(row.count, offset, (offset until (offset + limit).coerceAtMost(row.count)).map {
                LibraryItem("${type.name}:${row.id}:$it", type, source.id, "${row.id}-$it", "${row.id} $it")
            })
    }

    private class Details : FilmDetailsData {
        var shown = true
        var fetched: FilmInfo? = null
        var hold = false
        var holdShown = false
        val waiting = mutableListOf<Continuation<Unit>>()
        var hiddenShown = false
        /** The provider's own details, heard before the call ends (with TMDB's). */
        var early: FilmInfo? = null
        override suspend fun shown(film: LibraryItem): Boolean {
            if (holdShown) suspendCoroutine<Unit> { waiting += it }
            return shown
        }
        override fun hiddenShown() = hiddenShown
        /** What the TV holds about the film: what a recheck reads. */
        var held: FilmInfo? = null
        override suspend fun held(film: LibraryItem): FilmInfo? = held
        override suspend fun fetch(film: LibraryItem, early: suspend (FilmInfo) -> Unit): FilmInfo? {
            this.early?.let { early(it) }
            // Not cancellable, as a network call that has left is not.
            if (hold) suspendCoroutine<Unit> { waiting += it }
            return fetched
        }
        override fun adultLocked() = true
        var place: WatchPlace? = null
        override fun place(film: LibraryItem) = place
    }

    /** Every series has S1 E1–E2 and S2 E1. */
    private class Shows : SeriesData {
        var shown = true
        var hiddenShown = false
        override suspend fun shown(film: LibraryItem) = shown
        override fun hiddenShown() = hiddenShown
        override suspend fun held(film: LibraryItem): FilmInfo? = null
        override suspend fun fetch(film: LibraryItem, early: suspend (FilmInfo) -> Unit): FilmInfo? = null
        override fun adultLocked() = true
        override suspend fun storedEpisodes(series: LibraryItem) = listOf(Episode("e1", 1, 1), Episode("e2", 1, 2), Episode("e3", 2, 1))
        override suspend fun fetchEpisodes(series: LibraryItem): List<Episode>? = null
        override fun episodePlaces(series: LibraryItem) = emptyMap<String, WatchPlace>()
    }

    private class Rig(
        val shell: ShellController, val live: LiveController, val films: LibraryController, val series: LibraryController,
        val search: SearchController, val details: FilmDetailsController, val film: FilmPlayerController, val data: Details,
        val show: SeriesController, val shows: Shows, val trailer: TrailerController,
    )

    private fun TestScope.rig(): Rig {
        val channels = Channels()
        val live = LiveController(backgroundScope, channels)
        live.refreshMine(); runCurrent()
        val films = LibraryController(backgroundScope, Titles, CatalogType.FILM)
        val series = LibraryController(backgroundScope, Titles, CatalogType.SERIES)
        val search = SearchController(backgroundScope, channels)
        val data = Details()
        val details = FilmDetailsController(backgroundScope, data)
        val film = FilmPlayerController(backgroundScope)
        val shows = Shows()
        val show = SeriesController(backgroundScope, shows)
        val trailer = TrailerController(backgroundScope)
        val shell = ShellController(live, search = search, films = films, series = series, details = details, film = film, seriesDetails = show, trailer = trailer)
        return Rig(shell, live, films, series, search, details, film, data, show, shows, trailer)
    }

    private fun ShellController.press(vararg keys: RemoteKey, repeat: Boolean = false): ShellResult =
        keys.map { onKey(it, rtl = false, repeat = repeat) }.last()

    private val Rig.tab get() = shell.state.value.tab
    private val Rig.focus get() = shell.state.value.focus
    private val Rig.open get() = details.state.value
    private val Rig.playing get() = film.state.value

    /** Films, focus on the first poster. */
    private fun TestScope.onPoster(): Rig = rig().also {
        it.shell.press(RemoteKey.RIGHT, RemoteKey.RIGHT)
        runCurrent()
        it.shell.press(RemoteKey.DOWN)
    }

    /** The first film's details, open. */
    private fun TestScope.onDetails(): Rig = onPoster().also { it.shell.press(RemoteKey.OK); runCurrent() }

    /** The first film, playing full screen. */
    private fun TestScope.onFilm(): Rig = onDetails().also { it.shell.press(RemoteKey.OK); runCurrent() }

    /** Search, "or" typed, focus on its first result (a film; the second is a series). */
    private fun TestScope.onResults(): Rig = rig().also { r ->
        repeat(Tab.SEARCH.ordinal) { r.shell.press(RemoteKey.RIGHT) }
        r.shell.press(RemoteKey.DOWN)
        // The number keys would type digits: the letters by touch on the grid.
        val rows = r.search.state.value.rows
        "or".forEach { c -> val row = rows.indexOfFirst { k -> k.any { it.text == c.toString() } }; r.search.tapKey(row, rows[row].indexOfFirst { it.text == c.toString() }) }
        advanceTimeBy(SearchController.PAUSE_MS + 1); runCurrent()
        while (r.search.state.value.area == SearchArea.KEYS) r.shell.press(RemoteKey.RIGHT)
        assertEquals(SearchArea.RESULTS, r.search.state.value.area)
    }

    @Test fun `OK on a poster opens its details`() = runTest {
        val r = onPoster()
        r.shell.press(RemoteKey.OK)
        runCurrent()
        assertEquals("One 0", r.open?.film?.name)
        assertNull(r.playing)
        // It opened: the screen does not say "later" any more.
        assertFalse(r.films.state.value.later)
        assertEquals(Tab.FILMS, r.tab)
    }

    @Test fun `BACK from the details returns to the poster they were opened from`() = runTest {
        val r = onPoster()
        r.shell.press(RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.OK)
        runCurrent()
        assertEquals("One 2", r.open?.film?.name)
        assertNull(r.shell.press(RemoteKey.BACK).action)
        assertNull(r.open)
        assertEquals(Tab.FILMS, r.tab)
        assertEquals(ShellFocus.CONTENT, r.focus)
        assertTrue(r.films.state.value.active)
        assertEquals(2, r.films.state.value.shown.first().focus)
        assertEquals("One 2", r.films.state.value.hero?.name)
    }

    @Test fun `the details keep the keys from the rows under them`() = runTest {
        val r = onDetails()
        for (k in listOf(RemoteKey.RIGHT, RemoteKey.DOWN, RemoteKey.UP, RemoteKey.UP, RemoteKey.LEFT, RemoteKey.MENU, RemoteKey.CHANNEL_DOWN)) {
            assertTrue(r.shell.press(k).handled)
            assertTrue(r.shell.press(k, repeat = true).handled)
        }
        assertEquals("One 0", r.open?.film?.name)
        r.shell.press(RemoteKey.BACK)
        assertEquals(ShellFocus.CONTENT, r.focus)
        assertEquals(0, r.films.state.value.row)
        assertEquals(0, r.films.state.value.shown.first().focus)
    }

    @Test fun `OK on Play plays the film and BACK returns to its details then to the poster`() = runTest {
        val r = onDetails()
        r.shell.press(RemoteKey.OK)
        assertEquals("One 0", r.playing?.film?.name)
        assertEquals(FilmStage.LOADING, r.playing?.stage)
        assertNull(r.shell.press(RemoteKey.BACK).action)
        assertNull(r.playing)
        assertEquals("One 0", r.open?.film?.name)
        assertNull(r.shell.press(RemoteKey.BACK).action)
        assertNull(r.open)
        assertEquals(Tab.FILMS, r.tab)
        assertEquals(ShellFocus.CONTENT, r.focus)
    }

    @Test fun `OK over the film pauses it and opens nothing`() = runTest {
        val r = onFilm()
        val session = r.playing?.session
        r.film.onStream(r.playing?.film?.playKey, PlaybackState.PLAYING)
        r.shell.press(RemoteKey.OK)
        assertEquals(FilmStage.PAUSED, r.playing?.stage)
        assertEquals(session, r.playing?.session)
        // The arrows skip in the film and move nothing under it.
        r.shell.press(RemoteKey.RIGHT, RemoteKey.DOWN)
        assertEquals(0, r.films.state.value.row)
        assertEquals(0, r.films.state.value.shown.first().focus)
    }

    @Test fun `the end of the film returns to its details`() = runTest {
        val r = onFilm()
        r.film.onEnded(r.playing?.film?.playKey)
        assertNull(r.playing)
        assertEquals("One 0", r.open?.film?.name)
        // OK plays it again, from the start.
        r.shell.press(RemoteKey.OK)
        assertEquals(0L, r.playing?.startMs)
    }

    @Test fun `a number over the film closes it and its details and tunes My channels`() = runTest {
        val r = onFilm()
        assertTrue(r.shell.press(RemoteKey.DIGIT_2).handled)
        assertNull(r.playing)
        assertNull(r.open)
        assertEquals(Tab.LIVE, r.tab)
        assertEquals(ShellFocus.CONTENT, r.focus)
        assertFalse(r.films.state.value.active)
        assertEquals("2", r.live.player.digits.value)
        r.shell.press(RemoteKey.OK)
        runCurrent()
        assertEquals("m2", r.live.player.state.value?.channel?.key)
    }

    @Test fun `a number over the details closes them and tunes My channels`() = runTest {
        val r = onDetails()
        r.shell.press(RemoteKey.DIGIT_3)
        assertNull(r.open)
        assertEquals(Tab.LIVE, r.tab)
        assertEquals("3", r.live.player.digits.value)
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertEquals("m3", r.live.player.state.value?.channel?.key)
    }

    @Test fun `a held number over the film does nothing more`() = runTest {
        val r = onFilm()
        assertTrue(r.shell.press(RemoteKey.DIGIT_2, repeat = true).handled)
        assertNotNull(r.playing)
        assertEquals("", r.live.player.digits.value)
    }

    @Test fun `Search opens a films details and BACK returns to the result`() = runTest {
        val r = onResults()
        r.shell.press(RemoteKey.OK)
        runCurrent()
        val film = assertNotNull(r.open).film
        assertEquals("Orbit One", film.name)
        assertEquals(CatalogType.FILM, film.type)
        assertEquals("sub", film.providerId)
        assertEquals("9", film.itemId)
        assertEquals("poster-9", film.poster)
        assertEquals(2021, film.year)
        // The catalog's length and score come with the result, as they do with a poster.
        assertEquals(98, film.minutes)
        assertEquals(6.8, film.score)
        assertFalse(r.search.state.value.later)
        // It plays from there too, and BACK steps back the same way.
        r.shell.press(RemoteKey.OK)
        assertEquals("item:film:sub:9", r.playing?.film?.playKey)
        r.shell.press(RemoteKey.BACK, RemoteKey.BACK)
        assertNull(r.playing)
        assertNull(r.open)
        assertEquals(Tab.SEARCH, r.tab)
        assertEquals(ShellFocus.CONTENT, r.focus)
        assertEquals(SearchArea.RESULTS, r.search.state.value.area)
        assertEquals("Orbit One", r.search.state.value.results[r.search.state.value.result].name)
        assertEquals("or", r.search.state.value.query)
    }

    @Test fun `BACK returns to the result when the results were read again under its details`() = runTest {
        val r = onResults()
        r.shell.press(RemoteKey.OK)
        runCurrent()
        assertNotNull(r.open)
        // A catalog comes, or the page shows a category, while the details are open.
        r.search.refresh()
        runCurrent()
        r.shell.press(RemoteKey.BACK)
        assertNull(r.open)
        assertEquals(SearchArea.RESULTS, r.search.state.value.area)
        assertEquals("Orbit One", r.search.state.value.results[r.search.state.value.result].name)
    }

    @Test fun `a result left on screen for a film that may not be shown opens nothing`() = runTest {
        val r = onResults()
        // Its category was hidden after the results were read (F4).
        r.data.shown = false
        r.shell.press(RemoteKey.OK)
        assertNull(r.open)
        runCurrent()
        assertNull(r.open)
        assertNull(r.playing)
        assertFalse(r.details.opening)
        // Search has its keys again.
        r.shell.press(RemoteKey.DOWN)
        assertEquals(1, r.search.state.value.result)
    }

    @Test fun `while a film is being checked the screen under it takes no key`() = runTest {
        val r = onPoster()
        val before = r.films.state.value
        r.data.holdShown = true
        r.shell.press(RemoteKey.OK)
        runCurrent()
        assertNull(r.open)
        assertTrue(r.details.opening)
        // The arrows do not move through the rows underneath, and OK opens nothing twice.
        assertTrue(r.shell.press(RemoteKey.RIGHT, RemoteKey.DOWN, RemoteKey.OK).handled)
        assertEquals(before, r.films.state.value)
        assertEquals(1, r.data.waiting.size)
        // Volume and the like still reach the TV (A1).
        assertFalse(r.shell.onKey(null, rtl = false).handled)
        // BACK calls it off: the poster has the keys again, and the late answer opens nothing.
        r.shell.press(RemoteKey.BACK)
        assertFalse(r.details.opening)
        r.data.waiting.single().resume(Unit)
        runCurrent()
        assertNull(r.open)
        assertEquals(Tab.FILMS, r.tab)
        r.shell.press(RemoteKey.RIGHT)
        assertTrue(before != r.films.state.value)
    }

    @Test fun `a number while a film is being checked calls it off and tunes My channels`() = runTest {
        val r = onPoster()
        r.data.holdShown = true
        r.shell.press(RemoteKey.OK)
        runCurrent()
        r.shell.press(RemoteKey.DIGIT_2)
        assertFalse(r.details.opening)
        assertEquals(Tab.LIVE, r.tab)
        assertEquals("2", r.live.player.digits.value)
        r.data.waiting.single().resume(Unit)
        runCurrent()
        assertNull(r.open)
    }

    @Test fun `a number over details opened from Search tunes and types nothing`() = runTest {
        val r = onResults()
        r.shell.press(RemoteKey.OK)
        runCurrent()
        r.shell.press(RemoteKey.DIGIT_3)
        assertNull(r.open)
        assertEquals(Tab.LIVE, r.tab)
        assertEquals("3", r.live.player.digits.value)
        assertEquals("or", r.search.state.value.query)
    }

    @Test fun `a touch on a film result opens its details`() = runTest {
        val r = onResults()
        r.shell.tapSearchResult(0)
        runCurrent()
        assertEquals("Orbit One", r.open?.film?.name)
        // Nothing under the details can be touched.
        r.shell.tapSearchResult(1)
        assertFalse(r.search.state.value.later)
        assertEquals(0, r.search.state.value.result)
    }

    @Test fun `a series opens from Search and BACK returns to the result`() = runTest {
        val r = onResults()
        r.shell.press(RemoteKey.DOWN, RemoteKey.OK)
        runCurrent()
        assertNull(r.open)
        assertFalse(r.search.state.value.later)
        assertEquals("Orbit Show", r.show.state.value?.series?.name)
        r.shell.press(RemoteKey.BACK)
        assertNull(r.show.state.value)
        assertEquals(Tab.SEARCH, r.tab)
        assertEquals(SearchArea.RESULTS, r.search.state.value.area)
        assertEquals("Orbit Show", r.search.state.value.results[r.search.state.value.result].name)
    }

    /** The Series tab, the first series open. */
    private fun TestScope.onSeries(): Rig = rig().also { s ->
        s.shell.press(RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.RIGHT)
        runCurrent()
        s.shell.press(RemoteKey.DOWN, RemoteKey.OK)
        runCurrent()
    }

    @Test fun `OK on a series poster opens it and BACK returns to the poster`() = runTest {
        val s = onSeries()
        assertEquals(Tab.SERIES, s.tab)
        assertFalse(s.series.state.value.later)
        assertEquals("One 0", s.show.state.value?.series?.name)
        assertEquals(SeriesStatus.READY, s.show.state.value?.status)
        // The rows under it take no key.
        s.shell.press(RemoteKey.DOWN, RemoteKey.RIGHT)
        assertEquals(0, s.series.state.value.shown.first().focus)
        s.shell.press(RemoteKey.BACK)
        assertNull(s.show.state.value)
        assertEquals(ShellFocus.CONTENT, s.focus)
        assertTrue(s.series.state.value.active)
    }

    @Test fun `an episode plays over its series then the next one and BACK returns to the series`() = runTest {
        val s = onSeries()
        s.shell.press(RemoteKey.OK)
        assertEquals("e1", s.playing?.film?.episode?.id)
        s.film.onStream(s.playing?.film?.playKey, PlaybackState.PLAYING)
        s.film.onEnded(s.playing?.film?.playKey)
        assertEquals(FilmStage.NEXT, s.playing?.stage)
        assertEquals("e2", s.playing?.next?.episode?.id)
        s.shell.press(RemoteKey.OK)
        assertEquals("e2", s.playing?.film?.episode?.id)
        s.film.onEnded(s.playing?.film?.playKey)
        // Across seasons too.
        advanceTimeBy(FilmPlayerController.NEXT_MS + 1)
        assertEquals("e3", s.playing?.film?.episode?.id)
        s.film.onEnded(s.playing?.film?.playKey)
        // After the last, back to the series.
        assertNull(s.playing)
        assertNotNull(s.show.state.value)
        s.shell.press(RemoteKey.OK)
        s.shell.press(RemoteKey.BACK)
        assertNull(s.playing)
        assertEquals("One 0", s.show.state.value?.series?.name)
    }

    @Test fun `a number over an episode closes it and its series and tunes My channels`() = runTest {
        val s = onSeries()
        s.shell.press(RemoteKey.OK)
        s.shell.press(RemoteKey.DIGIT_2)
        assertNull(s.playing)
        assertNull(s.show.state.value)
        assertEquals(Tab.LIVE, s.tab)
        assertEquals("2", s.live.player.digits.value)
    }

    @Test fun `an episode stops when its series may no longer be shown`() = runTest {
        val s = onSeries()
        s.shows.hiddenShown = true
        s.show.recheck(); runCurrent()
        s.shell.press(RemoteKey.OK)
        assertNotNull(s.playing)
        s.shows.hiddenShown = false
        s.show.recheck()
        assertNull(s.playing)
        assertNull(s.show.state.value)
    }

    @Test fun `touches on a series play its button and its episodes`() = runTest {
        val s = onSeries()
        s.shell.tapSeason(1)
        assertEquals(1, s.show.state.value?.season)
        s.shell.tapSeries(0)
        assertEquals("e3", s.playing?.film?.episode?.id)
        s.shell.press(RemoteKey.BACK)
        s.shell.tapSeries()
        assertEquals("e1", s.playing?.film?.episode?.id)
    }

    @Test fun `volume and the like reach the TV over the details and over the film`() = runTest {
        val r = onDetails()
        assertFalse(r.shell.onKey(null, rtl = false).handled)
        assertFalse(r.shell.onKey(RemoteKey.HOME, rtl = false).handled)
        r.shell.press(RemoteKey.OK)
        assertFalse(r.shell.onKey(null, rtl = false).handled)
        assertFalse(r.shell.onKey(RemoteKey.HOME, rtl = false).handled)
        assertNotNull(r.playing)
    }

    @Test fun `a title found to be adult while it plays stops playing`() = runTest {
        val r = onPoster()
        r.data.hold = true
        r.data.fetched = FilmInfo(adult = true)
        r.shell.press(RemoteKey.OK)
        runCurrent()
        // Play does not wait for the details: the film is on its way when they say so.
        r.shell.press(RemoteKey.OK)
        assertNotNull(r.playing)
        r.data.waiting.single().resume(Unit)
        runCurrent()
        assertNull(r.playing)
        assertTrue(assertNotNull(r.open).locked)
        r.shell.press(RemoteKey.OK)
        assertNull(r.playing)
    }

    @Test fun `a film whose category is hidden again closes with its player`() = runTest {
        val r = onFilm()
        r.data.shown = false
        r.details.recheck()
        runCurrent()
        assertNull(r.playing)
        assertNull(r.open)
        assertEquals(Tab.FILMS, r.tab)
    }

    @Test fun `Full mode opening again closes the film and its details`() = runTest {
        val r = onFilm()
        r.shell.reset()
        assertNull(r.playing)
        assertNull(r.open)
        assertEquals(Tab.LIVE, r.tab)
    }

    @Test fun `a touch on a poster opens its details and nothing under them can be touched`() = runTest {
        val r = rig()
        r.shell.press(RemoteKey.RIGHT, RemoteKey.RIGHT)
        runCurrent()
        r.shell.touchLibrary(Tab.FILMS) { choose(0, 3) }
        runCurrent()
        assertEquals("One 3", r.open?.film?.name)
        r.shell.touchLibrary(Tab.FILMS) { choose(1, 0) }
        runCurrent()
        assertEquals("One 3", r.open?.film?.name)
        assertEquals(0, r.films.state.value.row)
        r.shell.selectTab(Tab.SETTINGS)
        r.shell.openSettingsItem(SettingsItem.TV_MODE)
        r.shell.focusLive()
        assertEquals(Tab.FILMS, r.tab)
        assertNull(r.shell.state.value.modeDialog)
    }

    @Test fun `a touch on Play plays and a second one does not start it again`() = runTest {
        val r = onDetails()
        r.shell.tapPlay()
        val session = assertNotNull(r.playing).session
        r.shell.tapPlay()
        assertEquals(session, r.playing?.session)
    }

    @Test fun `a number typed just before the details opened does not tune over them`() = runTest {
        val r = rig()
        r.shell.press(RemoteKey.DIGIT_2)
        assertEquals("2", r.live.player.digits.value)
        r.shell.selectTab(Tab.FILMS)
        runCurrent()
        r.shell.touchLibrary(Tab.FILMS) { choose(0, 0) }
        runCurrent()
        assertNotNull(r.open)
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertNull(r.live.player.state.value)
        assertNotNull(r.open)
    }

    @Test fun `a held OK on a poster opens the details once and its release plays nothing`() = runTest {
        val r = onPoster()
        assertTrue(r.shell.onOkDown())
        r.shell.onOkHeld(rtl = false)
        runCurrent()
        assertNotNull(r.open)
        r.shell.onOkUp(rtl = false)
        assertNull(r.playing)
        // The next press and release is Play's.
        r.shell.onOkDown()
        r.shell.onOkUp(rtl = false)
        assertNotNull(r.playing)
    }

    @Test fun `Resume plays the film from where it stopped and Start over from the beginning`() = runTest {
        val r = onPoster()
        r.data.place = WatchPlace("", CatalogType.FILM, "", positionMs = 600_000, durationMs = 3_600_000)
        r.shell.press(RemoteKey.OK); runCurrent()
        r.shell.press(RemoteKey.OK); runCurrent()
        assertEquals(600_000L, r.playing?.startMs)
        r.shell.press(RemoteKey.BACK); runCurrent()
        r.shell.press(RemoteKey.RIGHT, RemoteKey.OK); runCurrent()
        assertEquals(0L, r.playing?.startMs)
        r.shell.press(RemoteKey.BACK); runCurrent()
        r.shell.tapPlay(0)
        assertEquals(600_000L, r.playing?.startMs)
    }

    @Test fun `a long OK over the playing film opens its subtitles and soundtrack and does not pause it`() = runTest {
        val r = onFilm()
        val key = r.playing!!.film.playKey
        r.film.onStream(key, PlaybackState.PLAYING)
        r.shell.onOkDown()
        assertTrue(r.shell.onOkHeld(rtl = false).handled)
        assertNotNull(r.playing?.tracks)
        r.shell.onOkUp(rtl = false)
        assertEquals(FilmStage.PLAYING, r.playing?.stage, "the release did not pause it")
        r.shell.press(RemoteKey.BACK)
        assertNull(r.playing?.tracks)
        assertNotNull(r.playing, "BACK closed the panel, not the film")
    }

    @Test fun `a long OK while the film loads is plain OK`() = runTest {
        val r = onFilm()
        r.shell.onOkDown()
        assertTrue(r.shell.onOkHeld(rtl = false).handled)
        assertNull(r.playing?.tracks)
        assertEquals(FilmStage.LOADING, r.playing?.stage)
    }

    // Trailer (M7b slice 5): full screen over the details, never the film's player.

    /** The first film's details, open, with a trailer; focus on Trailer. */
    private fun TestScope.onTrailerButton(): Rig = onPoster().also {
        it.data.fetched = FilmInfo(trailer = "dQw4w9WgXcQ")
        it.shell.press(RemoteKey.OK); runCurrent()
        it.shell.press(RemoteKey.RIGHT)
        assertEquals(1, it.open?.button)
    }

    @Test fun `OK on Trailer plays the trailer and not the film`() = runTest {
        val r = onTrailerButton()
        assertTrue(r.shell.press(RemoteKey.OK).handled)
        assertEquals("dQw4w9WgXcQ", r.trailer.state.value?.videoId)
        // The film's player never opened: no place is kept for the film (slice 3's progress).
        assertNull(r.playing)
        assertNotNull(r.open)
        // The trailer has the keys: the details under it do not move.
        r.shell.press(RemoteKey.LEFT)
        assertEquals(1, r.open?.button)
        // A touch on Trailer opens it too.
        r.shell.press(RemoteKey.BACK)
        r.shell.tapPlay(1)
        assertNotNull(r.trailer.state.value)
        assertNull(r.playing)
    }

    @Test fun `BACK from the trailer returns to the details on Trailer`() = runTest {
        val r = onTrailerButton()
        r.shell.press(RemoteKey.OK)
        assertTrue(r.shell.press(RemoteKey.BACK).handled)
        assertNull(r.trailer.state.value)
        assertEquals("One 0", r.open?.film?.name)
        assertEquals(1, r.open?.button)
        // BACK again leaves the details for the poster.
        r.shell.press(RemoteKey.BACK)
        assertNull(r.open)
        assertEquals(Tab.FILMS, r.tab)
    }

    @Test fun `a number over the trailer closes it and its details and tunes My channels`() = runTest {
        val r = onTrailerButton()
        r.shell.press(RemoteKey.OK)
        r.shell.press(RemoteKey.DIGIT_2)
        assertNull(r.trailer.state.value)
        assertNull(r.open)
        assertEquals(Tab.LIVE, r.tab)
        assertEquals("2", r.live.player.digits.value)
        advanceTimeBy(PlaybackController.DIGIT_TIMEOUT_MS + 1); runCurrent()
        assertEquals("m2", r.live.player.state.value?.channel?.key)
    }

    @Test fun `no Trailer is offered before TMDB has said whether the film is adult`() = runTest {
        val r = onPoster()
        // The provider's details come with the trailer; TMDB's adult mark comes after.
        r.data.early = FilmInfo(trailer = "dQw4w9WgXcQ")
        r.data.hold = true
        r.data.fetched = FilmInfo(trailer = "dQw4w9WgXcQ", adult = true)
        r.shell.press(RemoteKey.OK); runCurrent()
        r.shell.press(RemoteKey.RIGHT)
        assertEquals(1, r.open?.buttons)
        r.shell.tapPlay(1)
        assertNull(r.trailer.state.value)
        r.data.waiting.toList().forEach { it.resume(Unit) }; runCurrent()
        assertEquals(true, r.open?.locked)
        assertNull(r.open?.trailer)
    }

    @Test fun `a trailer whose film turns out adult closes and never hands off to YouTube`() = runTest {
        val r = onTrailerButton()
        val asked = mutableListOf<String>()
        r.trailer.openApp = { asked += it; true }
        r.shell.press(RemoteKey.OK)
        r.trailer.report(r.trailer.pageShown(), com.ielali.simpletv.youtube.YouTubeReports.STUCK)
        assertEquals(TrailerStage.REFUSED, r.trailer.state.value?.stage)
        // The TV learns the title is adult: the trailer goes with Play, and OK opens nothing.
        r.data.held = FilmInfo(trailer = "dQw4w9WgXcQ", adult = true)
        r.details.recheck(); runCurrent()
        assertNull(r.trailer.state.value)
        assertEquals(true, r.open?.locked)
        r.shell.press(RemoteKey.OK)
        r.trailer.tapWatch()
        assertTrue(asked.isEmpty())
    }

    @Test fun `a touch on Trailer from Play opens it and BACK lands on Trailer`() = runTest {
        val r = onPoster()
        r.data.fetched = FilmInfo(trailer = "dQw4w9WgXcQ")
        r.shell.press(RemoteKey.OK); runCurrent()
        assertEquals(0, r.open?.button)
        r.shell.tapPlay(1)
        assertNotNull(r.trailer.state.value)
        r.shell.press(RemoteKey.BACK)
        assertNull(r.trailer.state.value)
        assertEquals(1, r.open?.button)
    }

    @Test fun `a trailer whose film is hidden meanwhile closes with its details`() = runTest {
        val r = onTrailerButton()
        r.shell.press(RemoteKey.OK)
        r.data.shown = false
        r.details.recheck(); runCurrent()
        assertNull(r.trailer.state.value)
        assertNull(r.open)
    }
}
