package com.ielali.simpletv.tv

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Changing the PIN on the TV (M7 Q7): the current PIN, then the new one twice, on the pad. */
class PinChangeTest {

    private class Rig(val pad: PinPad) {
        var pin = "2468"
        var tries = 5
        var lockedUntil = 0L
        var unlocked = 0
        val saved = mutableListOf<Pair<String, String>>()
        var answer: PinChange? = null
    }

    private fun TestScope.rig(): Rig {
        lateinit var r: Rig
        val pad = PinPad(
            backgroundScope, clock = { testScheduler.currentTime }, pinSet = { r.pin.isNotEmpty() }, lockedUntil = { r.lockedUntil },
            verify = { if (it == r.pin) PinVerdict.Ok else if (--r.tries > 0) PinVerdict.Wrong(r.tries) else PinVerdict.Locked(300_000L) },
            onUnlock = { r.unlocked++ },
            change = { cur, new ->
                r.saved += cur to new
                r.answer ?: (if (cur == r.pin) PinChange.Done.also { r.pin = new } else PinChange.Refused(PinVerdict.Wrong(4)))
            },
        )
        r = Rig(pad)
        return r
    }

    private fun PinPad.typeIn(digits: String) {
        digits.forEach { onKey(RemoteKey.entries.first { k -> k.digit == it - '0' }) }
        // OK on the remote presses the focused key; the pad's own OK sends.
        press(PinPad.OK)
    }

    @Test fun `the current PIN then the new one twice changes it`() = runTest {
        val r = rig()
        r.pad.openChange()
        assertEquals(PinStep.CURRENT, r.pad.state.value!!.step)
        r.pad.typeIn("2468"); runCurrent()
        assertEquals(PinStep.NEW, r.pad.state.value!!.step)
        assertEquals(0, r.pad.state.value!!.digits)
        r.pad.typeIn("135790"); runCurrent()
        assertEquals(PinStep.AGAIN, r.pad.state.value!!.step)
        r.pad.typeIn("135790"); runCurrent()
        assertEquals(listOf("2468" to "135790"), r.saved)
        assertEquals(PadPanel.CHANGED, r.pad.state.value!!.panel)
        assertEquals("135790", r.pin)
        // It does not show hidden categories.
        assertEquals(0, r.unlocked)
        r.pad.onKey(RemoteKey.OK)
        assertNull(r.pad.state.value)
    }

    @Test fun `a wrong current PIN counts against the page's tries`() = runTest {
        val r = rig()
        r.pad.openChange()
        r.pad.typeIn("1111"); runCurrent()
        val s = r.pad.state.value!!
        assertEquals(PinStep.CURRENT, s.step)
        assertEquals(4, s.triesLeft)
        assertTrue(r.saved.isEmpty())
    }

    @Test fun `locked on the page means locked here - and Forgot PIN shows`() = runTest {
        val r = rig()
        r.lockedUntil = 60_000L
        r.pad.openChange()
        val s = r.pad.state.value!!
        assertEquals(PinStep.CURRENT, s.step)
        assertEquals(60_000L, s.lockedUntil)
        assertEquals(PinPad.FORGOT, s.focus)
        r.pad.typeIn("2468"); runCurrent()
        assertEquals(PinStep.CURRENT, r.pad.state.value!!.step)
    }

    @Test fun `too short a new PIN is refused and says so`() = runTest {
        val r = rig()
        r.pad.openChange()
        r.pad.typeIn("2468"); runCurrent()
        r.pad.typeIn("123"); runCurrent()
        val s = r.pad.state.value!!
        assertEquals(PinStep.NEW, s.step)
        assertEquals(PinNote.TOO_SHORT, s.note)
    }

    @Test fun `two new PINs that differ start the new PIN again`() = runTest {
        val r = rig()
        r.pad.openChange()
        r.pad.typeIn("2468"); runCurrent()
        r.pad.typeIn("1357"); runCurrent()
        r.pad.typeIn("1358"); runCurrent()
        val s = r.pad.state.value!!
        assertEquals(PinStep.NEW, s.step)
        assertEquals(PinNote.MISMATCH, s.note)
        assertTrue(r.saved.isEmpty())
        r.pad.typeIn("1111"); runCurrent()
        r.pad.typeIn("1111"); runCurrent()
        assertEquals(listOf("2468" to "1111"), r.saved)
    }

    @Test fun `a PIN changed on the page meanwhile sends it back to the current PIN`() = runTest {
        val r = rig()
        r.pad.openChange()
        r.pad.typeIn("2468"); runCurrent()
        r.pin = "9999"
        r.pad.typeIn("1357"); runCurrent()
        r.pad.typeIn("1357"); runCurrent()
        val s = r.pad.state.value!!
        assertEquals(PinStep.CURRENT, s.step)
        assertEquals(4, s.triesLeft)
        assertEquals("9999", r.pin)
    }

    @Test fun `refused while a restore waits - nothing saved`() = runTest {
        val r = rig()
        r.answer = PinChange.Restoring
        r.pad.openChange()
        r.pad.typeIn("2468"); runCurrent()
        r.pad.typeIn("1357"); runCurrent()
        r.pad.typeIn("1357"); runCurrent()
        val s = r.pad.state.value!!
        assertEquals(PinNote.RESTORING, s.note)
        assertEquals(PinStep.AGAIN, s.step)
        assertEquals("2468", r.pin)
    }

    @Test fun `typing a new PIN Forgot PIN is not there`() = runTest {
        val r = rig()
        r.pad.openChange()
        r.pad.typeIn("2468"); runCurrent()
        repeat(6) { r.pad.onKey(RemoteKey.DOWN) }
        assertEquals(PinPad.ZERO, r.pad.state.value!!.focus)
        r.pad.press(PinPad.FORGOT)
        assertEquals(PadPanel.PAD, r.pad.state.value!!.panel)
        assertEquals(PinPad.ZERO, r.pad.state.value!!.focus)
    }

    @Test fun `BACK at any step closes it and forgets what was typed`() = runTest {
        val r = rig()
        r.pad.openChange()
        r.pad.typeIn("2468"); runCurrent()
        r.pad.typeIn("1357"); runCurrent()
        r.pad.onKey(RemoteKey.BACK)
        assertNull(r.pad.state.value)
        // Opened again it starts from the current PIN.
        r.pad.openChange()
        assertEquals(PinStep.CURRENT, r.pad.state.value!!.step)
        assertTrue(r.saved.isEmpty())
    }

    @Test fun `without a PIN it says to set one on the page`() = runTest {
        val r = rig()
        r.pin = ""
        r.pad.openChange()
        assertEquals(PadPanel.NO_PIN, r.pad.state.value!!.panel)
    }

    @Test fun `a pad without change cannot open one`() = runTest {
        val pad = PinPad(backgroundScope, { 0L }, { true }, { 0L }, { PinVerdict.Ok }, {})
        assertFalse(pad.canChange)
        pad.openChange()
        assertNull(pad.state.value)
    }

    /** Digits by number keys, then the pad's OK reached with the arrows and pressed with the remote's OK. */
    private fun PinPad.typeByRemote(digits: String) {
        digits.forEach { onKey(RemoteKey.entries.first { k -> k.digit == it - '0' }) }
        // Focus rests on 5 after each step: down to 8, down to 0, then toward OK.
        onKey(RemoteKey.DOWN); onKey(RemoteKey.DOWN); onKey(RemoteKey.RIGHT)
        assertEquals(PinPad.OK, state.value!!.focus)
        onKey(RemoteKey.OK)
    }

    @Test fun `the whole change by the remote's arrows and OK`() = runTest {
        val r = rig()
        r.pad.openChange()
        r.pad.typeByRemote("2468"); runCurrent()
        assertEquals(PinStep.NEW, r.pad.state.value!!.step)
        r.pad.typeByRemote("1357"); runCurrent()
        assertEquals(PinStep.AGAIN, r.pad.state.value!!.step)
        r.pad.typeByRemote("1357"); runCurrent()
        assertEquals("1357", r.pin)
        assertEquals(PadPanel.CHANGED, r.pad.state.value!!.panel)
    }

    @Test fun `a PIN that cannot be written says so and can be sent again`() = runTest {
        lateinit var pad: PinPad
        var fail = true
        var saved: String? = null
        pad = PinPad(
            backgroundScope, clock = { 0L }, pinSet = { true }, lockedUntil = { 0L }, verify = { PinVerdict.Ok }, onUnlock = {},
            change = { _, new -> if (fail) throw IllegalStateException("disk full") else { saved = new; PinChange.Done } },
        )
        pad.openChange()
        pad.typeIn("2468"); runCurrent()
        pad.typeIn("1357"); runCurrent()
        pad.typeIn("1357"); runCurrent()
        assertEquals(PinNote.FAILED, pad.state.value!!.note)
        assertEquals(PinStep.AGAIN, pad.state.value!!.step)
        fail = false
        pad.typeIn("1357"); runCurrent()
        assertEquals("1357", saved)
    }
}
