package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.player.PlaybackState
import com.ielali.simpletv.player.TrackPicker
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

/** The film player's subtitles and soundtrack panel (M5 slice 5b, plan Q6). */
@OptIn(ExperimentalCoroutinesApi::class)
class FilmTracksTest {

    private val film = LibraryItem("item:sub:f:7", CatalogType.FILM, "sub", "7", "The Lantern Road", minutes = 112)
    private val key = film.playKey

    /** English and Arabic subtitles, Arabic and English soundtracks; nothing shown, Arabic playing. */
    private val report = TrackPicker.Report(
        subtitleLanguages = listOf("en", "ar"), audioLanguages = listOf("ar", "en"), subtitlesShown = null, audioShown = "ar",
    )

    private class Rig(val c: FilmPlayerController) {
        val chosen = mutableListOf<Pair<TrackKind, String?>>()
        val pauses = mutableListOf<Boolean>()
        init {
            c.chooseTrack = { kind, language -> chosen += kind to language }
            c.pause = { pauses += it }
        }
        val s get() = c.state.value!!
        val panel get() = s.tracks
    }

    private fun TestScope.playing(withReport: Boolean = true): Rig = Rig(FilmPlayerController(backgroundScope)).also {
        it.c.open(film)
        it.c.onStream(key, PlaybackState.PLAYING)
        if (withReport) it.c.onTracks(key, report)
        runCurrent()
    }

    private fun TrackPanel.focused() = rows[focus]

    @Test fun `MENU opens the panel with what the film carries and the chosen ones marked`() = runTest {
        val r = playing()
        assertNull(r.panel)
        assertTrue(r.c.onKey(RemoteKey.MENU).handled)
        val p = assertNotNull(r.panel)
        assertEquals(
            listOf(
                TrackRow(TrackKind.SUBTITLES, null, chosen = true),
                TrackRow(TrackKind.SUBTITLES, "en", chosen = false),
                TrackRow(TrackKind.SUBTITLES, "ar", chosen = false),
                TrackRow(TrackKind.SOUNDTRACK, "ar", chosen = true),
                TrackRow(TrackKind.SOUNDTRACK, "en", chosen = false),
            ),
            p.rows,
        )
        assertEquals(0, p.focus, "focus lands on the subtitles shown now")
        assertFalse(r.s.banner, "the panel is solid and stands in for the banner")
    }

    @Test fun `focus lands on the subtitles shown`() = runTest {
        val r = playing()
        r.c.onTracks(key, report.copy(subtitlesShown = "ar"))
        r.c.openTracks()
        assertEquals(TrackRow(TrackKind.SUBTITLES, "ar", chosen = true), r.panel!!.focused())
    }

    @Test fun `subtitles without a language offer On`() = runTest {
        val r = playing()
        r.c.onTracks(key, TrackPicker.Report(subtitlesUnlabelled = true))
        r.c.openTracks()
        assertEquals(
            listOf(TrackRow(TrackKind.SUBTITLES, null, chosen = true), TrackRow(TrackKind.SUBTITLES, TrackPicker.ANY, chosen = false)),
            r.panel!!.rows,
            "no soundtrack lines when the file names no language",
        )
    }

    @Test fun `before the tracks are known the panel offers Off alone`() = runTest {
        val r = playing(withReport = false)
        r.c.openTracks()
        assertEquals(listOf(TrackRow(TrackKind.SUBTITLES, null, chosen = true)), r.panel!!.rows)
        r.c.onTracks(key, report)
        assertEquals(5, r.panel!!.rows.size, "the lines fill in when the tracks are known")
    }

    @Test fun `up and down move without wrapping and OK chooses the line`() = runTest {
        val r = playing()
        r.c.onKey(RemoteKey.MENU)
        r.c.onKey(RemoteKey.UP)
        assertEquals(0, r.panel!!.focus)
        r.c.onKey(RemoteKey.DOWN)
        r.c.onKey(RemoteKey.DOWN, repeat = true)
        assertEquals(2, r.panel!!.focus)
        r.c.onKey(RemoteKey.OK)
        assertEquals(listOf<Pair<TrackKind, String?>>(TrackKind.SUBTITLES to "ar"), r.chosen)
        val rows = r.panel!!.rows
        assertTrue(rows[2].chosen)
        assertFalse(rows[0].chosen, "one subtitles line is marked at a time")
        assertTrue(rows[3].chosen, "the soundtrack's mark stays")
        repeat(5) { r.c.onKey(RemoteKey.DOWN) }
        assertEquals(4, r.panel!!.focus)
        r.c.onKey(RemoteKey.OK)
        assertEquals(TrackKind.SOUNDTRACK to "en", r.chosen.last())
        assertNotNull(r.panel, "the panel stays open for the other choice")
    }

    @Test fun `Off chooses no subtitles`() = runTest {
        val r = playing()
        r.c.onTracks(key, report.copy(subtitlesShown = "en"))
        r.c.openTracks()
        r.c.onKey(RemoteKey.UP)
        r.c.onKey(RemoteKey.OK)
        assertEquals(listOf<Pair<TrackKind, String?>>(TrackKind.SUBTITLES to null), r.chosen)
    }

    @Test fun `a held OK on the panel chooses nothing`() = runTest {
        val r = playing()
        r.c.openTracks()
        r.c.onKey(RemoteKey.OK, repeat = true)
        assertTrue(r.chosen.isEmpty())
    }

    @Test fun `what the TV then shows marks the lines and keeps the focus on its line`() = runTest {
        val r = playing()
        r.c.openTracks()
        r.c.onKey(RemoteKey.DOWN)
        r.c.onTracks(key, report.copy(subtitleLanguages = listOf("fr", "en", "ar"), subtitlesShown = "en"))
        val p = r.panel!!
        assertEquals(TrackRow(TrackKind.SUBTITLES, "en", chosen = true), p.focused())
    }

    @Test fun `another films tracks change nothing`() = runTest {
        val r = playing()
        r.c.openTracks()
        r.c.onTracks("item:film:sub:8", report.copy(subtitlesShown = "en"))
        assertTrue(r.panel!!.rows[0].chosen)
    }

    @Test fun `BACK and MENU close the panel and leave the film playing`() = runTest {
        val r = playing()
        r.c.openTracks()
        val back = r.c.onKey(RemoteKey.BACK)
        assertTrue(back.handled)
        assertNull(back.closed, "BACK closed the panel, not the film")
        assertNull(r.panel)
        assertEquals(FilmStage.PLAYING, r.s.stage)
        r.c.onKey(RemoteKey.MENU)
        r.c.onKey(RemoteKey.MENU)
        assertNull(r.panel)
    }

    @Test fun `arrows do not skip while the panel is open and numbers are still the shells`() = runTest {
        val r = playing()
        r.c.openTracks()
        r.c.onKey(RemoteKey.RIGHT)
        r.c.onKey(RemoteKey.LEFT)
        advanceTimeBy(FilmPlayerController.SKIP_SETTLE_MS + 1)
        assertNull(r.s.target)
        assertNotNull(r.panel)
        assertFalse(r.c.onKey(RemoteKey.DIGIT_4).handled)
        assertFalse(r.c.onKey(null).handled, "volume still reaches the TV")
    }

    @Test fun `the pause keys still pause under the panel`() = runTest {
        val r = playing()
        r.c.openTracks()
        r.c.onKey(RemoteKey.PLAY_PAUSE)
        assertEquals(listOf(true), r.pauses)
        assertEquals(FilmStage.PAUSED, r.s.stage)
        assertNotNull(r.panel)
        r.c.onKey(RemoteKey.BACK)
        assertTrue(r.s.banner, "paused, the banner shows again when the panel closes")
    }

    @Test fun `the panel opens only on a picture`() = runTest {
        val r = Rig(FilmPlayerController(backgroundScope))
        r.c.open(film)
        assertFalse(r.c.openTracks(), "not while loading")
        r.c.onKey(RemoteKey.MENU)
        assertNull(r.panel)
        r.c.onStream(key, PlaybackState.ERROR)
        assertFalse(r.c.openTracks(), "not on No signal")
    }

    @Test fun `No signal closes the panel`() = runTest {
        val r = playing()
        r.c.openTracks()
        r.c.onStream(key, PlaybackState.ERROR)
        assertNull(r.panel)
    }

    @Test fun `a film opened again starts without the last ones tracks`() = runTest {
        val r = playing()
        r.c.close()
        r.c.open(film)
        r.c.onStream(key, PlaybackState.PLAYING)
        r.c.openTracks()
        assertEquals(1, r.panel!!.rows.size)
    }

    @Test fun `the end closes the panel`() = runTest {
        val r = playing()
        r.c.openTracks()
        r.c.nextOf = { LibraryItem("item:sub:s:9", CatalogType.SERIES, "sub", "9", "Cedar Hill") to 0L }
        r.c.onEnded(key)
        assertEquals(FilmStage.NEXT, r.s.stage)
        assertNull(r.panel)
    }

    @Test fun `a touch on a line chooses it`() = runTest {
        val r = playing()
        r.c.openTracks()
        r.c.tapTrack(4)
        assertEquals(4, r.panel!!.focus)
        assertEquals(listOf<Pair<TrackKind, String?>>(TrackKind.SOUNDTRACK to "en"), r.chosen)
        r.c.tapTrack(9)
        assertEquals(1, r.chosen.size)
    }

    @Test fun `languages the choice cannot keep are not offered`() = runTest {
        val r = playing()
        r.c.onTracks(key, report.copy(subtitleLanguages = listOf("french (france)", "en"), audioLanguages = listOf("x-y z", "ar")))
        r.c.openTracks()
        assertEquals(listOf(null, "en", "ar"), r.panel!!.rows.map { it.language })
    }
}
