package com.ielali.simpletv.boot

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RestoreRestarterTest {

    /** A stand-in for the activity: resumed or not, and what happened to the process. */
    private class Screen(var resumed: Boolean = true)

    private var pending = true
    private val events = ArrayList<String>()
    private val screen = Screen()

    private fun TestScope.restarter(onStart: () -> Unit = {}) = RestoreRestarter<Screen>(
        scope = this,
        pending = { pending },
        isResumed = { it.resumed },
        start = { events += "start"; onStart() },
        exit = { events += "exit" },
        delayMs = 800,
    )

    @Test
    fun `with Telly in front throughout, it restarts the task, then ends the process`() = runTest {
        val r = restarter()
        assertTrue(r.request(screen))
        advanceTimeBy(799); runCurrent()
        assertEquals(emptyList<String>(), events)
        advanceTimeBy(2); runCurrent()
        assertEquals(listOf("start", "exit"), events)
    }

    @Test
    fun `left before the restart, nothing happens and the restore waits`() = runTest {
        val r = restarter()
        assertTrue(r.request(screen))
        screen.resumed = false // the viewer pressed YouTube during the pause
        advanceTimeBy(1_000); runCurrent()
        assertEquals(emptyList<String>(), events)
        // Back in Telly later: now it restarts.
        screen.resumed = true
        assertTrue(r.request(screen))
        advanceTimeBy(1_000); runCurrent()
        assertEquals(listOf("start", "exit"), events)
    }

    @Test
    fun `left just after the restart was asked for, the process is not ended`() = runTest {
        val r = restarter(onStart = { screen.resumed = false })
        r.request(screen)
        advanceTimeBy(1_000); runCurrent()
        assertEquals(listOf("start"), events)
    }

    @Test
    fun `a restore cancelled meanwhile is not restarted for`() = runTest {
        val r = restarter()
        r.request(screen)
        pending = false
        advanceTimeBy(1_000); runCurrent()
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `nothing to do without a restore, without Telly in front, or once blocked`() = runTest {
        val r = restarter()
        pending = false
        assertFalse(r.request(screen))
        pending = true
        assertFalse(r.request(Screen(resumed = false)))
        r.blocked = true
        assertFalse(r.request(screen))
        advanceTimeBy(1_000); runCurrent()
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `two requests make one restart`() = runTest {
        val r = restarter()
        assertTrue(r.request(screen))
        assertTrue(r.request(screen))
        advanceTimeBy(1_000); runCurrent()
        assertEquals(listOf("start", "exit"), events)
    }
}
