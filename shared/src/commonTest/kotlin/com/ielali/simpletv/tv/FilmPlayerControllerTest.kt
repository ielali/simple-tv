package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.player.PlaybackState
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

/** Full mode's film player (M5 slice 2, plan Q3): Loading, playing, Paused, No signal, skips. */
@OptIn(ExperimentalCoroutinesApi::class)
class FilmPlayerControllerTest {

    private val film = LibraryItem("item:sub:f:7", CatalogType.FILM, "sub", "7", "The Lantern Road", minutes = 112)
    private val key = film.playKey
    private val hour = 3_600_000L

    private class Rig(val c: FilmPlayerController) {
        val pauses = mutableListOf<Boolean>()
        val seeks = mutableListOf<Long>()
        val ended = mutableListOf<FilmClosed>()
        val saved = mutableListOf<FilmClosed>()
        init {
            c.pause = { pauses += it }
            c.seek = { seeks += it }
            c.ended = { ended += it }
            c.saved = { saved += it }
        }
        val s get() = c.state.value!!
    }

    private fun TestScope.rig(): Rig = Rig(FilmPlayerController(backgroundScope))

    /** A film open and playing at [at] of two hours. */
    private fun TestScope.playing(at: Long = 0L): Rig = rig().also {
        it.c.open(film)
        it.c.onStream(key, PlaybackState.PLAYING)
        it.c.onProgress(key, at, 2 * hour)
        runCurrent()
    }

    @Test fun `the films key is a catalog items and never a lineup channels`() {
        // "item:" keeps the lineup page's failing-channel flag off it (TvViewModel), and no
        // subscription is called "film", so it is no live channel's key either.
        assertEquals("item:film:sub:7", key)
    }

    @Test fun `a film opened again is a new one to play and starts where it is told`() = runTest {
        val r = rig()
        r.c.open(film)
        val first = r.s.session
        assertEquals(0L, r.s.startMs)
        r.c.close()
        r.c.open(film, startMs = 90_000)
        assertTrue(r.s.session != first)
        assertEquals(90_000L, r.s.startMs)
        assertEquals(90_000L, r.s.positionMs)
    }

    @Test fun `it opens on Loading and the picture brings the banner for a while`() = runTest {
        val r = rig()
        assertNull(r.c.state.value)
        r.c.open(film)
        assertEquals(FilmStage.LOADING, r.s.stage)
        assertFalse(r.s.banner)
        r.c.onStream(key, PlaybackState.TUNING)
        assertEquals(FilmStage.LOADING, r.s.stage)
        r.c.onStream(key, PlaybackState.PLAYING)
        assertEquals(FilmStage.PLAYING, r.s.stage)
        assertTrue(r.s.banner)
        advanceTimeBy(FilmPlayerController.BANNER_MS + 1)
        assertFalse(r.s.banner)
    }

    @Test fun `Loading turns into No signal after fifteen seconds and the picture clears it`() = runTest {
        val r = rig()
        r.c.open(film)
        advanceTimeBy(FilmPlayerController.NO_SIGNAL_AFTER_MS - 1)
        assertEquals(FilmStage.LOADING, r.s.stage)
        advanceTimeBy(2)
        assertEquals(FilmStage.NO_SIGNAL, r.s.stage)
        r.c.onStream(key, PlaybackState.PLAYING)
        assertEquals(FilmStage.PLAYING, r.s.stage)
    }

    @Test fun `an error shows No signal and the film carries on when the picture is back`() = runTest {
        val r = playing(at = 10 * 60_000L)
        r.c.onStream(key, PlaybackState.ERROR)
        assertEquals(FilmStage.NO_SIGNAL, r.s.stage)
        assertFalse(r.s.banner)
        // The engine retries from where it stopped; the place is kept on screen meanwhile.
        assertEquals(10 * 60_000L, r.s.positionMs)
        r.c.onStream(key, PlaybackState.REBUFFERING)
        assertEquals(FilmStage.PLAYING, r.s.stage)
        // Nothing asked the engine to move.
        assertTrue(r.seeks.isEmpty())
    }

    @Test fun `what the engine says about another channel is not this films`() = runTest {
        val r = rig()
        r.c.open(film)
        r.c.onStream("lineup-3", PlaybackState.PLAYING)
        r.c.onProgress("lineup-3", 5_000, 60_000)
        r.c.onEnded("lineup-3")
        assertEquals(FilmStage.LOADING, r.s.stage)
        assertEquals(0L, r.s.positionMs)
        assertTrue(r.ended.isEmpty())
    }

    @Test fun `OK pauses and carries on`() = runTest {
        val r = playing()
        advanceTimeBy(FilmPlayerController.BANNER_MS + 1)
        assertTrue(r.c.onKey(RemoteKey.OK).handled)
        assertEquals(FilmStage.PAUSED, r.s.stage)
        assertTrue(r.c.paused)
        assertEquals(listOf(true), r.pauses)
        // The banner stays for as long as the film is paused.
        advanceTimeBy(FilmPlayerController.BANNER_MS * 3)
        assertTrue(r.s.banner)
        r.c.onKey(RemoteKey.OK)
        assertEquals(FilmStage.PLAYING, r.s.stage)
        assertFalse(r.c.paused)
        assertEquals(listOf(true, false), r.pauses)
        advanceTimeBy(FilmPlayerController.BANNER_MS + 1)
        assertFalse(r.s.banner)
    }

    @Test fun `the media keys do what they say`() = runTest {
        val r = playing()
        r.c.onKey(RemoteKey.PAUSE)
        assertEquals(FilmStage.PAUSED, r.s.stage)
        r.c.onKey(RemoteKey.PAUSE)
        assertEquals(FilmStage.PAUSED, r.s.stage)
        r.c.onKey(RemoteKey.PLAY)
        assertEquals(FilmStage.PLAYING, r.s.stage)
        r.c.onKey(RemoteKey.PLAY_PAUSE)
        assertEquals(FilmStage.PAUSED, r.s.stage)
        assertEquals(listOf(true, false, true), r.pauses)
        r.c.onKey(RemoteKey.FAST_FORWARD)
        assertEquals(FilmPlayerController.SKIP_MS, r.s.target)
        r.c.onKey(RemoteKey.REWIND)
        assertEquals(0L, r.s.target)
    }

    @Test fun `a held OK pauses once`() = runTest {
        val r = playing()
        r.c.onKey(RemoteKey.OK)
        repeat(5) { assertTrue(r.c.onKey(RemoteKey.OK, repeat = true).handled) }
        assertEquals(listOf(true), r.pauses)
    }

    @Test fun `skips add up and the picture jumps once after the last press`() = runTest {
        val r = playing(at = 60_000L)
        r.c.onKey(RemoteKey.RIGHT)
        r.c.onKey(RemoteKey.RIGHT)
        r.c.onKey(RemoteKey.RIGHT)
        assertEquals(90_000L, r.s.target)
        assertTrue(r.s.banner)
        assertTrue(r.seeks.isEmpty())
        advanceTimeBy(FilmPlayerController.SKIP_SETTLE_MS - 1)
        // A press within the half second starts the wait again.
        r.c.onKey(RemoteKey.LEFT)
        assertEquals(80_000L, r.s.target)
        advanceTimeBy(FilmPlayerController.SKIP_SETTLE_MS - 1)
        assertTrue(r.seeks.isEmpty())
        advanceTimeBy(2)
        assertEquals(listOf(80_000L), r.seeks)
        assertNull(r.s.target)
        assertEquals(80_000L, r.s.positionMs)
        // The banner goes a while after the jump.
        assertTrue(r.s.banner)
        advanceTimeBy(FilmPlayerController.BANNER_MS + 1)
        assertFalse(r.s.banner)
    }

    @Test fun `the place the engine reports does not move the banner off a skip on its way`() = runTest {
        val r = playing(at = 60_000L)
        r.c.onKey(RemoteKey.RIGHT)
        r.c.onProgress(key, 60_400L, 2 * hour)
        assertEquals(70_000L, r.s.target)
        assertEquals(70_000L, r.s.shownMs)
    }

    @Test fun `skips stop at both ends`() = runTest {
        val r = playing(at = 4_000L)
        r.c.onKey(RemoteKey.LEFT)
        assertEquals(0L, r.s.target)
        r.c.onKey(RemoteKey.LEFT)
        assertEquals(0L, r.s.target)
        advanceTimeBy(FilmPlayerController.SKIP_SETTLE_MS + 1)
        assertEquals(listOf(0L), r.seeks)
        // Near the end: never onto the very end, which would close the film under the viewer.
        r.c.onProgress(key, 2 * hour - 8_000L, 2 * hour)
        r.c.onKey(RemoteKey.RIGHT)
        assertEquals(2 * hour - FilmPlayerController.END_GUARD_MS, r.s.target)
        r.c.onKey(RemoteKey.RIGHT)
        assertEquals(2 * hour - FilmPlayerController.END_GUARD_MS, r.s.target)
    }

    @Test fun `a held arrow skips ten seconds then thirty then two minutes`() = runTest {
        val r = playing(at = 0L)
        r.c.onKey(RemoteKey.RIGHT)
        assertEquals(10_000L, r.s.target)
        // Not every repeat acts: a remote sends them faster than a viewer can follow.
        repeat(FilmPlayerController.REPEATS_PER_STEP - 1) { r.c.onKey(RemoteKey.RIGHT, repeat = true) }
        assertEquals(10_000L, r.s.target)
        r.c.onKey(RemoteKey.RIGHT, repeat = true)
        assertEquals(20_000L, r.s.target)
        fun steps(n: Int) = repeat(n * FilmPlayerController.REPEATS_PER_STEP) { r.c.onKey(RemoteKey.RIGHT, repeat = true) }
        steps(FilmPlayerController.SLOW_STEPS - 1)
        val slow = (1 + FilmPlayerController.SLOW_STEPS) * 10_000L
        assertEquals(slow, r.s.target)
        steps(1)
        assertEquals(slow + 30_000L, r.s.target)
        steps(FilmPlayerController.MEDIUM_STEPS - 1)
        val medium = slow + FilmPlayerController.MEDIUM_STEPS * 30_000L
        assertEquals(medium, r.s.target)
        steps(1)
        assertEquals(medium + 120_000L, r.s.target)
        // Let go and pressed again: ten seconds again.
        r.c.onKey(RemoteKey.RIGHT)
        assertEquals(medium + 130_000L, r.s.target)
        assertTrue(r.seeks.isEmpty())
    }

    @Test fun `the arrows do not mirror and do nothing before the picture`() = runTest {
        val r = rig()
        r.c.open(film)
        assertTrue(r.c.onKey(RemoteKey.RIGHT).handled)
        assertNull(r.s.target)
        assertTrue(r.c.onKey(RemoteKey.OK).handled)
        assertEquals(FilmStage.LOADING, r.s.stage)
        assertTrue(r.pauses.isEmpty())
    }

    @Test fun `up down and INFO show the banner`() = runTest {
        val r = playing()
        advanceTimeBy(FilmPlayerController.BANNER_MS + 1)
        for (k in listOf(RemoteKey.UP, RemoteKey.DOWN, RemoteKey.INFO)) {
            assertTrue(r.c.onKey(k).handled)
            assertTrue(r.s.banner)
            advanceTimeBy(FilmPlayerController.BANNER_MS + 1)
            assertFalse(r.s.banner)
        }
    }

    @Test fun `BACK closes and reports the place`() = runTest {
        val r = playing(at = 25 * 60_000L)
        val res = r.c.onKey(RemoteKey.BACK)
        assertTrue(res.handled)
        assertEquals(FilmClosed(film, 25 * 60_000L, 2 * hour, ended = false), res.closed)
        assertNull(r.c.state.value)
        assertFalse(r.c.paused)
    }

    @Test fun `BACK while a skip is on its way reports where the film was`() = runTest {
        val r = playing(at = 60_000L)
        r.c.onKey(RemoteKey.RIGHT)
        assertEquals(70_000L, r.s.shownMs)
        val closed = r.c.onKey(RemoteKey.BACK).closed
        // The picture never jumped: the place is the one the film reached, not the one on the banner.
        assertEquals(60_000L, closed?.positionMs)
        advanceTimeBy(FilmPlayerController.SKIP_SETTLE_MS + 1)
        // Closed: the engine is not asked to move for a film that is gone.
        assertTrue(r.seeks.isEmpty())
    }

    @Test fun `a held arrow jumps half a second after its last repeat`() = runTest {
        val r = playing(at = 0L)
        r.c.onKey(RemoteKey.RIGHT)
        // A slow remote, held for six seconds: a repeat every 150 ms, so a step only every 600 ms,
        // longer than the picture waits. The repeats between two steps still say the arrow is down.
        repeat(40) {
            advanceTimeBy(150)
            r.c.onKey(RemoteKey.RIGHT, repeat = true)
            assertTrue(r.seeks.isEmpty())
        }
        // Ten steps in all: five of ten seconds, five of thirty, after the first press.
        val to = 10_000L + 5 * 10_000L + 5 * 30_000L
        // Let go two repeats after the last step: the wait counts from the last of those.
        repeat(2) { advanceTimeBy(150); r.c.onKey(RemoteKey.RIGHT, repeat = true) }
        assertEquals(to, r.s.target)
        advanceTimeBy(FilmPlayerController.SKIP_SETTLE_MS - 1)
        assertTrue(r.seeks.isEmpty())
        advanceTimeBy(2)
        assertEquals(listOf(to), r.seeks)
        assertNull(r.s.target)
    }

    @Test fun `a held arrow still waits for its last repeat when the signal goes`() = runTest {
        val r = playing(at = 0L)
        r.c.onKey(RemoteKey.RIGHT)
        advanceTimeBy(100)
        r.c.onStream(key, PlaybackState.ERROR)
        assertEquals(FilmStage.NO_SIGNAL, r.s.stage)
        // The arrow is still down: its repeats take no step without a picture, and the jump waits for them.
        repeat(5) {
            advanceTimeBy(150)
            r.c.onKey(RemoteKey.RIGHT, repeat = true)
            assertTrue(r.seeks.isEmpty())
        }
        assertEquals(10_000L, r.s.target)
        assertFalse(r.s.banner)
        advanceTimeBy(FilmPlayerController.SKIP_SETTLE_MS - 1)
        assertTrue(r.seeks.isEmpty())
        advanceTimeBy(2)
        assertEquals(listOf(10_000L), r.seeks)
    }

    @Test fun `an arrow with no picture and no skip on its way does nothing`() = runTest {
        val r = playing(at = 0L)
        r.c.onStream(key, PlaybackState.ERROR)
        r.c.onKey(RemoteKey.RIGHT)
        r.c.onKey(RemoteKey.RIGHT, repeat = true)
        advanceTimeBy(FilmPlayerController.SKIP_SETTLE_MS + 1)
        assertTrue(r.seeks.isEmpty())
        assertNull(r.s.target)
    }

    @Test fun `a repeat with no skip on its way starts none`() = runTest {
        val r = playing(at = 0L)
        r.c.onKey(RemoteKey.RIGHT)
        advanceTimeBy(FilmPlayerController.SKIP_SETTLE_MS + 1)
        assertEquals(listOf(10_000L), r.seeks)
        // Still held, between two steps: nothing is on its way, and nothing jumps.
        r.c.onKey(RemoteKey.RIGHT, repeat = true)
        advanceTimeBy(FilmPlayerController.SKIP_SETTLE_MS + 1)
        assertEquals(listOf(10_000L), r.seeks)
        assertNull(r.s.target)
    }

    @Test fun `a held BACK does not close`() = runTest {
        val r = playing()
        assertTrue(r.c.onKey(RemoteKey.BACK, repeat = true).handled)
        assertNotNull(r.c.state.value)
    }

    @Test fun `the end closes and says so`() = runTest {
        val r = playing(at = 2 * hour - 1_000L)
        r.c.onEnded(key)
        assertNull(r.c.state.value)
        assertEquals(listOf(FilmClosed(film, 2 * hour, 2 * hour, ended = true)), r.ended)
    }

    @Test fun `a film that cannot be played says so and BACK still closes`() = runTest {
        val r = rig()
        r.c.open(film)
        r.c.cannotPlay(key)
        assertEquals(FilmStage.UNAVAILABLE, r.s.stage)
        advanceTimeBy(FilmPlayerController.NO_SIGNAL_AFTER_MS + 1)
        assertEquals(FilmStage.UNAVAILABLE, r.s.stage)
        // A late word from the engine about the channel before does not bring a picture.
        r.c.onStream(key, PlaybackState.PLAYING)
        assertEquals(FilmStage.UNAVAILABLE, r.s.stage)
        assertNotNull(r.c.onKey(RemoteKey.BACK).closed)
    }

    @Test fun `unnamed keys and the number keys are not kept`() = runTest {
        val r = playing()
        // Volume, mute and power have no name here and reach the TV (A1).
        assertFalse(r.c.onKey(null).handled)
        // The shell closes the film and tunes My channels (F3).
        assertFalse(r.c.onKey(RemoteKey.DIGIT_4).handled)
        assertFalse(r.c.onKey(RemoteKey.HOME).handled)
        // Kept so they do nothing else: the subtitles panel (slice 5) and the next episode (slice 4).
        assertTrue(r.c.onKey(RemoteKey.MENU).handled)
        assertTrue(r.c.onKey(RemoteKey.NEXT).handled)
        assertTrue(r.c.onKey(RemoteKey.CHANNEL_UP).handled)
        assertNotNull(r.c.state.value)
    }

    @Test fun `closed it keeps no key`() = runTest {
        val r = rig()
        assertFalse(r.c.onKey(RemoteKey.OK).handled)
        assertNull(r.c.close())
    }

    @Test fun `opening another film starts again from Loading`() = runTest {
        val r = playing(at = 60_000L)
        r.c.onKey(RemoteKey.OK)
        val other = film.copy(key = "item:sub:f:8", itemId = "8", name = "Salt and Smoke")
        r.c.open(other)
        assertEquals(other, r.s.film)
        assertEquals(FilmStage.LOADING, r.s.stage)
        assertEquals(0L, r.s.positionMs)
        assertFalse(r.c.paused)
    }

    // Where the film stopped (slice 3): saved every 15 s, on pause, on closing, at the end, and when Telly leaves.

    @Test fun `the place is saved every 15 seconds while the film plays`() = runTest {
        val r = playing(at = 60_000)
        advanceTimeBy(FilmPlayerController.SAVE_EVERY_MS - 1); runCurrent()
        assertTrue(r.saved.isEmpty())
        r.c.onProgress(key, 75_000, 2 * hour)
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf(75_000L), r.saved.map { it.positionMs })
        assertEquals(2 * hour, r.saved.single().durationMs)
        assertFalse(r.saved.single().ended)
        advanceTimeBy(FilmPlayerController.SAVE_EVERY_MS); runCurrent()
        assertEquals(2, r.saved.size)
    }

    @Test fun `nothing is saved while paused or without a picture except at the pause`() = runTest {
        val r = playing(at = 60_000)
        r.c.onKey(RemoteKey.OK)
        assertEquals(listOf(60_000L), r.saved.map { it.positionMs })
        advanceTimeBy(3 * FilmPlayerController.SAVE_EVERY_MS); runCurrent()
        assertEquals(1, r.saved.size)
        r.c.onKey(RemoteKey.OK)
        r.c.onStream(key, PlaybackState.ERROR)
        advanceTimeBy(3 * FilmPlayerController.SAVE_EVERY_MS); runCurrent()
        assertEquals(1, r.saved.size)
    }

    @Test fun `closing saves where the film reached and not where a skip was heading`() = runTest {
        val r = playing(at = 600_000)
        r.c.onKey(RemoteKey.RIGHT)
        val closed = r.c.onKey(RemoteKey.BACK).closed
        assertEquals(600_000L, closed?.positionMs)
        assertEquals(listOf(600_000L), r.saved.map { it.positionMs })
    }

    @Test fun `a film closed before its picture came saves nothing`() = runTest {
        val r = rig()
        r.c.open(film, startMs = 90_000)
        r.c.onStream(key, PlaybackState.ERROR)
        r.c.close()
        assertTrue(r.saved.isEmpty())
        r.c.open(film)
        r.c.cannotPlay(key)
        r.c.screenGone()
        r.c.close()
        assertTrue(r.saved.isEmpty())
    }

    @Test fun `the end is saved as the end`() = runTest {
        val r = playing(at = 2 * hour - 1_000)
        r.c.onEnded(key)
        assertTrue(r.saved.single().ended)
        assertEquals(2 * hour, r.saved.single().positionMs)
        assertEquals(1, r.ended.size)
        advanceTimeBy(3 * FilmPlayerController.SAVE_EVERY_MS); runCurrent()
        assertEquals(1, r.saved.size)
    }

    @Test fun `leaving the screen saves the place and the film stays open`() = runTest {
        val r = playing(at = 300_000)
        r.c.screenGone()
        assertEquals(listOf(300_000L), r.saved.map { it.positionMs })
        assertNotNull(r.c.state.value)
    }

    @Test fun `nothing is saved every 15 seconds while Telly is off the screen`() = runTest {
        val r = playing(at = 300_000)
        r.c.screenGone()
        advanceTimeBy(5 * FilmPlayerController.SAVE_EVERY_MS); runCurrent()
        assertEquals(1, r.saved.size)
        r.c.screenBack()
        advanceTimeBy(FilmPlayerController.SAVE_EVERY_MS); runCurrent()
        assertEquals(2, r.saved.size)
    }

    @Test fun `a pause or a close keeps the engines position at that moment`() = runTest {
        val r = playing(at = 29_600)
        // The last report said 29.6 s; the engine has gone on to 30.1 s since.
        r.c.reading = { k -> if (k == key) 30_100L to 2 * hour else null }
        r.c.onKey(RemoteKey.OK)
        assertEquals(30_100L, r.saved.last().positionMs)
        assertEquals(2 * hour, r.saved.last().durationMs)
        r.c.reading = { k -> if (k == key) 30_400L to 2 * hour else null }
        r.c.onKey(RemoteKey.BACK)
        assertEquals(30_400L, r.saved.last().positionMs)
    }

    @Test fun `without a reading from the engine the last report is kept`() = runTest {
        val r = playing(at = 300_000)
        r.c.reading = { null }
        r.c.close()
        assertEquals(300_000L, r.saved.single().positionMs)
    }

    @Test fun `a film opened again saves under its new session only`() = runTest {
        val r = playing(at = 300_000)
        r.c.close()
        r.c.open(film, startMs = 300_000)
        advanceTimeBy(3 * FilmPlayerController.SAVE_EVERY_MS); runCurrent()
        // No picture yet in the new session: nothing more than the close.
        assertEquals(1, r.saved.size)
    }

    // An episode's end (M5 slice 4, plan Q5).

    private val show = LibraryItem("item:sub:s:40", CatalogType.SERIES, "sub", "40", "Cedar Hill")
    private val e3 = show.copy(key = "e3", episode = EpisodeTag("b3", 2, 3, "The Cedar Road"))
    private val e4 = show.copy(key = "e4", episode = EpisodeTag("b4", 2, 4, "Borrowed Light"))

    /** Episode 3 playing at the end of its hour, with episode 4 after it from [from]. */
    private fun TestScope.episodeEnding(from: Long = 0L): Rig = rig().also {
        it.c.nextOf = { ep -> if (ep.episode?.id == "b3") e4 to from else null }
        it.c.open(e3)
        it.c.onStream(e3.playKey, PlaybackState.PLAYING)
        it.c.onProgress(e3.playKey, hour - 1_000, hour)
        runCurrent()
    }

    @Test fun `an episode ending shows Next for 10 seconds then plays it`() = runTest {
        val r = episodeEnding(from = 120_000)
        r.c.onEnded(e3.playKey)
        assertEquals(FilmStage.NEXT, r.s.stage)
        assertEquals(e4, r.s.next)
        assertEquals(10, r.s.countdown)
        // It counted as watched.
        assertTrue(r.saved.last().ended)
        assertEquals(1, r.ended.size)
        // The engine's word on the finished episode changes nothing now.
        r.c.onStream(e3.playKey, PlaybackState.PLAYING)
        assertEquals(FilmStage.NEXT, r.s.stage)
        advanceTimeBy(3_001)
        assertEquals(7, r.s.countdown)
        advanceTimeBy(7_000)
        runCurrent()
        assertEquals(e4, r.s.film)
        assertEquals(FilmStage.LOADING, r.s.stage)
        assertEquals(120_000L, r.s.startMs)
    }

    @Test fun `OK plays the next episode at once and BACK returns to the series`() = runTest {
        val r = episodeEnding()
        r.c.onEnded(e3.playKey)
        assertTrue(r.c.onKey(RemoteKey.RIGHT).handled)
        assertTrue(r.c.onKey(RemoteKey.OK, repeat = true).handled)
        assertEquals(FilmStage.NEXT, r.s.stage)
        r.c.onKey(RemoteKey.OK)
        assertEquals(e4, r.s.film)
        val saves = r.saved.size
        val again = episodeEnding()
        again.c.onEnded(e3.playKey)
        assertNotNull(again.c.onKey(RemoteKey.BACK).closed)
        assertNull(again.c.state.value)
        advanceTimeBy(20_000)
        assertNull(again.c.state.value)
        // Nothing more was kept for the episode that ended.
        assertEquals(saves, r.saved.size)
        assertFalse(again.c.onKey(RemoteKey.DIGIT_2).handled)
    }

    @Test fun `after the last episode the player closes`() = runTest {
        val r = rig()
        r.c.nextOf = { null }
        r.c.open(e4)
        r.c.onStream(e4.playKey, PlaybackState.PLAYING)
        r.c.onEnded(e4.playKey)
        assertNull(r.c.state.value)
        assertEquals(1, r.ended.size)
    }

    @Test fun `the next episode does not start while Telly is off the screen`() = runTest {
        val r = episodeEnding()
        r.c.onEnded(e3.playKey)
        r.c.screenGone()
        assertEquals(0, r.s.countdown)
        advanceTimeBy(30_000)
        assertEquals(FilmStage.NEXT, r.s.stage)
        r.c.screenBack()
        r.c.onKey(RemoteKey.OK)
        assertEquals(e4, r.s.film)
    }

    @Test fun `an episodes key is not its series or a films`() {
        assertEquals("item:episode:sub:40:b3", e3.playKey)
        assertEquals("item:film:sub:40", show.copy(type = CatalogType.FILM).playKey)
    }
}
