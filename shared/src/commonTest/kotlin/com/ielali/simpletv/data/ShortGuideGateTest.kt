package com.ielali.simpletv.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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

    @Test fun `a failed stream waits before the Guide asks it again and longer after each failure`() = runTest {
        var now = 0L
        val gate = ShortGuideGate { now }
        var requests = 0
        assertNull(gate.queued("s1") { requests++; null })
        assertNull(gate.queued("s1") { requests++; listOf(p) })
        assertEquals(1, requests)
        now += 5 * min
        assertNull(gate.queued("s1") { requests++; throw IllegalStateException("down") })
        now += 5 * min
        assertNull(gate.queued("s1") { requests++; listOf(p) })
        assertEquals(2, requests)
        now += 5 * min
        assertEquals(listOf(p), gate.queued("s1") { requests++; listOf(p) })
        assertEquals(3, requests)
        // Other streams were never held back.
        assertEquals(emptyList(), gate.queued("s2") { requests++; emptyList() })
        assertEquals(4, requests)
    }

    @Test fun `tuning asks a failed stream at once as it always has`() = runTest {
        val gate = ShortGuideGate { 0L }
        var requests = 0
        assertNull(gate.fetch("s1") { requests++; null })
        assertEquals(listOf(p), gate.fetch("s1") { requests++; listOf(p) })
        assertEquals(2, requests)
    }

    @Test fun `an answer is kept for both while fresh`() = runTest {
        var now = 0L
        val gate = ShortGuideGate { now }
        val on = Programme(0, 60 * min, "On")
        var requests = 0
        assertEquals(listOf(on), gate.queued("s1") { requests++; listOf(on) })
        // The lineup's sweep or a tune of the same stream: no second request.
        now += 10 * min
        assertEquals(listOf(on), gate.fetch("s1") { requests++; emptyList() })
        assertEquals(1, requests)
        // Thirty minutes on, or once the programme has ended, asked again.
        now += 20 * min
        assertEquals(emptyList(), gate.fetch("s1") { requests++; emptyList() })
        assertEquals(2, requests)
    }

    @Test fun `a request cancelled midway is not a failure and frees the stream`() = runTest {
        val gate = ShortGuideGate { 0L }
        val never = CompletableDeferred<List<Programme>?>()
        val a = async { gate.queued("s1") { never.await() } }
        runCurrent()
        a.cancel(); runCurrent()
        assertEquals(listOf(p), gate.queued("s1") { listOf(p) })
    }

    @Test fun `the wait doubles to at most an hour`() {
        assertEquals(5 * min, ShortGuideGate.retryAfter(1))
        assertEquals(10 * min, ShortGuideGate.retryAfter(2))
        assertEquals(40 * min, ShortGuideGate.retryAfter(4))
        assertEquals(60 * min, ShortGuideGate.retryAfter(9))
    }
}
