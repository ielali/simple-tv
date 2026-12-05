package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.Episode
import com.ielali.simpletv.data.WatchFile
import com.ielali.simpletv.data.WatchPlace
import com.ielali.simpletv.data.WatchProgress
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A series (M5 slice 4, board Series): seasons, episodes, where Play starts, and the next episode. */
@OptIn(ExperimentalCoroutinesApi::class)
class SeriesControllerTest {

    private val show = LibraryItem("item:sub:s:40", CatalogType.SERIES, "sub", "40", "Cedar Hill", year = 2023)
    private val hour = 3_600_000L

    /** Two seasons: S1 E1–E3 and S2 E1–E8. */
    private val two = (1..3).map { Episode("a$it", 1, it, "One $it", minutes = 50) } + (1..8).map { Episode("b$it", 2, it, "Two $it", minutes = 52) }

    private class Fake(var stored: List<Episode> = emptyList(), var fetched: List<Episode>? = null) : SeriesData {
        var shown = true
        var hiddenShown = false
        var adultLocked = true
        var held: FilmInfo? = null
        var fail = false
        var hold = false
        val waiting = mutableListOf<Continuation<Unit>>()
        var fetches = 0
        var watch = WatchFile()

        override suspend fun shown(film: LibraryItem) = shown
        override fun hiddenShown() = hiddenShown
        override suspend fun held(film: LibraryItem) = held
        override suspend fun fetch(film: LibraryItem, early: suspend (FilmInfo) -> Unit): FilmInfo? = null
        override fun adultLocked() = adultLocked
        override fun place(film: LibraryItem): WatchPlace? = WatchProgress.place(watch, film.providerId, CatalogType.SERIES, film.itemId)
        override suspend fun storedEpisodes(series: LibraryItem) = stored
        override suspend fun fetchEpisodes(series: LibraryItem): List<Episode>? {
            fetches++
            if (hold) suspendCoroutine<Unit> { waiting += it }
            if (fail) error("unreachable")
            return fetched?.also { stored = it }
        }
        override fun episodePlaces(series: LibraryItem) = WatchProgress.episodes(watch, series.providerId, series.itemId)

        fun stop(episode: String, at: Long, length: Long = 3_600_000L, now: Long = 1) {
            watch = WatchProgress.record(watch, "sub", CatalogType.SERIES, "40", at, length, now, episode = episode)
        }
    }

    private fun TestScope.opened(data: Fake): SeriesController = SeriesController(backgroundScope, data).also { it.open(show); runCurrent() }
    private val SeriesController.s get() = state.value!!
    private fun SeriesController.press(vararg keys: RemoteKey, rtl: Boolean = false) = keys.map { onKey(it, rtl = rtl) }.last()

    @Test fun `nothing watched lands on Play for the first episode of the first season`() = runTest {
        val c = opened(Fake(two, two))
        assertEquals(SeriesStatus.READY, c.s.status)
        assertEquals(listOf(1, 2), c.s.seasons)
        assertEquals(SeriesFocus.BUTTON, c.s.focus)
        assertEquals(SeriesTarget.Kind.FIRST, c.s.target?.kind)
        assertEquals(0, c.s.season)
        val r = c.press(RemoteKey.OK)
        assertEquals("a1", r.play?.episode?.id)
        assertEquals(0L, r.fromMs)
        assertEquals("Cedar Hill", r.play?.name)
    }

    @Test fun `an episode stopped part way lands on Resume S2 E3 with its season chosen`() = runTest {
        val data = Fake(two, two).apply { stop("b1", hour); stop("b2", hour, now = 2); stop("b3", 734_000, now = 3) }
        val c = opened(data)
        assertEquals(SeriesTarget.Kind.RESUME, c.s.target?.kind)
        assertEquals("b3", c.s.target?.episode?.id)
        assertEquals(1, c.s.season)
        assertEquals(2, c.s.episode)
        assertEquals(listOf("b1", "b2", "b3", "b4", "b5", "b6", "b7", "b8"), c.s.shown.map { it.id })
        // Each episode's mark: watched, stopped with its place, or none (its length shows).
        assertEquals(EpisodeMark.Watched, c.s.mark(two[3]))
        assertEquals(EpisodeMark.Stopped(734_000, 20), c.s.mark(two[5]))
        assertEquals(EpisodeMark.None, c.s.mark(two[6]))
        val r = c.press(RemoteKey.OK)
        assertEquals("b3", r.play?.episode?.id)
        assertEquals(734_000L, r.fromMs)
    }

    @Test fun `after an episode watched to its end Play is the next one even in the next season`() = runTest {
        val data = Fake(two, two).apply { stop("a3", hour) }
        val c = opened(data)
        assertEquals(SeriesTarget.Kind.NEXT, c.s.target?.kind)
        assertEquals("b1", c.s.target?.episode?.id)
        assertEquals(1, c.s.season)
        // The last episode watched: Play starts the series again.
        data.stop("b8", hour, now = 5)
        c.placeChanged()
        assertEquals(SeriesTarget.Kind.FIRST, c.s.target?.kind)
        assertEquals("a1", c.s.target?.episode?.id)
    }

    @Test fun `the next episode is the following one within a season and across seasons and none after the last`() {
        assertEquals("a2", SeriesEpisodes.next(two, "a1")?.id)
        assertEquals("b1", SeriesEpisodes.next(two, "a3")?.id)
        assertNull(SeriesEpisodes.next(two, "b8"))
        assertNull(SeriesEpisodes.next(two, "gone"))
    }

    @Test fun `UP goes to the chips where the arrows change season and the list follows`() = runTest {
        val c = opened(Fake(two, two))
        c.press(RemoteKey.UP)
        assertEquals(SeriesFocus.SEASONS, c.s.focus)
        c.press(RemoteKey.RIGHT)
        assertEquals(1, c.s.season)
        assertEquals(8, c.s.shown.size)
        c.press(RemoteKey.RIGHT)
        assertEquals(1, c.s.season)
        c.press(RemoteKey.LEFT)
        assertEquals(0, c.s.season)
        c.press(RemoteKey.DOWN)
        assertEquals(SeriesFocus.BUTTON, c.s.focus)
    }

    @Test fun `the chips mirror in Arabic`() = runTest {
        val c = opened(Fake(two, two))
        c.press(RemoteKey.UP)
        c.press(RemoteKey.LEFT, rtl = true)
        assertEquals(1, c.s.season)
        c.press(RemoteKey.RIGHT, rtl = true)
        assertEquals(0, c.s.season)
        // The list is on the end side: LEFT reaches it in Arabic, RIGHT returns to the button.
        c.press(RemoteKey.DOWN)
        c.press(RemoteKey.LEFT, rtl = true)
        assertEquals(SeriesFocus.EPISODES, c.s.focus)
        c.press(RemoteKey.RIGHT, rtl = true)
        assertEquals(SeriesFocus.BUTTON, c.s.focus)
    }

    @Test fun `the episode list moves with the arrows and plays the one in focus from its place`() = runTest {
        val data = Fake(two, two).apply { stop("a2", 600_000) }
        val c = opened(data)
        // Landing on Resume S1 E2: the list rests on it.
        assertEquals(1, c.s.episode)
        c.press(RemoteKey.RIGHT)
        assertEquals(SeriesFocus.EPISODES, c.s.focus)
        c.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.DOWN)
        assertEquals(2, c.s.episode)
        assertEquals("a3", c.press(RemoteKey.OK).play?.episode?.id)
        c.press(RemoteKey.UP)
        val r = c.press(RemoteKey.OK)
        assertEquals("a2", r.play?.episode?.id)
        assertEquals(600_000L, r.fromMs)
        // Paging stays inside the season.
        c.press(RemoteKey.CHANNEL_UP)
        assertEquals(0, c.s.episode)
        c.press(RemoteKey.LEFT)
        assertEquals(SeriesFocus.BUTTON, c.s.focus)
    }

    @Test fun `OK on a chip goes to its episodes`() = runTest {
        val c = opened(Fake(two, two))
        c.press(RemoteKey.UP, RemoteKey.RIGHT, RemoteKey.OK)
        assertEquals(SeriesFocus.EPISODES, c.s.focus)
        assertEquals("b1", c.press(RemoteKey.OK).play?.episode?.id)
    }

    @Test fun `episodes the TV holds show at once and the provider is asked once per start`() = runTest {
        val newer = two + Episode("b9", 2, 9, "Two 9")
        val data = Fake(two, newer).apply { hold = true; stop("b3", 734_000) }
        val c = opened(data)
        // Shown from the database while the provider is asked.
        assertEquals(SeriesStatus.READY, c.s.status)
        assertEquals(1, data.fetches)
        c.press(RemoteKey.RIGHT, RemoteKey.DOWN)
        assertEquals("b4", c.s.shown[c.s.episode].id)
        data.waiting.removeAt(0).resume(Unit)
        runCurrent()
        // The new episode is there; the marks and the focus are kept.
        assertEquals(9, c.s.shown.size)
        assertEquals("b4", c.s.shown[c.s.episode].id)
        assertEquals(SeriesFocus.EPISODES, c.s.focus)
        assertTrue(c.s.mark(two[5]) is EpisodeMark.Stopped)
        // Opened again: the provider is not asked again.
        data.hold = false
        c.press(RemoteKey.BACK)
        c.open(show); runCurrent()
        assertEquals(1, data.fetches)
        assertEquals(12, c.s.episodes.size)
    }

    @Test fun `a provider that does not answer leaves the episodes held`() = runTest {
        val data = Fake(two, null).apply { fail = true }
        val c = opened(data)
        assertEquals(SeriesStatus.READY, c.s.status)
        assertEquals(11, c.s.episodes.size)
        // Not counted as asked: the next opening asks again.
        c.close(); c.open(show); runCurrent()
        assertEquals(2, data.fetches)
    }

    @Test fun `with none held the screen loads then says it failed and OK tries again`() = runTest {
        val data = Fake().apply { hold = true; fail = true }
        val c = opened(data)
        assertEquals(SeriesStatus.LOADING, c.s.status)
        // Nothing to play while it loads: OK does nothing, BACK still leaves.
        assertNull(c.press(RemoteKey.OK).play)
        data.waiting.removeAt(0).resume(Unit)
        runCurrent()
        assertEquals(SeriesStatus.FAILED, c.s.status)
        data.hold = false; data.fail = false; data.fetched = two
        c.press(RemoteKey.OK)
        runCurrent()
        assertEquals(SeriesStatus.READY, c.s.status)
        assertEquals(2, data.fetches)
    }

    @Test fun `a provider that lists none says so and can be asked again`() = runTest {
        val data = Fake(fetched = emptyList())
        val c = opened(data)
        assertEquals(SeriesStatus.EMPTY, c.s.status)
        data.fetched = two
        c.tapButton()
        runCurrent()
        assertEquals(SeriesStatus.READY, c.s.status)
    }

    @Test fun `nothing shows for a series the TV may not show`() = runTest {
        val data = Fake(two, two).apply { shown = false }
        val c = SeriesController(backgroundScope, data)
        var gone = 0
        c.gone = { gone++ }
        c.open(show); runCurrent()
        assertNull(c.state.value)
        assertNull(c.details.value)
        assertEquals(0, data.fetches)
        assertEquals(1, gone)
    }

    @Test fun `a series opened under the PIN closes when hidden categories hide again`() = runTest {
        val data = Fake(two, two).apply { hiddenShown = true }
        val c = SeriesController(backgroundScope, data)
        var gone = 0
        c.gone = { gone++ }
        c.open(show); runCurrent()
        assertNotNull(c.state.value)
        data.hiddenShown = false
        c.recheck()
        assertNull(c.state.value)
        assertNull(c.details.value)
        assertEquals(1, gone)
        assertTrue(c.onKey(RemoteKey.OK).handled.not())
    }

    @Test fun `a series marked adult shows its episodes but plays none`() = runTest {
        val data = Fake(two, two).apply { held = FilmInfo(adult = true) }
        val c = SeriesController(backgroundScope, data)
        var locked = 0
        c.locked = { locked++ }
        c.open(show); runCurrent()
        assertEquals(true, c.details.value?.locked)
        assertEquals(1, locked)
        assertNull(c.press(RemoteKey.OK).play)
        c.press(RemoteKey.RIGHT)
        assertNull(c.press(RemoteKey.OK).play)
        assertNull(c.tapEpisode(0).play)
        assertNull(c.next(c.episodeItem(show, two[0])))
    }

    @Test fun `the next episode of the open series starts from its own place`() = runTest {
        val data = Fake(two, two).apply { stop("b1", 300_000) }
        val c = opened(data)
        val (item, from) = assertNotNull(c.next(c.episodeItem(show, two[2])))
        assertEquals("b1", item.episode?.id)
        assertEquals(EpisodeTag("b1", 2, 1, "Two 1"), item.episode)
        assertEquals(300_000L, from)
        assertEquals(0L, c.next(item)?.second)
        assertNull(c.next(c.episodeItem(show, two.last())))
        // Another series' episode has no next here.
        assertNull(c.next(c.episodeItem(show.copy(itemId = "41"), two[0])))
    }

    @Test fun `an episode plays under its own key`() = runTest {
        val c = opened(Fake(two, two))
        val e = c.episodeItem(show, two[4])
        assertEquals("item:episode:sub:40:b2", e.playKey)
        assertEquals(CatalogType.SERIES, e.type)
        assertEquals(52, e.minutes)
    }

    @Test fun `places changing move focus to the button on its episode`() = runTest {
        val data = Fake(two, two)
        val c = opened(data)
        c.press(RemoteKey.RIGHT, RemoteKey.DOWN)
        data.stop("b5", 900_000)
        c.placeChanged()
        assertEquals(SeriesFocus.BUTTON, c.s.focus)
        assertEquals(1, c.s.season)
        assertEquals(4, c.s.episode)
        assertEquals("b5", c.s.target?.episode?.id)
    }

    @Test fun `numbers home and volume are not the series screens`() = runTest {
        val c = opened(Fake(two, two))
        assertTrue(!c.onKey(RemoteKey.DIGIT_1).handled)
        assertTrue(!c.onKey(RemoteKey.HOME).handled)
        assertTrue(!c.onKey(null).handled)
        assertTrue(c.onKey(RemoteKey.BACK).closed)
        assertNull(c.state.value)
    }

    @Test fun `an episode listed twice shows once and Next does not play it again`() = runTest {
        // The database allows the same id twice; the screen's list needs each once (its rows are keyed by id).
        val twice = listOf(Episode("a1", 1, 1, "One"), Episode("a1", 1, 2, "Again"), Episode("a2", 1, 3, "Three"))
        val c = opened(Fake(twice, twice))
        assertEquals(listOf("a1", "a2"), c.s.shown.map { it.id })
        assertEquals("a2", c.next(c.episodeItem(show, twice[0]))?.first?.episode?.id)
    }

    @Test fun `a refresh keeps the episodes it no longer lists`() {
        // A Simple-mode series channel may rest on any stored episode (S8): a shorter answer takes none away.
        val stored = listOf(Episode("a1", 1, 1), Episode("a2", 1, 2), Episode("b1", 2, 1))
        val answer = listOf(Episode("a1", 1, 1, "Pilot"), Episode("b2", 2, 2))
        assertEquals(
            listOf(Episode("a1", 1, 1, "Pilot"), Episode("a2", 1, 2), Episode("b1", 2, 1), Episode("b2", 2, 2)),
            SeriesEpisodes.kept(stored, answer),
        )
        assertEquals(listOf(Episode("a1", 1, 1)), SeriesEpisodes.kept(listOf(Episode("a1", 1, 1), Episode("a1", 1, 2)), emptyList()))
    }
}
