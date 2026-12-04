package com.ielali.simpletv.guard

import com.ielali.simpletv.data.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Test

/** "Telly is paused" shows only while a guard that exists and is wanted is paused. */
class GuardPauseTest {

    private val paused = AppSettings(guardEnabled = true, guardPausedUntil = 5_000L)

    @Test
    fun `a paused guard shows until the pause ends`() {
        assertEquals(5_000L, GuardPause.shownUntil(paused, guardAvailable = true))
    }

    @Test
    fun `a guard that is off is never paused`() {
        assertEquals(0L, GuardPause.shownUntil(paused.copy(guardEnabled = false), guardAvailable = true))
    }

    @Test
    fun `in Full mode the guard is never paused`() {
        val full = paused.copy(mode = com.ielali.simpletv.data.TvMode.FULL)
        assertEquals(0L, GuardPause.shownUntil(full, guardAvailable = true))
    }

    @Test
    fun `a build without the guard is never paused, whatever settings json holds`() {
        assertEquals(0L, GuardPause.shownUntil(paused, guardAvailable = false))
    }
}
