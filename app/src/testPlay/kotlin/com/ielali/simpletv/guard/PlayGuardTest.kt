package com.ielali.simpletv.guard

import android.content.ContextWrapper
import com.ielali.simpletv.data.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The play build has no home guard (ADR-033, S7). */
class PlayGuardTest {

    private val guard = GuardFactory.create(ContextWrapper(null))

    @Test
    fun `the play build's guard is NoGuard`() {
        assertSame(NoGuard, guard)
        assertFalse(guard.available)
    }

    @Test
    fun `switching it on does nothing`() {
        guard.ensureEnabledIfWanted(true)
        assertFalse(guard.apply(true))
    }

    @Test
    fun `a mode switch's guard step counts as done with no guard to switch`() {
        assertTrue(guard.applyForMode(true))
        assertTrue(guard.applyForMode(false))
    }

    @Test
    fun `the TV never says it is paused, whatever settings json holds`() {
        val copied = AppSettings(guardEnabled = true, guardPausedUntil = Long.MAX_VALUE)
        assertEquals(0L, GuardPause.shownUntil(copied, guard.available))
    }
}
