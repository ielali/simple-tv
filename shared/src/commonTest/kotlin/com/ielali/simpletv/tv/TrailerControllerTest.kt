package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.youtube.YouTubeReports
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A film's trailer full screen (M7b slice 5): YouTube's player, its refusal, BACK. */
@OptIn(ExperimentalCoroutinesApi::class)
class TrailerControllerTest {

    private val film = LibraryItem("item:sub:f:7", CatalogType.FILM, "sub", "7", "The Lantern Road")
    private val id = "dQw4w9WgXcQ"

    private fun TestScope.controller() = TrailerController(backgroundScope)

    private val TrailerController.s get() = state.value!!

    @Test fun `a trailer opens loading and plays when YouTube says so`() = runTest {
        val c = controller()
        c.open(film, id)
        val p = c.pageShown()
        assertEquals(TrailerStage.LOADING, c.s.stage)
        assertEquals(id, c.s.videoId)
        assertEquals(film, c.s.film)
        c.report(p, YouTubeReports.BUFFERING)
        assertEquals(TrailerStage.LOADING, c.s.stage)
        c.report(p, YouTubeReports.PLAYING)
        assertEquals(TrailerStage.PLAYING, c.s.stage)
        // Once playing, the wait for a picture is over: no refusal later.
        advanceTimeBy(TrailerController.LOAD_TIMEOUT_MS * 2); runCurrent()
        assertEquals(TrailerStage.PLAYING, c.s.stage)
    }

    @Test fun `YouTube refusing the trailer offers Watch on YouTube`() = runTest {
        val c = controller()
        c.open(film, id)
        c.report(c.pageShown(), YouTubeReports.STUCK)
        assertEquals(TrailerStage.REFUSED, c.s.stage)
    }

    @Test fun `a trailer with no picture in time counts as refused rather than a black screen`() = runTest {
        val c = controller()
        c.open(film, id)
        c.pageShown()
        advanceTimeBy(TrailerController.LOAD_TIMEOUT_MS - 1); runCurrent()
        assertEquals(TrailerStage.LOADING, c.s.stage)
        advanceTimeBy(2); runCurrent()
        assertEquals(TrailerStage.REFUSED, c.s.stage)
    }

    @Test fun `OK on a refused trailer opens it in the YouTube app`() = runTest {
        val c = controller()
        val asked = mutableListOf<String>()
        c.openApp = { asked += it; true }
        c.open(film, id)
        val p = c.pageShown()
        // Not before it is refused: OK over a playing trailer does nothing.
        c.report(p, YouTubeReports.PLAYING)
        assertTrue(c.onKey(RemoteKey.OK).handled)
        assertTrue(asked.isEmpty())
        c.report(p, YouTubeReports.STUCK)
        assertTrue(c.onKey(RemoteKey.OK).handled)
        assertEquals(listOf(id), asked)
        assertFalse(c.s.noApp)
        // A held OK does not open it again and again.
        c.onKey(RemoteKey.OK, repeat = true)
        assertEquals(1, asked.size)
    }

    @Test fun `without the YouTube app the TV says so`() = runTest {
        val c = controller()
        c.openApp = { false }
        c.open(film, id)
        c.report(c.pageShown(), YouTubeReports.STUCK)
        c.onKey(RemoteKey.OK)
        assertTrue(c.s.noApp)
        assertEquals(TrailerStage.REFUSED, c.s.stage)
    }

    @Test fun `BACK closes the trailer`() = runTest {
        val c = controller()
        c.open(film, id)
        val r = c.onKey(RemoteKey.BACK)
        assertTrue(r.handled)
        assertTrue(r.closed)
        assertNull(c.state.value)
        // A held BACK that began on the trailer does not reach the details under it.
        c.open(film, id)
        val held = c.onKey(RemoteKey.BACK, repeat = true)
        assertTrue(held.handled)
        assertNotNull(c.state.value)
    }

    @Test fun `the trailer ending returns to the details`() = runTest {
        val c = controller()
        c.open(film, id)
        val p = c.pageShown()
        c.report(p, YouTubeReports.PLAYING)
        c.report(p, YouTubeReports.ENDED)
        assertNull(c.state.value)
        // Its wait for a picture is gone with it.
        advanceTimeBy(TrailerController.LOAD_TIMEOUT_MS * 2); runCurrent()
        assertNull(c.state.value)
    }

    @Test fun `numbers volume and HOME are not the trailers`() = runTest {
        val c = controller()
        c.open(film, id)
        // The shell tunes My channels with a number (F3); volume, mute and power have no name (A1).
        assertFalse(c.onKey(RemoteKey.DIGIT_5).handled)
        assertFalse(c.onKey(null).handled)
        assertFalse(c.onKey(RemoteKey.HOME).handled)
        // The rest is kept: nothing under the trailer moves.
        for (k in listOf(RemoteKey.LEFT, RemoteKey.RIGHT, RemoteKey.UP, RemoteKey.DOWN, RemoteKey.MENU, RemoteKey.INFO)) {
            assertTrue(c.onKey(k).handled, "$k")
        }
        assertEquals(TrailerStage.LOADING, c.s.stage)
    }

    @Test fun `reports after the trailer closed or for a closed one change nothing`() = runTest {
        val c = controller()
        c.open(film, id)
        val p = c.pageShown()
        c.close()
        c.report(p, YouTubeReports.PLAYING)
        assertNull(c.state.value)
        // A new opening starts loading again, with a new attempt for its page.
        c.open(film, id)
        val first = c.s.attempt
        c.close()
        c.open(film, id)
        assertTrue(c.s.attempt != first)
        assertEquals(TrailerStage.LOADING, c.s.stage)
    }

    // Review fixes: every page its own wait (A2), old pages' reports, the hand-off's check (F4).

    @Test fun `every new page of the trailer waits for its own picture and never stays black`() = runTest {
        val c = controller()
        c.open(film, id)
        val first = c.pageShown()
        c.report(first, YouTubeReports.PLAYING)
        assertEquals(TrailerStage.PLAYING, c.s.stage)
        // HOME: the page is let go. Nothing is refused while Telly is away.
        c.pageGone(first)
        advanceTimeBy(TrailerController.LOAD_TIMEOUT_MS * 2); runCurrent()
        assertEquals(TrailerStage.PLAYING, c.s.stage)
        // Back in front, a new page loads the trailer again, with a wait of its own.
        c.pageShown()
        assertEquals(TrailerStage.LOADING, c.s.stage)
        advanceTimeBy(TrailerController.LOAD_TIMEOUT_MS - 1); runCurrent()
        assertEquals(TrailerStage.LOADING, c.s.stage)
        advanceTimeBy(2); runCurrent()
        assertEquals(TrailerStage.REFUSED, c.s.stage)
    }

    @Test fun `a refused trailer stays refused when its screen comes back`() = runTest {
        val c = controller()
        c.open(film, id)
        c.report(c.pageShown(), YouTubeReports.STUCK)
        c.pageShown()
        assertEquals(TrailerStage.REFUSED, c.s.stage)
    }

    @Test fun `reports from an earlier page change nothing for the trailer on screen`() = runTest {
        val c = controller()
        c.open(film, id)
        val old = c.pageShown()
        c.close()
        c.open(film, id)
        val now = c.pageShown()
        c.report(old, YouTubeReports.STUCK)
        c.report(old, YouTubeReports.PLAYING)
        assertEquals(TrailerStage.LOADING, c.s.stage)
        c.report(now, YouTubeReports.PLAYING)
        c.report(old, YouTubeReports.ENDED)
        assertEquals(TrailerStage.PLAYING, c.s.stage)
        // A page let go says nothing more either, even before the next one comes.
        c.pageGone(now)
        c.report(now, YouTubeReports.ENDED)
        assertNotNull(c.state.value)
    }

    @Test fun `Watch on YouTube hands nothing off while the title may not be played`() = runTest {
        val c = controller()
        val asked = mutableListOf<String>()
        var may = false
        c.openApp = { asked += it; true }
        c.mayHandOff = { may }
        c.open(film, id)
        c.report(c.pageShown(), YouTubeReports.STUCK)
        c.onKey(RemoteKey.OK)
        c.tapWatch()
        assertTrue(asked.isEmpty())
        assertFalse(c.s.noApp)
        may = true
        c.onKey(RemoteKey.OK)
        assertEquals(listOf(id), asked)
    }
}
