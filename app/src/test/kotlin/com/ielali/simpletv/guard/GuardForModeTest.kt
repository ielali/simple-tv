package com.ielali.simpletv.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A mode switch's guard step where a guard exists (sideload): it reports what Android did. */
class GuardForModeTest {

    private class FakeGuard(private val works: Boolean) : Guard {
        val asked = mutableListOf<Boolean>()
        override val available = true
        override fun apply(enabled: Boolean): Boolean { asked += enabled; return works }
        override fun ensureEnabledIfWanted(wanted: Boolean) = Unit
    }

    @Test
    fun `an existing guard is switched and its answer reported`() {
        val ok = FakeGuard(works = true)
        assertTrue(ok.applyForMode(false))
        assertEquals(listOf(false), ok.asked)
        assertFalse(FakeGuard(works = false).applyForMode(true))
    }
}
