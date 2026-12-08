package com.ielali.simpletv.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Try again joins a refresh already running for that subscription rather than starting another (M7b). */
@OptIn(ExperimentalCoroutinesApi::class)
class RefreshJoinTest {

    @Test
    fun `with none running it refreshes once`() = runTest {
        var refreshes = 0
        RefreshJoin.refreshOrJoin(running = { false }, refresh = { refreshes++ })
        assertEquals(1, refreshes)
    }

    @Test
    fun `with one running it waits for that one and starts none`() = runTest {
        var running = true
        var refreshes = 0
        var done = false
        launch { RefreshJoin.refreshOrJoin(running = { running }, refresh = { refreshes++ }); done = true }
        runCurrent()
        advanceTimeBy(5_000); runCurrent()
        assertFalse(done)
        running = false
        advanceTimeBy(RefreshJoin.POLL_MS + 1); runCurrent()
        assertTrue(done)
        assertEquals(0, refreshes)
    }

    @Test
    fun `one started elsewhere just as it asked is waited for too`() = runTest {
        var running = false
        var done = false
        // The refresh asked for returns at once: another took the subscription a moment before.
        launch { RefreshJoin.refreshOrJoin(running = { running }, refresh = { running = true }); done = true }
        runCurrent()
        assertFalse(done)
        running = false
        advanceTimeBy(RefreshJoin.POLL_MS + 1); runCurrent()
        assertTrue(done)
    }
}
