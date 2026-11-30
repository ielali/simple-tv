package com.ielali.simpletv.data

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.datetime.TimeZone

/** Needs the JVM's default locale, so it runs on Android only. */
class RefreshScheduleLocaleTest {

    @Test
    fun `the refresh time uses ascii digits and still schedules under an arabic locale`() {
        val saved = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("ar-EG"))
        try {
            assertEquals("07:05", RefreshSchedule.normalise("7:05"))
            val zone = TimeZone.of("Africa/Cairo")
            val now = 1_796_000_000_000L
            val next = RefreshSchedule.nextDue(now, "7:05", zone)
            assertTrue(next > now && next - now <= 24 * 3_600_000L)
        } finally {
            Locale.setDefault(saved)
        }
    }
}
