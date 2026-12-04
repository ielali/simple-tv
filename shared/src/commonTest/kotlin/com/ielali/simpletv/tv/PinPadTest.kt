package com.ielali.simpletv.tv

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PinPadTest {

    /** The page's sign-in rules in small: 5 tries, then 5 minutes locked, one count for the TV and the page. */
    private class Lock(val now: () -> Long) {
        var pin: String? = "2468"
        var failures = 0
        var until = 0L
        val tried = mutableListOf<String>()

        fun check(entered: String): PinVerdict {
            tried += entered
            if (pin == null) return PinVerdict.NoPin
            if (now() < until) return PinVerdict.Locked(until)
            if (entered == pin) { failures = 0; return PinVerdict.Ok }
            failures++
            if (failures >= 5) { failures = 0; until = now() + 300_000; return PinVerdict.Locked(until) }
            return PinVerdict.Wrong(5 - failures)
        }
    }

    private class Rig(val pad: PinPad, val lock: Lock) { var unlocked = 0 }

    private fun TestScope.rig(): Rig {
        val lock = Lock { testScheduler.currentTime }
        lateinit var r: Rig
        val pad = PinPad(
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
            pinSet = { lock.pin != null },
            lockedUntil = { lock.until },
            verify = { lock.check(it) },
            onUnlock = { r.unlocked++ },
        )
        r = Rig(pad, lock)
        return r
    }

    private fun PinPad.type(pin: String) = pin.forEach { onKey(RemoteKey.DIGITS[it - '0']) }

    @Test fun `the pad opens on 5 with nothing typed`() = runTest {
        val r = rig()
        r.pad.open()
        val s = r.pad.state.value!!
        assertEquals(PadPanel.PAD, s.panel)
        assertEquals(PinPad.FIVE, s.focus)
        assertEquals(0, s.digits)
    }

    @Test fun `the right PIN with the number keys unlocks and closes`() = runTest {
        val r = rig()
        r.pad.open()
        r.pad.type("2468")
        assertEquals(4, r.pad.state.value!!.digits)
        r.pad.onKey(RemoteKey.RIGHT); r.pad.onKey(RemoteKey.DOWN); r.pad.onKey(RemoteKey.DOWN)
        assertEquals(PinPad.OK, r.pad.state.value!!.focus)
        r.pad.onKey(RemoteKey.OK); runCurrent()
        assertEquals(1, r.unlocked)
        assertNull(r.pad.state.value)
        assertEquals(listOf("2468"), r.lock.tried)
    }

    @Test fun `the pad's own keys type - delete and confirm`() = runTest {
        val r = rig()
        r.pad.open()
        // From 5: up to 2, OK types it; then 4 (left, down), 6 (right twice), 8 (down, left).
        r.pad.onKey(RemoteKey.UP); r.pad.onKey(RemoteKey.OK)
        r.pad.onKey(RemoteKey.DOWN); r.pad.onKey(RemoteKey.LEFT); r.pad.onKey(RemoteKey.OK)
        r.pad.onKey(RemoteKey.RIGHT); r.pad.onKey(RemoteKey.RIGHT); r.pad.onKey(RemoteKey.OK)
        r.pad.onKey(RemoteKey.DOWN); r.pad.onKey(RemoteKey.LEFT); r.pad.onKey(RemoteKey.OK)
        r.pad.onKey(RemoteKey.OK)
        assertEquals(5, r.pad.state.value!!.digits)
        // Delete is left of 0, below 7.
        r.pad.press(PinPad.DELETE)
        assertEquals(4, r.pad.state.value!!.digits)
        r.pad.press(PinPad.OK); runCurrent()
        assertEquals(listOf("2468"), r.lock.tried)
        assertEquals(1, r.unlocked)
    }

    @Test fun `the grid stops at its edges and never mirrors`() = runTest {
        val r = rig()
        r.pad.open()
        repeat(3) { r.pad.onKey(RemoteKey.LEFT) }
        assertEquals(3, r.pad.state.value!!.focus)
        repeat(3) { r.pad.onKey(RemoteKey.UP) }
        assertEquals(0, r.pad.state.value!!.focus)
        repeat(5) { r.pad.onKey(RemoteKey.DOWN) }
        assertEquals(PinPad.FORGOT, r.pad.state.value!!.focus)
        r.pad.onKey(RemoteKey.UP)
        assertEquals(PinPad.ZERO, r.pad.state.value!!.focus)
    }

    @Test fun `six digits at most - and the slots never tell the length`() = runTest {
        val r = rig()
        r.pad.open()
        r.pad.type("123456789")
        assertEquals(6, r.pad.state.value!!.digits)
        r.pad.press(PinPad.OK); runCurrent()
        assertEquals(listOf("123456"), r.lock.tried)
    }

    @Test fun `a wrong PIN says the tries left - empties the slots and lands on 5`() = runTest {
        val r = rig()
        r.pad.open()
        r.pad.type("1111"); r.pad.press(PinPad.OK); runCurrent()
        val s = r.pad.state.value!!
        assertEquals(4, s.triesLeft)
        assertEquals(0, s.digits)
        assertEquals(PinPad.FIVE, s.focus)
        assertEquals(0, r.unlocked)
    }

    @Test fun `while locked focus stays on Forgot PIN`() = runTest {
        val r = rig()
        r.lock.until = testScheduler.currentTime + 300_000
        r.pad.open()
        for (k in listOf(RemoteKey.UP, RemoteKey.LEFT, RemoteKey.RIGHT, RemoteKey.DOWN)) {
            r.pad.onKey(k)
            assertEquals(PinPad.FORGOT, r.pad.state.value!!.focus, "$k")
        }
    }

    @Test fun `a lock that starts on the page while the pad is open holds at the next key`() = runTest {
        val r = rig()
        r.pad.open()
        r.pad.type("24")
        r.lock.until = testScheduler.currentTime + 300_000
        r.pad.type("68")
        val s = r.pad.state.value!!
        assertTrue(s.locked(testScheduler.currentTime))
        assertEquals(0, s.digits)
        assertEquals(PinPad.FORGOT, s.focus)
        r.pad.press(PinPad.OK); runCurrent()
        assertTrue(r.lock.tried.isEmpty())
    }

    @Test fun `a lock the page clears with a new PIN lets the pad type at once`() = runTest {
        val r = rig()
        r.lock.until = testScheduler.currentTime + 300_000
        r.pad.open()
        r.lock.until = 0
        r.lock.pin = "1357"
        r.pad.type("1357"); r.pad.press(PinPad.OK); runCurrent()
        assertEquals(listOf("1357"), r.lock.tried)
        assertEquals(1, r.unlocked)
    }

    @Test fun `a right PIN checked after the pad closed shows nothing`() = runTest {
        val lock = Lock { testScheduler.currentTime }
        var unlocked = 0
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val pad = PinPad(backgroundScope, { testScheduler.currentTime }, { true }, { 0L }, verify = { gate.await(); lock.check(it) }, onUnlock = { unlocked++ })
        pad.open()
        pad.type("2468"); pad.press(PinPad.OK); runCurrent()
        pad.onKey(RemoteKey.BACK)
        gate.complete(Unit); runCurrent()
        assertEquals(0, unlocked)
        assertNull(pad.state.value)
    }

    @Test fun `typing waits while a try is checked - so the slots always match what is sent`() = runTest {
        val lock = Lock { testScheduler.currentTime }
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val pad = PinPad(backgroundScope, { testScheduler.currentTime }, { true }, { 0L }, verify = { gate.await(); lock.check(it) }, onUnlock = {})
        pad.open()
        pad.type("1111"); pad.press(PinPad.OK); runCurrent()
        pad.type("12")
        assertEquals(0, pad.state.value!!.digits)
        gate.complete(Unit); runCurrent()
        pad.type("2468"); pad.press(PinPad.OK); runCurrent()
        assertEquals(listOf("1111", "2468"), lock.tried)
    }

    @Test fun `back from Forgot PIN reads the page again`() = runTest {
        val r = rig()
        r.lock.until = testScheduler.currentTime + 300_000
        r.pad.open()
        r.pad.press(PinPad.FORGOT)
        r.lock.until = 0
        r.pad.onKey(RemoteKey.BACK)
        assertFalse(r.pad.state.value!!.locked(testScheduler.currentTime))
        r.pad.press(PinPad.FORGOT)
        r.lock.pin = null
        r.pad.back()
        assertEquals(PadPanel.NO_PIN, r.pad.state.value!!.panel)
        r.pad.back()
        assertNull(r.pad.state.value)
    }

    @Test fun `keys Telly has no name for go on to the system`() = runTest {
        val r = rig()
        r.pad.open()
        assertFalse(r.pad.onKey(null))
        assertFalse(r.pad.onKey(null, repeat = true))
    }

    @Test fun `the fifth wrong try locks the pad and focus goes to Forgot PIN`() = runTest {
        val r = rig()
        r.pad.open()
        repeat(5) { r.pad.type("1111"); r.pad.press(PinPad.OK); runCurrent() }
        val s = r.pad.state.value!!
        assertTrue(s.locked(testScheduler.currentTime))
        assertEquals(PinPad.FORGOT, s.focus)
        // Locked: even the right PIN is not taken.
        r.pad.type("2468")
        assertEquals(0, r.pad.state.value!!.digits)
        assertEquals(5, r.lock.tried.size)
    }

    @Test fun `a lock from the page holds on the TV and runs out`() = runTest {
        val r = rig()
        r.lock.until = testScheduler.currentTime + 300_000
        r.pad.open()
        assertEquals(PinPad.FORGOT, r.pad.state.value!!.focus)
        assertTrue(r.pad.state.value!!.locked(testScheduler.currentTime))
        testScheduler.advanceTimeBy(300_001)
        r.pad.type("2468"); r.pad.press(PinPad.OK); runCurrent()
        assertEquals(1, r.unlocked)
    }

    @Test fun `tries on the TV count against the page's`() = runTest {
        val r = rig()
        r.lock.failures = 4
        r.pad.open()
        r.pad.type("9999"); r.pad.press(PinPad.OK); runCurrent()
        assertTrue(r.pad.state.value!!.locked(testScheduler.currentTime))
    }

    @Test fun `Forgot PIN shows the way to the page and BACK returns to the pad`() = runTest {
        val r = rig()
        r.pad.open()
        r.pad.press(PinPad.FORGOT)
        assertEquals(PadPanel.FORGOT, r.pad.state.value!!.panel)
        // Number keys do nothing there, and still tune nothing.
        assertTrue(r.pad.onKey(RemoteKey.DIGIT_3))
        r.pad.onKey(RemoteKey.BACK)
        assertEquals(PadPanel.PAD, r.pad.state.value!!.panel)
        assertEquals(0, r.pad.state.value!!.digits)
    }

    @Test fun `with no PIN set the pad says to set one on the page`() = runTest {
        val r = rig()
        r.lock.pin = null
        r.pad.open()
        assertEquals(PadPanel.NO_PIN, r.pad.state.value!!.panel)
        r.pad.onKey(RemoteKey.OK)
        assertNull(r.pad.state.value)
        assertEquals(0, r.unlocked)
    }

    @Test fun `every key is the pad's while it is open - BACK closes it`() = runTest {
        val r = rig()
        assertFalse(r.pad.onKey(RemoteKey.DIGIT_1))
        r.pad.open()
        assertTrue(r.pad.onKey(RemoteKey.DIGIT_1))
        assertTrue(r.pad.onKey(RemoteKey.CHANNEL_UP))
        r.pad.onKey(RemoteKey.BACK)
        assertNull(r.pad.state.value)
        r.pad.open()
        assertEquals(0, r.pad.state.value!!.digits)
    }

    @Test fun `a held OK does not send the PIN twice`() = runTest {
        val r = rig()
        r.pad.open()
        r.pad.type("1111")
        r.pad.onKey(RemoteKey.DOWN); r.pad.onKey(RemoteKey.DOWN); r.pad.onKey(RemoteKey.RIGHT)
        r.pad.onKey(RemoteKey.OK)
        r.pad.onKey(RemoteKey.OK, repeat = true); runCurrent()
        assertEquals(1, r.lock.tried.size)
    }
}
