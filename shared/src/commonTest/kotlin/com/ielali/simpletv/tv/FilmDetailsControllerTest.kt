package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.WatchPlace
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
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

/** A film's details (M5 slice 2, board Film-details): the catalog's facts at once, the rest as it comes. */
@OptIn(ExperimentalCoroutinesApi::class)
class FilmDetailsControllerTest {

    private val film = LibraryItem(
        "item:sub:f:7", CatalogType.FILM, "sub", "7", "The Lantern Road",
        poster = "poster-from-list", year = 2024, minutes = 112, score = 7.4,
    )
    private val full = FilmInfo(
        plot = "A courier crosses the desert.", genres = listOf("Drama"), cast = listOf("A", "B"), director = "D", rating = "PG",
        year = 2023, minutes = 115, score = 6.9, poster = "poster-from-details", backdrop = "backdrop",
    )

    private class Fake : FilmDetailsData {
        var shown = true
        /** The PIN is showing hidden categories. */
        var hiddenShown = false
        var shownReads = 0
        var failHeld = false
        var held: FilmInfo? = null
        var fetched: FilmInfo? = null
        var fail = false
        var failShown = false
        /** What the provider's own details say, heard before TMDB's are in. */
        var early: FilmInfo? = null
        /** The provider answers only once the call has been let go on. */
        var lateEarly = false
        var adultLocked = true
        var hold = false
        var holdShown = false
        var holdHeld = false
        val waiting = mutableListOf<Continuation<Unit>>()
        var fetches = 0

        override suspend fun shown(film: LibraryItem): Boolean {
            shownReads++
            if (holdShown) suspendCoroutine<Unit> { waiting += it }
            if (failShown) error("the database is closed")
            return shown
        }
        override suspend fun held(film: LibraryItem): FilmInfo? {
            if (holdHeld) suspendCoroutine<Unit> { waiting += it }
            if (failHeld) error("the database is closed")
            return held
        }
        override fun hiddenShown() = hiddenShown
        override suspend fun fetch(film: LibraryItem, early: suspend (FilmInfo) -> Unit): FilmInfo? {
            fetches++
            if (!lateEarly) this.early?.let { early(it) }
            // Not cancellable, as a network call that has left is not.
            if (hold) suspendCoroutine<Unit> { waiting += it }
            if (lateEarly) this.early?.let { early(it) }
            if (fail) error("unreachable")
            return fetched
        }
        override fun adultLocked() = adultLocked
        /** Where the film stopped (slice 3). */
        var place: WatchPlace? = null
        override fun place(film: LibraryItem) = place
    }

    private fun TestScope.controller(data: Fake) = FilmDetailsController(backgroundScope, data)
    private val FilmDetailsController.s get() = state.value!!

    @Test fun `the catalogs facts show before the details call answers and Play does not wait`() = runTest {
        val data = Fake().apply { hold = true; fetched = full }
        val c = controller(data)
        c.open(film)
        runCurrent()
        // The TV has checked it may show the film and asked for its details, which are still on their
        // way: the title, year, length, score and poster are the list's.
        assertEquals(1, data.fetches)
        assertEquals("The Lantern Road", c.s.film.name)
        assertEquals(2024, c.s.year)
        assertEquals(112, c.s.minutes)
        assertEquals(7.4, c.s.score)
        assertEquals("poster-from-list", c.s.poster)
        assertNull(c.s.plot)
        assertTrue(c.s.loading)
        val r = c.onKey(RemoteKey.OK)
        assertTrue(r.handled)
        assertEquals(film, r.play)
    }

    @Test fun `nothing of a film shows before the TV has checked it may`() = runTest {
        val data = Fake().apply { holdShown = true; fetched = full }
        val c = controller(data)
        c.open(film)
        runCurrent()
        // A result left on screen from before its category was hidden says nothing more of itself (F4).
        assertNull(c.state.value)
        assertTrue(c.opening)
        assertEquals(film, c.target)
        // The screen underneath takes no key meanwhile, and there is nothing to play yet.
        val r = c.onKey(RemoteKey.OK)
        assertTrue(r.handled)
        assertNull(r.play)
        assertNull(c.tapPlay())
        assertTrue(c.onKey(RemoteKey.DOWN).handled)
        // Volume and the like still reach the TV (A1), and a number is the shell's (F3).
        assertFalse(c.onKey(null).handled)
        assertFalse(c.onKey(RemoteKey.DIGIT_1).handled)
        data.waiting.single().resume(Unit)
        runCurrent()
        assertFalse(c.opening)
        assertEquals("The Lantern Road", c.s.film.name)
        assertEquals("A courier crosses the desert.", c.s.plot)
    }

    @Test fun `a check that fails does not open the film`() = runTest {
        val data = Fake().apply { failShown = true; fetched = full }
        val c = controller(data)
        var told = 0
        c.gone = { told++ }
        c.open(film)
        runCurrent()
        assertNull(c.state.value)
        assertFalse(c.opening)
        assertEquals(1, told)
        assertEquals(0, data.fetches)
    }

    @Test fun `a check that fails closes the film that was open`() = runTest {
        val data = Fake().apply { fetched = full }
        val c = controller(data)
        var told = 0
        c.gone = { told++ }
        c.open(film)
        runCurrent()
        data.failShown = true
        c.recheck()
        runCurrent()
        assertNull(c.state.value)
        assertEquals(1, told)
    }

    @Test fun `BACK while the film is being checked calls it off`() = runTest {
        val data = Fake().apply { holdShown = true; fetched = full }
        val c = controller(data)
        c.open(film)
        runCurrent()
        assertTrue(c.onKey(RemoteKey.BACK, repeat = true).handled)
        assertTrue(c.opening)
        val r = c.onKey(RemoteKey.BACK)
        assertTrue(r.handled && r.closed)
        assertFalse(c.opening)
        data.waiting.single().resume(Unit)
        runCurrent()
        assertNull(c.state.value)
        assertEquals(0, data.fetches)
    }

    @Test fun `a rule that changes while the film is being checked is checked again`() = runTest {
        val data = Fake().apply { holdShown = true; fetched = full }
        val c = controller(data)
        var told = 0
        c.gone = { told++ }
        c.open(film)
        runCurrent()
        // The page hides the film's category: the check in flight read the rule as it was.
        data.holdShown = false
        data.shown = false
        c.recheck()
        runCurrent()
        assertNull(c.state.value)
        assertFalse(c.opening)
        assertEquals(1, told)
        // The first check answers now, with what it read before the change.
        data.shown = true
        data.waiting.single().resume(Unit)
        runCurrent()
        assertNull(c.state.value)
        assertEquals(1, told)
        assertEquals(0, data.fetches)
    }

    @Test fun `a recheck while details load does not ask the provider again`() = runTest {
        val data = Fake().apply { hold = true; fetched = full }
        val c = controller(data)
        c.open(film)
        runCurrent()
        assertEquals(1, data.fetches)
        // "Never play adult titles" changes on the page, twice, while the provider is still answering (ADR-018).
        c.recheck()
        runCurrent()
        c.recheck()
        runCurrent()
        assertEquals(1, data.fetches)
        assertTrue(c.s.loading)
        data.waiting.single().resume(Unit)
        runCurrent()
        assertEquals(1, data.fetches)
        assertFalse(c.s.loading)
        assertEquals("A courier crosses the desert.", c.s.plot)
    }

    @Test fun `a recheck while details load still closes a film that may not be shown`() = runTest {
        val data = Fake().apply { hold = true; fetched = full }
        val c = controller(data)
        var told = 0
        c.gone = { told++ }
        c.open(film)
        runCurrent()
        data.shown = false
        c.recheck()
        runCurrent()
        assertNull(c.state.value)
        assertEquals(1, told)
        // The call in flight comes back for a film that is closed.
        data.waiting.single().resume(Unit)
        runCurrent()
        assertNull(c.state.value)
    }

    @Test fun `a recheck while TMDB is still answering keeps the providers details`() = runTest {
        // The provider's plot is on screen and not yet kept on the TV: what the TV holds is the catalog's facts alone.
        val data = Fake().apply { hold = true; early = FilmInfo(plot = "The provider's plot."); held = FilmInfo(year = 2024); fetched = full }
        val c = controller(data)
        c.open(film)
        runCurrent()
        assertEquals("The provider's plot.", c.s.plot)
        // The rating country changes on the page.
        c.recheck()
        runCurrent()
        assertEquals("The provider's plot.", c.s.plot)
        assertTrue(c.s.loading)
        data.waiting.single().resume(Unit)
        runCurrent()
        assertEquals("A courier crosses the desert.", c.s.plot)
        assertFalse(c.s.loading)
    }

    @Test fun `a recheck once the details are in reads what the TV holds again`() = runTest {
        val data = Fake().apply { fetched = full }
        val c = controller(data)
        c.open(film)
        runCurrent()
        assertEquals("PG", c.s.rating)
        // The rating country changes on the page: the same details, read for the new country.
        data.held = full.copy(rating = "M")
        c.recheck()
        runCurrent()
        assertEquals("M", c.s.rating)
        assertFalse(c.s.loading)
        assertEquals(1, data.fetches)
    }

    @Test fun `an adult title the TV knows offers no Play at any moment while it opens`() = runTest {
        val data = Fake().apply { held = FilmInfo(adult = true); holdHeld = true; hold = true }
        val c = controller(data)
        c.open(film)
        runCurrent()
        // Checked as one the TV may show, and what the TV holds about it is still being read: no
        // details yet, so no Play to press.
        assertNull(c.state.value)
        assertTrue(c.opening)
        assertNull(c.onKey(RemoteKey.OK).play)
        assertNull(c.tapPlay())
        data.waiting.single().resume(Unit)
        runCurrent()
        assertTrue(c.s.locked)
        assertNull(c.onKey(RemoteKey.OK).play)
    }

    @Test fun `a film whose kept details cannot be read does not open`() = runTest {
        // Whether it is marked adult is not known: nothing is shown on a guess.
        val data = Fake().apply { failHeld = true; fetched = full }
        val c = controller(data)
        var told = 0
        c.gone = { told++ }
        c.open(film)
        runCurrent()
        assertNull(c.state.value)
        assertFalse(c.opening)
        assertEquals(1, told)
        assertEquals(0, data.fetches)
    }

    @Test fun `details opened while the PIN showed hidden categories close the moment they hide again`() = runTest {
        // Whatever category the film is in: the rows and results under it go too, and no read is waited for.
        val data = Fake().apply { hiddenShown = true; fetched = full }
        val c = controller(data)
        var told = 0
        c.gone = { told++ }
        c.open(film)
        runCurrent()
        assertNotNull(c.state.value)
        // Telly leaves the screen and the reveal ends. This read never answers.
        data.hiddenShown = false
        data.holdShown = true
        val reads = data.shownReads
        c.recheck()
        assertNull(c.state.value)
        assertEquals(1, told)
        assertFalse(c.opening)
        assertEquals(reads, data.shownReads)
    }

    @Test fun `details opened without the PIN stay when the rules change`() = runTest {
        val data = Fake().apply { fetched = full }
        val c = controller(data)
        var told = 0
        c.gone = { told++ }
        c.open(film)
        runCurrent()
        c.recheck()
        assertNotNull(c.state.value)
        runCurrent()
        assertEquals("A courier crosses the desert.", c.s.plot)
        assertEquals(0, told)
    }

    @Test fun `hidden categories shown while details are open close them when they hide again`() = runTest {
        val data = Fake().apply { fetched = full }
        val c = controller(data)
        var told = 0
        c.gone = { told++ }
        c.open(film)
        runCurrent()
        // The PIN shows hidden categories over the open film, and word of it comes.
        data.hiddenShown = true
        c.recheck()
        runCurrent()
        assertNotNull(c.state.value)
        data.hiddenShown = false
        data.holdShown = true
        c.recheck()
        assertNull(c.state.value)
        assertEquals(1, told)
    }

    @Test fun `a film opened after the reveal ended does not close with the one opened under it`() = runTest {
        val data = Fake().apply { hiddenShown = true; fetched = full }
        val c = controller(data)
        c.open(film)
        runCurrent()
        c.onKey(RemoteKey.BACK)
        assertNull(c.state.value)
        data.hiddenShown = false
        c.recheck()
        c.open(film)
        runCurrent()
        c.recheck()
        assertNotNull(c.state.value)
        runCurrent()
        assertNotNull(c.state.value)
    }

    @Test fun `a film asked for while the PIN showed hidden categories does not open once they hide`() = runTest {
        // Listed in a shown category too, so the TV may show it: but the poster it was asked from,
        // whose name and picture the details would show, may be the hidden listing's.
        val data = Fake().apply { hiddenShown = true; holdHeld = true; fetched = full }
        val c = controller(data)
        var told = 0
        c.gone = { told++ }
        c.open(film)
        runCurrent()
        // They hide again before the film is on screen, and word of that has not reached the details.
        data.hiddenShown = false
        data.holdHeld = false
        data.waiting.single().resume(Unit)
        runCurrent()
        assertNull(c.state.value)
        assertFalse(c.opening)
        assertEquals(1, told)
        assertEquals(0, data.fetches)
        assertEquals(1, data.shownReads)
    }

    @Test fun `a film asked for under the PIN does not open when they hide before its check starts`() = runTest {
        // Nothing holds the reads: only the moment the film was asked for says it was under the reveal.
        val data = Fake().apply { hiddenShown = true; fetched = full }
        val c = controller(data)
        var told = 0
        c.gone = { told++ }
        c.open(film)
        data.hiddenShown = false
        runCurrent()
        assertNull(c.state.value)
        assertFalse(c.opening)
        assertEquals(1, told)
        assertEquals(0, data.fetches)
    }

    @Test fun `word that hidden categories hid calls off a film asked for under them`() = runTest {
        val data = Fake().apply { hiddenShown = true; holdShown = true; fetched = full }
        val c = controller(data)
        var told = 0
        c.gone = { told++ }
        c.open(film)
        runCurrent()
        assertTrue(c.opening)
        data.hiddenShown = false
        c.recheck()
        assertFalse(c.opening)
        assertNull(c.state.value)
        assertEquals(1, told)
        assertEquals(1, data.shownReads)
        // The read it had asked for answers now: nothing comes of it.
        data.waiting.single().resume(Unit)
        runCurrent()
        assertNull(c.state.value)
        assertEquals(1, told)
        assertEquals(0, data.fetches)
    }

    @Test fun `a film asked for without the PIN is checked again when the rules change and opens`() = runTest {
        val data = Fake().apply { holdShown = true; fetched = full }
        val c = controller(data)
        var told = 0
        c.gone = { told++ }
        c.open(film)
        runCurrent()
        data.holdShown = false
        c.recheck()
        runCurrent()
        assertEquals("A courier crosses the desert.", c.s.plot)
        assertEquals(0, told)
        assertEquals(2, data.shownReads)
    }

    @Test fun `a recheck that was reading when the reveal ended closes details opened under it`() = runTest {
        val data = Fake().apply { hiddenShown = true; fetched = full }
        val c = controller(data)
        var told = 0
        c.gone = { told++ }
        c.open(film)
        runCurrent()
        // The page changes a rule while the PIN shows hidden categories; they hide while the TV
        // reads, and the read answers as things were.
        data.holdShown = true
        c.recheck()
        runCurrent()
        assertNotNull(c.state.value)
        data.hiddenShown = false
        data.waiting.single().resume(Unit)
        runCurrent()
        assertNull(c.state.value)
        assertEquals(1, told)
    }

    @Test fun `an adult title loses Play the moment the reveal ends`() = runTest {
        val data = Fake().apply { fetched = full.copy(adult = true); adultLocked = false }
        val c = controller(data)
        var told = 0
        c.locked = { told++ }
        c.open(film)
        runCurrent()
        assertFalse(c.s.locked)
        // The reveal ends: Play goes at once, and a player already started stops, whatever the reads say later.
        data.adultLocked = true
        data.holdShown = true
        c.recheck()
        assertTrue(c.s.locked)
        assertEquals(1, told)
        assertNull(c.onKey(RemoteKey.OK).play)
    }

    @Test fun `the providers details show while TMDBs are on their way`() = runTest {
        val data = Fake().apply { hold = true; early = FilmInfo(plot = "The provider's plot.", genres = listOf("Drama")); fetched = full }
        val c = controller(data)
        c.open(film)
        runCurrent()
        assertEquals("The provider's plot.", c.s.plot)
        assertEquals(listOf("Drama"), c.s.genres)
        // More is coming: the screen still says so.
        assertTrue(c.s.loading)
        assertNull(c.s.rating)
        data.waiting.single().resume(Unit)
        runCurrent()
        assertEquals("A courier crosses the desert.", c.s.plot)
        assertEquals("PG", c.s.rating)
        assertFalse(c.s.loading)
    }

    @Test fun `the providers details do not give Play back to a title held as adult`() = runTest {
        // TMDB marked it adult last time; the provider's own details know nothing of that.
        val data = Fake().apply { held = FilmInfo(adult = true); hold = true; early = FilmInfo(plot = "The provider's plot."); fetched = full }
        val c = controller(data)
        c.open(film)
        runCurrent()
        assertEquals("The provider's plot.", c.s.plot)
        assertTrue(c.s.locked)
        assertNull(c.onKey(RemoteKey.OK).play)
        // TMDB answers, and no longer marks it: that is its word on the title.
        data.waiting.single().resume(Unit)
        runCurrent()
        assertFalse(c.s.locked)
        assertEquals(film, c.onKey(RemoteKey.OK).play)
    }

    @Test fun `the providers details for the film before do not land on the one open now`() = runTest {
        val data = Fake().apply { hold = true; lateEarly = true }
        val c = controller(data)
        c.open(film)
        runCurrent()
        data.hold = false
        data.fetched = FilmInfo(plot = "Other plot.")
        c.open(film.copy(key = "item:sub:f:8", itemId = "8", name = "Salt and Smoke"))
        runCurrent()
        assertEquals("Other plot.", c.s.plot)
        // The first film's provider answers now.
        data.early = FilmInfo(plot = "First film's plot.", adult = true)
        data.waiting.single().resume(Unit)
        runCurrent()
        assertEquals("Salt and Smoke", c.s.film.name)
        assertEquals("Other plot.", c.s.plot)
        assertFalse(c.s.locked)
    }

    @Test fun `details fill in when they arrive and the lists facts stay`() = runTest {
        val data = Fake().apply { fetched = full }
        val c = controller(data)
        c.open(film)
        runCurrent()
        assertFalse(c.s.loading)
        assertEquals("A courier crosses the desert.", c.s.plot)
        assertEquals(listOf("Drama"), c.s.genres)
        assertEquals(listOf("A", "B"), c.s.cast)
        assertEquals("PG", c.s.rating)
        assertEquals("backdrop", c.s.backdrop)
        // The list's facts are the ones the row's hero showed: they stay, as does the poster drawn there.
        assertEquals(112, c.s.minutes)
        assertEquals(2024, c.s.year)
        assertEquals(7.4, c.s.score)
        assertEquals("poster-from-list", c.s.poster)
        assertEquals(1, data.fetches)
        // A film the list knows less about takes them from its details.
        c.open(film.copy(year = null, minutes = null, score = null, poster = null))
        runCurrent()
        assertEquals(115, c.s.minutes)
        assertEquals(2023, c.s.year)
        assertEquals(6.9, c.s.score)
        assertEquals("poster-from-details", c.s.poster)
    }

    @Test fun `what the TV already holds shows before the call comes back`() = runTest {
        val data = Fake().apply { held = FilmInfo(plot = "Held plot."); fetched = full; hold = true }
        val c = controller(data)
        c.open(film)
        runCurrent()
        assertEquals("Held plot.", c.s.plot)
        assertTrue(c.s.loading)
        data.waiting.single().resume(Unit)
        runCurrent()
        assertEquals("A courier crosses the desert.", c.s.plot)
        assertFalse(c.s.loading)
    }

    @Test fun `a failed details call leaves the facts and Play`() = runTest {
        val data = Fake().apply { fail = true }
        val c = controller(data)
        c.open(film)
        runCurrent()
        assertFalse(c.s.loading)
        assertEquals(2024, c.s.year)
        assertNull(c.s.plot)
        assertFalse(c.s.locked)
        assertEquals(film, c.onKey(RemoteKey.OK).play)
    }

    @Test fun `BACK closes and other keys are kept without acting`() = runTest {
        val c = controller(Fake())
        c.open(film)
        runCurrent()
        for (k in listOf(RemoteKey.LEFT, RemoteKey.RIGHT, RemoteKey.UP, RemoteKey.DOWN, RemoteKey.MENU, RemoteKey.INFO)) {
            val r = c.onKey(k)
            assertTrue(r.handled)
            assertNull(r.play)
            assertNotNull(c.state.value)
        }
        // Volume and the like reach the TV (A1).
        assertFalse(c.onKey(null).handled)
        assertTrue(c.onKey(RemoteKey.BACK, repeat = true).handled)
        assertNotNull(c.state.value)
        val r = c.onKey(RemoteKey.BACK)
        assertTrue(r.handled && r.closed)
        assertNull(c.state.value)
        assertFalse(c.onKey(RemoteKey.OK).handled)
    }

    @Test fun `a held OK does not play again`() = runTest {
        val c = controller(Fake())
        c.open(film)
        runCurrent()
        val r = c.onKey(RemoteKey.OK, repeat = true)
        assertTrue(r.handled)
        assertNull(r.play)
    }

    @Test fun `details that come back after BACK are dropped`() = runTest {
        val data = Fake().apply { hold = true; fetched = full }
        val c = controller(data)
        c.open(film)
        runCurrent()
        c.onKey(RemoteKey.BACK)
        data.waiting.single().resume(Unit)
        runCurrent()
        assertNull(c.state.value)
    }

    @Test fun `details for the film before do not land on the one open now`() = runTest {
        val data = Fake().apply { hold = true; fetched = full }
        val c = controller(data)
        c.open(film)
        runCurrent()
        val other = film.copy(key = "item:sub:f:8", itemId = "8", name = "Salt and Smoke")
        data.hold = false
        data.fetched = FilmInfo(plot = "Other plot.")
        c.open(other)
        runCurrent()
        assertEquals("Other plot.", c.s.plot)
        // The first film's call comes back now, with its own answer.
        data.fetched = full
        data.waiting.single().resume(Unit)
        runCurrent()
        assertEquals("Salt and Smoke", c.s.film.name)
        assertEquals("Other plot.", c.s.plot)
    }

    @Test fun `a verdict on the film before does not close the one open now`() = runTest {
        val data = Fake().apply { holdShown = true; fetched = full }
        val c = controller(data)
        var told = 0
        c.gone = { told++ }
        c.open(film)
        runCurrent()
        data.holdShown = false
        c.open(film.copy(key = "item:sub:f:8", itemId = "8", name = "Salt and Smoke"))
        runCurrent()
        assertEquals("Salt and Smoke", c.s.film.name)
        // The first film turns out to be one the TV may not show: that is no word on this one.
        data.shown = false
        data.waiting.single().resume(Unit)
        runCurrent()
        assertEquals("Salt and Smoke", c.s.film.name)
        assertEquals(0, told)
    }

    @Test fun `what was held for the film before does not land on the one open now`() = runTest {
        val data = Fake().apply { holdHeld = true; held = FilmInfo(plot = "First plot.") }
        val c = controller(data)
        c.open(film)
        runCurrent()
        data.holdHeld = false
        data.held = FilmInfo(plot = "Other plot.")
        c.open(film.copy(key = "item:sub:f:8", itemId = "8", name = "Salt and Smoke"))
        runCurrent()
        assertEquals("Other plot.", c.s.plot)
        // The first film's read comes back, with what is held for the first film.
        data.held = FilmInfo(plot = "First plot.", adult = true)
        data.waiting.single().resume(Unit)
        runCurrent()
        assertEquals("Other plot.", c.s.plot)
        assertFalse(c.s.locked)
    }

    @Test fun `a title TMDB marks adult has no Play until hidden categories are shown`() = runTest {
        val data = Fake().apply { fetched = full.copy(adult = true) }
        val c = controller(data)
        var told = 0
        c.locked = { told++ }
        c.open(film)
        runCurrent()
        assertTrue(c.s.locked)
        // A player already started for it is stopped.
        assertEquals(1, told)
        val r = c.onKey(RemoteKey.OK)
        assertTrue(r.handled)
        assertNull(r.play)
        // The PIN shows hidden categories: it plays.
        data.adultLocked = false
        c.recheck()
        runCurrent()
        assertFalse(c.s.locked)
        assertEquals(film, c.onKey(RemoteKey.OK).play)
    }

    @Test fun `an adult title the TV already knows is locked before the call comes back`() = runTest {
        val data = Fake().apply { held = FilmInfo(adult = true); hold = true }
        val c = controller(data)
        c.open(film)
        runCurrent()
        assertTrue(c.s.locked)
        assertNull(c.onKey(RemoteKey.OK).play)
    }

    @Test fun `with adult titles allowed an adult title plays`() = runTest {
        val data = Fake().apply { fetched = full.copy(adult = true); adultLocked = false }
        val c = controller(data)
        c.open(film)
        runCurrent()
        assertFalse(c.s.locked)
        assertEquals(film, c.onKey(RemoteKey.OK).play)
    }

    @Test fun `a film whose category is hidden again closes`() = runTest {
        val data = Fake().apply { fetched = full }
        val c = controller(data)
        var told = 0
        c.gone = { told++ }
        c.open(film)
        runCurrent()
        data.shown = false
        c.recheck()
        runCurrent()
        assertNull(c.state.value)
        assertEquals(1, told)
    }

    @Test fun `a film that is not shown does not open`() = runTest {
        val data = Fake().apply { shown = false; fetched = full }
        val c = controller(data)
        var told = 0
        c.gone = { told++ }
        c.open(film)
        runCurrent()
        assertNull(c.state.value)
        assertEquals(1, told)
        // Nothing was asked of the provider for it.
        assertEquals(0, data.fetches)
    }

    @Test fun `a tap on Play plays`() = runTest {
        val c = controller(Fake())
        assertNull(c.tapPlay())
        c.open(film)
        runCurrent()
        assertEquals(film, c.tapPlay())
    }

    // Resume and Start over (slice 3, board Film-details).

    private val stopped = WatchPlace("sub", CatalogType.FILM, "7", positionMs = 2_472_000, durationMs = 6_500_000)

    @Test fun `a film that stopped part way lands on Resume with its place and percent`() = runTest {
        val data = Fake().apply { place = stopped }
        val c = controller(data)
        c.open(film); runCurrent()
        assertEquals(2_472_000L, c.s.resumeMs)
        assertEquals(38, c.s.percent)
        assertEquals(0, c.s.button)
        val r = c.onKey(RemoteKey.OK)
        assertEquals(film, r.play)
        assertEquals(2_472_000L, r.fromMs)
    }

    @Test fun `Start over plays from the beginning and the arrows move between the two`() = runTest {
        val data = Fake().apply { place = stopped }
        val c = controller(data)
        c.open(film); runCurrent()
        c.onKey(RemoteKey.RIGHT)
        assertEquals(1, c.s.button)
        // No further: two buttons.
        c.onKey(RemoteKey.RIGHT)
        assertEquals(1, c.s.button)
        val r = c.onKey(RemoteKey.OK)
        assertEquals(film, r.play)
        assertEquals(0L, r.fromMs)
        c.onKey(RemoteKey.LEFT)
        assertEquals(0, c.s.button)
    }

    @Test fun `in Arabic left goes to Start over`() = runTest {
        val data = Fake().apply { place = stopped }
        val c = controller(data)
        c.open(film); runCurrent()
        c.onKey(RemoteKey.LEFT, rtl = true)
        assertEquals(1, c.s.button)
        c.onKey(RemoteKey.RIGHT, rtl = true)
        assertEquals(0, c.s.button)
    }

    @Test fun `with nothing to resume there is Play alone`() = runTest {
        val data = Fake().apply { place = WatchPlace("sub", CatalogType.FILM, "7", watched = true, durationMs = 6_500_000) }
        val c = controller(data)
        c.open(film); runCurrent()
        assertNull(c.s.resumeMs)
        assertNull(c.s.percent)
        c.onKey(RemoteKey.RIGHT)
        assertEquals(0, c.s.button)
        assertEquals(0L, c.onKey(RemoteKey.OK).fromMs)
    }

    @Test fun `the place read again after the film closes and focus back on the first button`() = runTest {
        val data = Fake().apply { place = stopped }
        val c = controller(data)
        c.open(film); runCurrent()
        c.onKey(RemoteKey.RIGHT)
        data.place = stopped.copy(positionMs = 3_000_000)
        c.placeChanged()
        assertEquals(3_000_000L, c.s.resumeMs)
        assertEquals(0, c.s.button)
        // Watched to the end: Play alone.
        data.place = null
        c.placeChanged()
        assertNull(c.s.resumeMs)
        assertEquals(0, c.s.button)
    }

    @Test fun `a touch on either button plays from its place`() = runTest {
        val data = Fake().apply { place = stopped }
        val c = controller(data)
        c.open(film); runCurrent()
        assertEquals(2_472_000L, c.tapButton(0).fromMs)
        assertEquals(0L, c.tapButton(1).fromMs)
        assertEquals(film, c.tapButton(1).play)
        assertNull(c.tapButton(2).play)
    }

    @Test fun `a locked film offers neither button`() = runTest {
        val data = Fake().apply { place = stopped; held = FilmInfo(adult = true) }
        val c = controller(data)
        c.open(film); runCurrent()
        assertTrue(c.s.locked)
        assertNull(c.onKey(RemoteKey.OK).play)
        assertNull(c.tapButton(1).play)
    }

    // Trailer (M7b slice 5): after Resume and Start over, or after Play.

    @Test fun `Trailer comes after Play and OK on it asks for the trailer`() = runTest {
        val data = Fake().apply { fetched = FilmInfo(trailer = "dQw4w9WgXcQ") }
        val c = controller(data)
        c.open(film); runCurrent()
        assertEquals(2, c.s.buttons)
        assertEquals("dQw4w9WgXcQ", c.s.trailer)
        assertEquals(0, c.s.button)
        c.onKey(RemoteKey.RIGHT)
        assertEquals(1, c.s.button)
        val r = c.onKey(RemoteKey.OK)
        assertNull(r.play)
        assertEquals("dQw4w9WgXcQ", r.trailer)
        assertEquals(film, r.trailerOf)
        // The details stay open under the trailer.
        assertNotNull(c.state.value)
    }

    @Test fun `Trailer comes after Resume and Start over`() = runTest {
        val data = Fake().apply { place = stopped; fetched = FilmInfo(trailer = "dQw4w9WgXcQ") }
        val c = controller(data)
        c.open(film); runCurrent()
        assertEquals(3, c.s.buttons)
        c.onKey(RemoteKey.RIGHT); c.onKey(RemoteKey.RIGHT)
        assertEquals(2, c.s.button)
        assertEquals("dQw4w9WgXcQ", c.onKey(RemoteKey.OK).trailer)
        assertEquals("dQw4w9WgXcQ", c.tapButton(2).trailer)
        assertEquals(0L, c.tapButton(1).fromMs)
    }

    @Test fun `a trailer that arrives late does not move focus`() = runTest {
        val data = Fake().apply { place = stopped; hold = true; fetched = FilmInfo(trailer = "dQw4w9WgXcQ") }
        val c = controller(data)
        c.open(film); runCurrent()
        assertEquals(2, c.s.buttons)
        c.onKey(RemoteKey.RIGHT)
        assertEquals(1, c.s.button)
        data.waiting.toList().forEach { it.resume(Unit) }; runCurrent()
        assertEquals(3, c.s.buttons)
        assertEquals(1, c.s.button)
    }

    @Test fun `without a trailer there is no Trailer button`() = runTest {
        val data = Fake().apply { fetched = FilmInfo(plot = "No trailer.") }
        val c = controller(data)
        c.open(film); runCurrent()
        assertEquals(1, c.s.buttons)
        assertNull(c.tapButton(1).trailer)
    }

    @Test fun `a locked film offers no trailer either`() = runTest {
        val data = Fake().apply { held = FilmInfo(adult = true, trailer = "dQw4w9WgXcQ") }
        val c = controller(data)
        c.open(film); runCurrent()
        assertTrue(c.s.locked)
        assertNull(c.s.trailer)
        c.onKey(RemoteKey.RIGHT)
        assertNull(c.onKey(RemoteKey.OK).trailer)
        assertNull(c.tapButton(1).trailer)
    }

    // Review fixes: no trailer before the adult check settles (F4), focus on Trailer by name, touch.

    @Test fun `while adult titles are not played no Trailer shows until TMDB has answered`() = runTest {
        val data = Fake().apply {
            hold = true; held = FilmInfo(trailer = "dQw4w9WgXcQ"); early = FilmInfo(trailer = "dQw4w9WgXcQ")
            fetched = FilmInfo(trailer = "dQw4w9WgXcQ", adult = true)
        }
        val c = controller(data)
        c.open(film); runCurrent()
        assertTrue(c.s.loading)
        assertNull(c.s.trailer)
        assertEquals(1, c.s.buttons)
        assertNull(c.tapButton(1).trailer)
        data.waiting.toList().forEach { it.resume(Unit) }; runCurrent()
        assertTrue(c.s.locked)
        assertNull(c.s.trailer)
    }

    @Test fun `the trailer shows once TMDB has answered that it is not adult`() = runTest {
        val data = Fake().apply { hold = true; early = FilmInfo(trailer = "dQw4w9WgXcQ"); fetched = FilmInfo(trailer = "dQw4w9WgXcQ") }
        val c = controller(data)
        c.open(film); runCurrent()
        assertNull(c.s.trailer)
        data.waiting.toList().forEach { it.resume(Unit) }; runCurrent()
        assertEquals("dQw4w9WgXcQ", c.s.trailer)
    }

    @Test fun `with adult titles allowed the providers trailer shows at once`() = runTest {
        val data = Fake().apply { adultLocked = false; hold = true; early = FilmInfo(trailer = "dQw4w9WgXcQ") }
        val c = controller(data)
        c.open(film); runCurrent()
        assertTrue(c.s.loading)
        assertEquals("dQw4w9WgXcQ", c.s.trailer)
    }

    @Test fun `focus on Trailer comes back when a refresh drops the trailer for a moment`() = runTest {
        val data = Fake().apply { place = stopped; fetched = FilmInfo(trailer = "dQw4w9WgXcQ") }
        val c = controller(data)
        c.open(film); runCurrent()
        c.onKey(RemoteKey.RIGHT); c.onKey(RemoteKey.RIGHT)
        assertTrue(c.s.isTrailer(c.s.button))
        data.held = FilmInfo(plot = "No trailer this time.")
        c.recheck(); runCurrent()
        assertNull(c.s.trailer)
        assertEquals(1, c.s.button)
        data.held = FilmInfo(trailer = "dQw4w9WgXcQ")
        c.recheck(); runCurrent()
        assertTrue(c.s.isTrailer(c.s.button))
        // Moved off it meanwhile, focus stays where it was put.
        data.held = FilmInfo()
        c.recheck(); runCurrent()
        c.onKey(RemoteKey.LEFT)
        data.held = FilmInfo(trailer = "dQw4w9WgXcQ")
        c.recheck(); runCurrent()
        assertEquals(0, c.s.button)
    }

    @Test fun `a touch on a button moves focus there first`() = runTest {
        val data = Fake().apply { fetched = FilmInfo(trailer = "dQw4w9WgXcQ") }
        val c = controller(data)
        c.open(film); runCurrent()
        assertEquals(0, c.s.button)
        assertEquals("dQw4w9WgXcQ", c.tapButton(1).trailer)
        assertEquals(1, c.s.button)
        assertEquals(film, c.tapButton(0).play)
        assertEquals(0, c.s.button)
        // A touch on nothing moves nothing.
        c.tapButton(5)
        assertEquals(0, c.s.button)
    }
}
