package com.ielali.simpletv.player

import com.ielali.simpletv.data.AppSettings
import com.ielali.simpletv.data.SettingsMerge
import com.ielali.simpletv.player.TrackPicker.Track
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The household's subtitles and soundtrack for Full mode's films and series (M5 slice 5b, plan Q6). */
class TrackChoiceTest {

    private fun patch(text: String) = Json.parseToJsonElement(text) as JsonObject

    @Test fun `films and series start with no subtitles and the soundtrack they come with`() {
        val s = AppSettings()
        assertNull(s.filmSubtitles)
        assertNull(s.filmAudio)
        assertEquals(TrackPicker.Wish(null, null), s.filmTracks)
    }

    @Test fun `the page sets them and they are cleaned`() {
        val merged = SettingsMerge.merge(AppSettings(), patch("""{"filmSubtitles": " ARA ", "filmAudio": "en-GB"}"""))
        assertEquals("ar", merged.filmSubtitles)
        assertEquals("en", merged.filmAudio)
        assertEquals(TrackPicker.Wish("ar", "en"), merged.filmTracks)
    }

    @Test fun `any is a subtitles choice only`() {
        val merged = SettingsMerge.merge(AppSettings(), patch("""{"filmSubtitles": "any", "filmAudio": "any"}"""))
        assertEquals(TrackPicker.ANY, merged.filmSubtitles)
        assertNull(merged.filmAudio)
    }

    @Test fun `blank or undetermined or odd values turn into none`() {
        for (v in listOf("\"\"", "\"und\"", "null", "\"<b>\"", "\"a\"", "\"averyverylongtag\"")) {
            val merged = SettingsMerge.merge(AppSettings(filmSubtitles = "en", filmAudio = "ar"), patch("""{"filmSubtitles": $v, "filmAudio": $v}"""))
            assertNull(merged.filmSubtitles, v)
            assertNull(merged.filmAudio, v)
        }
    }

    @Test fun `a film without the households language shows no subtitles and plays its own sound`() {
        val subs = listOf(Track(2, 0, "fre"), Track(3, 0, "spa", isDefault = true))
        val audio = listOf(Track(1, 0, "spa", isDefault = true))
        val wish = AppSettings(filmSubtitles = "en", filmAudio = "en").filmTracks
        assertEquals(TrackPicker.Choice.Off, TrackPicker.subtitles(subs, wish.subtitles))
        assertEquals(TrackPicker.Choice.Keep, TrackPicker.audio(audio, wish.audio))
        val r = TrackPicker.report(subs, audio, wish)
        assertNull(r.subtitlesShown)
        assertTrue(r.subtitlesMissing)
        assertTrue(r.audioMissing)
    }

    @Test fun `with the players selection the report says what it really plays`() {
        // Neither soundtrack is the file's default: the player chose English (the TV's language), not the first.
        val audio = listOf(Track(1, 0, "spa"), Track(1, 1, "eng", selected = true))
        val subs = listOf(Track(2, 0, null, selected = true), Track(3, 0, "eng", isDefault = true))
        val r = TrackPicker.report(subs, audio, TrackPicker.Wish(TrackPicker.ANY, null), selection = true)
        assertEquals("en", r.audioShown)
        assertEquals("", r.subtitlesShown, "the subtitles shown name no language")
        assertNull(TrackPicker.report(subs.map { it.copy(selected = false) }, audio, TrackPicker.Wish(null, null), selection = true).subtitlesShown)
    }

    @Test fun `the report says which soundtrack plays`() {
        val audio = listOf(Track(1, 0, "eng"), Track(1, 1, "ara", isDefault = true))
        assertEquals("en", TrackPicker.report(emptyList(), audio, TrackPicker.Wish(null, "en")).audioShown)
        assertEquals("ar", TrackPicker.report(emptyList(), audio, TrackPicker.Wish(null, null)).audioShown, "as it comes: its default")
        assertEquals("ar", TrackPicker.report(emptyList(), audio, TrackPicker.Wish(null, "fr")).audioShown)
        assertEquals("en", TrackPicker.report(emptyList(), listOf(Track(1, 0, "eng"), Track(1, 1, "ara")), TrackPicker.Wish(null, null)).audioShown, "else its first")
        assertNull(TrackPicker.report(emptyList(), emptyList(), TrackPicker.Wish(null, null)).audioShown)
    }

    @Test fun `the report says when subtitles name no language`() {
        assertTrue(TrackPicker.report(listOf(Track(2, 0, null), Track(3, 0, "en")), emptyList(), TrackPicker.Wish(null, null)).subtitlesUnlabelled)
        assertFalse(TrackPicker.report(listOf(Track(3, 0, "en")), emptyList(), TrackPicker.Wish(null, null)).subtitlesUnlabelled)
    }

    @Test fun `a cleaned wish keeps languages and any`() {
        assertEquals("fr", TrackPicker.cleanWish("French", allowAny = true))
        assertEquals("any", TrackPicker.cleanWish("ANY", allowAny = true))
        assertNull(TrackPicker.cleanWish("any", allowAny = false))
        assertNull(TrackPicker.cleanWish(null, allowAny = true))
    }
}
