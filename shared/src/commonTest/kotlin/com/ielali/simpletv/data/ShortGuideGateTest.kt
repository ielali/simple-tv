package com.ielali.simpletv.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ShortGuideGateTest {
    private val min = 60_000L
    private val p = Programme(0, 1, "On")

    @Test fun `two askers for one stream make one request`() = runTest {
        val gate = ShortGuideGate { testScheduler.currentTime }
        val answer = CompletableDeferred<List<Programme>?>()
        var requests = 0
        val a = async { gate.fetch("s1") { requests++; answer.await() } }
        val b = async { gate.fetch("s1") { requests++; answer.await() } }
        runCurrent()
        answer.complete(listOf(p))
        assertEquals(listOf(p), a.await())
        assertEquals(listOf(p), b.await())
        assertEquals(1, requests)
    }

    @Test fun `queued requests go one at a time`() = runTest {
        val gate = ShortGuideGate { testScheduler.currentTime }
        val first = CompletableDeferred<List<Programme>?>()
        var started = 0
        val a = async { gate.queued("s1") { started++; first.await() } }
        val b = async { gate.queued("s2") { started++; emptyList() } }
        runCurrent()
        assertEquals(1, started)
        first.complete(listOf(p))
        runCurrent()
        assertEquals(2, started)
        a.await(); b.await()
    }

    @Test fun `a failed stream waits before it is asked again and longer after each failure`() = runTest {
        var now = 0L
        val gate = ShortGuideGate { now }
        var requests = 0
        assertNull(gate.fetch("s1") { requests++; null })
        assertFalse(gate.mayAsk("s1"))
        assertNull(gate.fetch("s1") { requests++; listOf(p) })
        assertEquals(1, requests)
        now += 5 * min
        assertTrue(gate.mayAsk("s1"))
        assertNull(gate.fetch("s1") { requests++; throw IllegalStateException("down") })
        now += 5 * min
        assertFalse(gate.mayAsk("s1"))
        now += 5 * min
        assertEquals(listOf(p), gate.fetch("s1") { requests++; listOf(p) })
        assertEquals(3, requests)
        // An answer clears the back-off; other streams were never held back.
        assertTrue(gate.mayAsk("s1"))
        assertTrue(gate.mayAsk("s2"))
    }

    @Test fun `the wait doubles to at most an hour`() {
        assertEquals(5 * min, ShortGuideGate.retryAfter(1))
        assertEquals(10 * min, ShortGuideGate.retryAfter(2))
        assertEquals(40 * min, ShortGuideGate.retryAfter(4))
        assertEquals(60 * min, ShortGuideGate.retryAfter(9))
    }
}
