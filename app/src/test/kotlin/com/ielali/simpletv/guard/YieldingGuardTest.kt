package com.ielali.simpletv.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class YieldingGuardTest {

    private class FakeGuard : Guard {
        val calls = mutableListOf<String>()
        override val available = true
        override fun apply(enabled: Boolean): Boolean { calls += "apply $enabled"; return true }
        override fun ensureEnabledIfWanted(wanted: Boolean) { calls += "ensure $wanted" }
    }

    @Test
    fun `beside the release app the debug guard never turns itself on`() {
        val inner = FakeGuard()
        val guard = YieldingGuard(inner) { true }
        guard.ensureEnabledIfWanted(true)
        assertFalse(guard.apply(true))
        assertEquals(emptyList<String>(), inner.calls)
    }

    @Test
    fun `turning the guard off is always allowed`() {
        val inner = FakeGuard()
        assertTrue(YieldingGuard(inner) { true }.apply(false))
        assertEquals(listOf("apply false"), inner.calls)
    }

    @Test
    fun `alone, or as the release app, the guard behaves as before`() {
        val inner = FakeGuard()
        val guard = YieldingGuard(inner) { false }
        guard.ensureEnabledIfWanted(true)
        assertTrue(guard.apply(true))
        assertEquals(listOf("ensure true", "apply true"), inner.calls)
        assertTrue(guard.available)
    }

    @Test
    fun `the decision is asked again on every call, as the release app can come and go`() {
        val inner = FakeGuard()
        var releaseInstalled = true
        val guard = YieldingGuard(inner) { releaseInstalled }
        guard.ensureEnabledIfWanted(true)
        releaseInstalled = false
        guard.ensureEnabledIfWanted(true)
        assertEquals(listOf("ensure true"), inner.calls)
    }

    @Test
    fun `the flavour's own guard is reachable behind the wrapper`() {
        val inner = FakeGuard()
        assertSame(inner, YieldingGuard(inner) { false }.unwrapped())
        assertSame(inner, inner.unwrapped())
    }
}
