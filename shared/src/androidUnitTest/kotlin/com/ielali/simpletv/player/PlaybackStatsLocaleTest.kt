package com.ielali.simpletv.player

import kotlin.test.Test
import kotlin.test.assertEquals

/** Needs the JVM's default locale, so it runs on Android only. */
class PlaybackStatsLocaleTest {

    private fun summary(
        firstPictureMs: Long?, playedMs: Long, stalls: Int = 0, stalledMs: Long = 0, longestStallMs: Long = 0,
        errors: Int = 0, firstFrameMs: Long? = firstPictureMs, readyMs: Long? = firstPictureMs,
    ) = PlaybackStats.Summary(firstFrameMs, readyMs, firstPictureMs, playedMs, stalls, stalledMs, longestStallMs, errors)

    @Test
    fun `log lines use plain seconds whatever the TV language`() {
        val saved = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG"))
        try {
            assertEquals("first frame drawn after 3.1 s", PlaybackStats.Event.FirstFrame(3_100).line())
            assertEquals("first picture after 3.4 s", PlaybackStats.Event.FirstPicture(3_400).line())
            assertEquals(
                "ready after 3.3 s, no frame drawn (screen off or sound only)",
                PlaybackStats.Event.ReadyWithoutPicture(3_300).line(),
            )
            assertEquals(
                "picture froze for 11.0 s after playing 8.0 s",
                PlaybackStats.Event.StallEnded(lastedMs = 11_000, playedMs = 8_040).line(),
            )
            assertEquals(
                "first frame after 3.1 s, first picture after 3.4 s, played 65.0 s, stalls 3, frozen 31.7 s (longest 17.1 s), errors 0",
                summary(3_400, 65_000, 3, 31_700, 17_100, 0, firstFrameMs = 3_100).line(),
            )
            assertEquals(
                "no picture (ready after 3.3 s, no frame drawn), played 34.9 s, stalls 0, frozen 0.0 s (longest 0.0 s), errors 0",
                summary(null, 34_900, firstFrameMs = null, readyMs = 3_300).line(),
            )
            assertEquals(
                "no picture (never ready), played 0.0 s, stalls 0, frozen 0.0 s (longest 0.0 s), errors 2",
                summary(null, 0, errors = 2).line(),
            )
        } finally {
            java.util.Locale.setDefault(saved)
        }
    }
}
