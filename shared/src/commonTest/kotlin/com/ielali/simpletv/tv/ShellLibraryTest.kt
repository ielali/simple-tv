package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The shell with Films and Series in it (M5 slice 1): focus between the tab row and their rows. */
@OptIn(ExperimentalCoroutinesApi::class)
class ShellLibraryTest {

    private object Channels : LiveData {
        private val mine = (1..3).map { LiveChannel("m$it", "Mine $it", number = it, lineupId = "l$it") }
        override suspend fun mine() = mine
        override suspend fun sources() = listOf(LiveSource("mine", SourceKind.MINE, "My channels", 3))
        override suspend fun categories(source: LiveSource) = emptyList<LiveCategory>()
        override suspend fun channels(source: LiveSource, category: LiveCategory, filter: String, offset: Int, limit: Int) =
            LivePage(0, offset, emptyList())
    }

    /** One subscription with [films] films and [series] series in two categories, the second hidden on request. */
    private class Titles(var films: Int = 200, var series: Int = 40, var hideAll: Boolean = false) : LibraryData {
        var reads = 0
        private fun size(type: CatalogType) = if (hideAll) 0 else if (type == CatalogType.FILM) films else series
        override suspend fun sources(type: CatalogType): List<LibrarySource> {
            reads++
            return listOf(LibrarySource("sub", "Sub", size(type), hidden = hideAll))
        }
        override suspend fun rows(source: LibrarySource, type: CatalogType) =
            LibraryRows(listOf("One", "Two").map { LibraryRow(LibraryRowKind.CATEGORY, it, size(type) / 2) }, hidden = false)
        override suspend fun page(source: LibrarySource, type: CatalogType, row: LibraryRow, offset: Int, limit: Int) =
            LibraryPage(row.count, offset, (offset until (offset + limit).coerceAtMost(row.count)).map {
                LibraryItem("${type.name}:${row.id}:$it", type, source.id, "${row.id}-$it", "${row.id} $it")
            })
    }

    private class Rig(val shell: ShellController, val live: LiveController, val films: LibraryController, val series: LibraryController, val data: Titles)

    private fun TestScope.rig(data: Titles = Titles()): Rig {
        val live = LiveController(backgroundScope, Channels)
        live.refreshMine(); runCurrent()
        val films = LibraryController(backgroundScope, data, CatalogType.FILM)
        val series = LibraryController(backgroundScope, data, CatalogType.SERIES)
        return Rig(ShellController(live, films = films, series = series), live, films, series, data)
    }

    private fun ShellController.press(vararg keys: RemoteKey, rtl: Boolean = false, repeat: Boolean = false): ShellResult =
        keys.map { onKey(it, rtl = rtl, repeat = repeat) }.last()

    private val Rig.tab get() = shell.state.value.tab
    private val Rig.focus get() = shell.state.value.focus

    /** Live TV, Guide, Films: two steps along the tab row. */
    private fun TestScope.onFilms(data: Titles = Titles()): Rig = rig(data).also {
        it.shell.press(RemoteKey.RIGHT, RemoteKey.RIGHT)
        runCurrent()
    }

    @Test fun `a tab reads its rows when it is chosen and not before`() = runTest {
        val r = rig()
        runCurrent()
        assertEquals(0, r.data.reads)
        r.shell.press(RemoteKey.RIGHT, RemoteKey.RIGHT)
        runCurrent()
        assertEquals(Tab.FILMS, r.tab)
        assertEquals(LibraryStatus.READY, r.films.state.value.status)
        assertEquals(LibraryStatus.LOADING, r.series.state.value.status)
        r.shell.press(RemoteKey.RIGHT)
        runCurrent()
        assertEquals(Tab.SERIES, r.tab)
        assertEquals(LibraryStatus.READY, r.series.state.value.status)
        assertEquals(CatalogType.SERIES, r.series.state.value.hero?.type)
    }

    @Test fun `down from the tab lands on the first poster`() = runTest {
        val r = onFilms()
        assertEquals(ShellFocus.TABS, r.focus)
        r.shell.press(RemoteKey.DOWN)
        assertEquals(ShellFocus.CONTENT, r.focus)
        assertTrue(r.films.state.value.active)
        assertEquals("One 0", r.films.state.value.hero?.name)
    }

    @Test fun `OK on the tab enters it too`() = runTest {
        val r = onFilms()
        r.shell.press(RemoteKey.OK)
        assertEquals(ShellFocus.CONTENT, r.focus)
        // It only moved focus: nothing was opened.
        assertFalse(r.films.state.value.later)
    }

    @Test fun `BACK goes to the tab row then to Live TV then leaves Telly`() = runTest {
        val r = onFilms()
        r.shell.press(RemoteKey.DOWN, RemoteKey.DOWN)
        assertNull(r.shell.press(RemoteKey.BACK).action)
        assertEquals(ShellFocus.TABS, r.focus)
        assertEquals(Tab.FILMS, r.tab)
        assertFalse(r.films.state.value.active)
        assertNull(r.shell.press(RemoteKey.BACK).action)
        assertEquals(Tab.LIVE, r.tab)
        assertEquals(ShellAction.EXIT, r.shell.press(RemoteKey.BACK).action)
    }

    @Test fun `BACK from Series goes to the tab row then to Live TV then leaves Telly`() = runTest {
        val r = rig()
        r.shell.press(RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.RIGHT)
        runCurrent()
        r.shell.press(RemoteKey.DOWN, RemoteKey.DOWN)
        assertEquals(Tab.SERIES, r.tab)
        assertTrue(r.series.state.value.active)
        assertNull(r.shell.press(RemoteKey.BACK).action)
        assertEquals(ShellFocus.TABS, r.focus)
        assertEquals(Tab.SERIES, r.tab)
        assertFalse(r.series.state.value.active)
        assertNull(r.shell.press(RemoteKey.BACK).action)
        assertEquals(Tab.LIVE, r.tab)
        assertEquals(ShellAction.EXIT, r.shell.press(RemoteKey.BACK).action)
    }

    @Test fun `BACK reaches the tab row while hidden titles are being left out`() = runTest {
        val r = onFilms()
        r.shell.press(RemoteKey.DOWN, RemoteKey.RIGHT)
        r.films.visibilityChanged()
        // The rows are gone from the screen until they are read again; focus is still in the tab.
        assertEquals(LibraryStatus.LOADING, r.films.state.value.status)
        assertEquals(ShellFocus.CONTENT, r.focus)
        assertNull(r.shell.press(RemoteKey.BACK).action)
        assertEquals(ShellFocus.TABS, r.focus)
        assertEquals(Tab.FILMS, r.tab)
        runCurrent()
        assertEquals(LibraryStatus.READY, r.films.state.value.status)
    }

    @Test fun `up from the first row returns to the tab row`() = runTest {
        val r = onFilms()
        r.shell.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.UP)
        assertEquals(ShellFocus.CONTENT, r.focus)
        r.shell.press(RemoteKey.UP)
        assertEquals(ShellFocus.TABS, r.focus)
        assertEquals(Tab.FILMS, r.tab)
    }

    @Test fun `a held arrow speeds up along a row`() = runTest {
        val r = onFilms()
        r.shell.press(RemoteKey.DOWN, RemoteKey.RIGHT)
        // One at a time up to the eighth poster, then three at a time.
        repeat(LiveController.ACCEL_AFTER + 1) { r.shell.press(RemoteKey.RIGHT, repeat = true) }
        assertEquals(LiveController.ACCEL_AFTER + 6, r.films.state.value.shown.first().focus)
    }

    @Test fun `the arrows mirror in the rows when the TV reads right to left`() = runTest {
        val r = onFilms()
        r.shell.press(RemoteKey.DOWN)
        r.shell.press(RemoteKey.LEFT, RemoteKey.LEFT, rtl = true)
        assertEquals(2, r.films.state.value.shown.first().focus)
    }

    @Test fun `a number tunes My channels from Films`() = runTest {
        val r = onFilms()
        r.shell.press(RemoteKey.DOWN, RemoteKey.RIGHT)
        r.shell.press(RemoteKey.DIGIT_2)
        assertEquals(Tab.LIVE, r.tab)
        assertEquals(ShellFocus.CONTENT, r.focus)
        assertFalse(r.films.state.value.active)
        assertEquals("2", r.live.player.digits.value)
        r.shell.press(RemoteKey.OK)
        runCurrent()
        assertEquals("m2", r.live.player.state.value?.channel?.key)
    }

    @Test fun `a tab with no films keeps focus on the tab row`() = runTest {
        val r = onFilms(Titles(films = 0))
        assertEquals(LibraryStatus.EMPTY, r.films.state.value.status)
        r.shell.press(RemoteKey.DOWN)
        assertEquals(ShellFocus.TABS, r.focus)
        r.shell.press(RemoteKey.OK)
        assertEquals(ShellFocus.TABS, r.focus)
    }

    @Test fun `when every category is hidden under focus the tab row has focus again`() = runTest {
        val r = onFilms()
        r.shell.press(RemoteKey.DOWN)
        r.data.hideAll = true
        r.films.refresh()
        runCurrent()
        assertEquals(ShellFocus.TABS, r.focus)
        assertEquals(Tab.FILMS, r.tab)
        assertTrue(r.films.state.value.hidden)
    }

    @Test fun `choosing the tab again reads its rows again and keeps the place`() = runTest {
        val r = onFilms()
        r.shell.press(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT, RemoteKey.BACK)
        val before = r.data.reads
        r.shell.press(RemoteKey.RIGHT, RemoteKey.LEFT)
        runCurrent()
        assertEquals(Tab.FILMS, r.tab)
        assertTrue(r.data.reads > before)
        r.shell.press(RemoteKey.DOWN)
        assertEquals(1, r.films.state.value.row)
        assertEquals(1, r.films.state.value.shown.first().focus)
    }

    @Test fun `a touch on a poster moves focus into the rows`() = runTest {
        val r = onFilms()
        r.shell.touchLibrary(Tab.FILMS) { choose(1, 3) }
        assertEquals(ShellFocus.CONTENT, r.focus)
        assertEquals(1, r.films.state.value.row)
        assertEquals(3, r.films.state.value.shown.first().focus)
        // Not on a tab that is not open.
        r.shell.touchLibrary(Tab.SERIES) { choose(0, 0) }
        assertFalse(r.series.state.value.active)
    }

    @Test fun `choosing another tab takes focus out of the rows`() = runTest {
        val r = onFilms()
        r.shell.press(RemoteKey.DOWN)
        r.shell.selectTab(Tab.SETTINGS)
        assertFalse(r.films.state.value.active)
        assertEquals(ShellFocus.TABS, r.focus)
    }

    @Test fun `Full mode opening again forgets the rows`() = runTest {
        val r = onFilms()
        r.shell.press(RemoteKey.DOWN, RemoteKey.DOWN)
        r.shell.reset()
        assertEquals(Tab.LIVE, r.tab)
        assertEquals(LibraryStatus.LOADING, r.films.state.value.status)
        r.shell.press(RemoteKey.RIGHT, RemoteKey.RIGHT)
        runCurrent()
        r.shell.press(RemoteKey.DOWN)
        assertEquals(0, r.films.state.value.row)
        assertNotNull(r.films.state.value.hero)
    }

    @Test fun `without Films the tab still says later`() = runTest {
        val shell = ShellController()
        shell.press(RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.DOWN)
        assertEquals(Tab.FILMS, shell.state.value.tab)
        assertEquals(ShellFocus.TABS, shell.state.value.focus)
    }
}
