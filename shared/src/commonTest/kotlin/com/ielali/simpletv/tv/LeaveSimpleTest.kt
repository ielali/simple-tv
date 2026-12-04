package com.ielali.simpletv.tv

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LeaveSimpleTest {

    private class Rig(val leave: LeaveSimple, val tried: MutableList<String>, var unlocked: Int = 0, var openAtUnlock: Boolean? = null)

    /** The PIN is 1234; [verdicts] overrides the answer for the next tries. */
    private fun TestScope.rig(
        pinSet: Boolean = true,
        lockedUntil: Long = 0L,
        verdicts: MutableList<PinVerdict> = mutableListOf(),
    ): Rig {
        val tried = mutableListOf<String>()
        lateinit var r: Rig
        val leave = LeaveSimple(
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
            pinSet = { pinSet },
            lockedUntil = { lockedUntil },
            verify = { entered ->
                tried += entered
                verdicts.removeFirstOrNull() ?: if (entered == "1234") PinVerdict.Ok else PinVerdict.Wrong(4)
            },
            onUnlock = { r.unlocked++; r.openAtUnlock = r.leave.isOpen },
        )
        r = Rig(leave, tried)
        return r
    }

    private fun LeaveSimple.type(digits: String) = digits.forEach { onKey(RemoteKey.digit(it - '0')) }

    @Test
    fun `holding MENU or OK for 4 seconds opens the band`() = runTest {
        val r = rig()
        r.leave.onMenuDown()
        advanceTimeBy(3_999)
        assertNull(r.leave.band.value)
        advanceTimeBy(2)
        assertEquals(LeaveBand(digits = 0), r.leave.band.value)
    }

    @Test
    fun `OK and MENU are the keys a hold watches - the Kogan remote has no MENU`() {
        assertTrue(LeaveSimple.holdKey(RemoteKey.OK))
        assertTrue(LeaveSimple.holdKey(RemoteKey.MENU))
        assertFalse(LeaveSimple.holdKey(RemoteKey.BACK))
        assertFalse(LeaveSimple.holdKey(RemoteKey.UP))
        assertFalse(LeaveSimple.holdKey(null))
    }

    @Test
    fun `a short press does nothing`() = runTest {
        val r = rig()
        r.leave.onMenuDown()
        advanceTimeBy(1_000)
        r.leave.onMenuUp()
        advanceTimeBy(10_000)
        assertNull(r.leave.band.value)
    }

    @Test
    fun `key repeats while held do not restart the hold`() = runTest {
        val r = rig()
        r.leave.onMenuDown()
        repeat(7) { advanceTimeBy(500); r.leave.onMenuDown() }
        advanceTimeBy(501)
        assertEquals(LeaveBand(digits = 0), r.leave.band.value)
    }

    @Test
    fun `a hold the remote timed at 4 seconds counts even if Telly saw it shorter`() = runTest {
        val r = rig()
        r.leave.onMenuDown()
        advanceTimeBy(3_850)
        r.leave.onMenuUp(heldMs = 4_100)
        assertEquals(LeaveBand(digits = 0), r.leave.band.value)
    }

    @Test
    fun `a short hold the remote timed stays short`() = runTest {
        val r = rig()
        r.leave.onMenuDown()
        advanceTimeBy(1_000)
        r.leave.onMenuUp(heldMs = 1_000)
        advanceTimeBy(10_000)
        assertNull(r.leave.band.value)
    }

    @Test
    fun `with no PIN the hold does nothing`() = runTest {
        val r = rig(pinSet = false)
        r.leave.onMenuDown()
        advanceTimeBy(10_000)
        assertNull(r.leave.band.value)
    }

    @Test
    fun `the right PIN then OK unlocks and closes the band`() = runTest {
        val r = rig()
        r.leave.onMenuDown(); advanceTimeBy(5_001); r.leave.onMenuUp()
        r.leave.type("1234")
        assertEquals(LeaveBand(digits = 4, focus = PinPad.OK), r.leave.band.value)
        assertTrue(r.leave.onKey(RemoteKey.OK))
        runCurrent()
        assertEquals(listOf("1234"), r.tried)
        assertEquals(1, r.unlocked)
        assertNull(r.leave.band.value)
        // The mode switch runs before the band closes (a YouTube channel must not reopen first).
        assertEquals(true, r.openAtUnlock)
    }

    @Test
    fun `a wrong PIN says how many tries are left and clears the digits`() = runTest {
        val r = rig()
        r.leave.onMenuDown(); advanceTimeBy(5_001)
        r.leave.type("9999")
        r.leave.onKey(RemoteKey.OK)
        runCurrent()
        assertEquals(LeaveBand(digits = 0, triesLeft = 4), r.leave.band.value)
        assertEquals(0, r.unlocked)
        r.leave.type("1")
        assertEquals(LeaveBand(digits = 1, triesLeft = 4, focus = PinPad.OK), r.leave.band.value)
    }

    @Test
    fun `too many tries lock the band`() = runTest {
        val r = rig(verdicts = mutableListOf(PinVerdict.Locked(until = 300_000L)))
        r.leave.onMenuDown(); advanceTimeBy(5_001)
        r.leave.type("0000"); r.leave.onKey(RemoteKey.OK)
        runCurrent()
        assertEquals(LeaveBand(digits = 0, lockedUntil = 300_000L), r.leave.band.value)
        // Digits and OK do nothing while locked.
        r.leave.type("1234"); r.leave.onKey(RemoteKey.OK)
        runCurrent()
        assertEquals(1, r.tried.size)
        assertEquals(0, r.unlocked)
    }

    @Test
    fun `once a lock runs out the digits work again in the same band`() = runTest {
        val r = rig(verdicts = mutableListOf(PinVerdict.Locked(until = 10_000L)))
        r.leave.onMenuDown(); advanceTimeBy(5_001); r.leave.onMenuUp()
        r.leave.type("0000"); r.leave.onKey(RemoteKey.OK)
        runCurrent()
        advanceTimeBy(5_000) // past 10 s on the clock, inside the band's 20 s
        r.leave.type("1234"); r.leave.onKey(RemoteKey.OK)
        runCurrent()
        assertEquals(1, r.unlocked)
    }

    @Test
    fun `a lock from the page shows as soon as the band opens`() = runTest {
        val r = rig(lockedUntil = 200_000L)
        r.leave.onMenuDown(); advanceTimeBy(5_001)
        assertEquals(LeaveBand(digits = 0, lockedUntil = 200_000L), r.leave.band.value)
    }

    @Test
    fun `BACK returns to the channel`() = runTest {
        val r = rig()
        r.leave.onMenuDown(); advanceTimeBy(5_001)
        r.leave.type("12")
        assertTrue(r.leave.onKey(RemoteKey.BACK))
        assertNull(r.leave.band.value)
        // Reopened, it starts empty.
        r.leave.onMenuUp(); r.leave.onMenuDown(); advanceTimeBy(5_001)
        assertEquals(LeaveBand(digits = 0), r.leave.band.value)
    }

    @Test
    fun `20 seconds without a key return to the channel`() = runTest {
        val r = rig()
        r.leave.onMenuDown(); advanceTimeBy(5_001); r.leave.onMenuUp()
        advanceTimeBy(15_000)
        r.leave.type("1")
        advanceTimeBy(19_999)
        assertEquals(LeaveBand(digits = 1, focus = PinPad.OK), r.leave.band.value)
        advanceTimeBy(2)
        assertNull(r.leave.band.value)
    }

    @Test
    fun `other keys are swallowed while the band is open and ignored while it is closed`() = runTest {
        val r = rig()
        assertFalse(r.leave.onKey(RemoteKey.CHANNEL_UP))
        assertFalse(r.leave.onKey(RemoteKey.DIGIT_1))
        r.leave.onMenuDown(); advanceTimeBy(5_001)
        assertTrue(r.leave.onKey(RemoteKey.CHANNEL_UP))
        assertTrue(r.leave.onKey(RemoteKey.MENU))
        assertEquals(LeaveBand(digits = 0), r.leave.band.value)
    }

    @Test
    fun `OK with no digits does not use a try and the seventh digit is ignored`() = runTest {
        val r = rig()
        r.leave.onMenuDown(); advanceTimeBy(5_001)
        // To the pad's OK key (from 5: down twice, right once), then OK.
        listOf(RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.RIGHT).forEach { r.leave.onKey(it) }
        assertEquals(PinPad.OK, r.leave.band.value?.focus)
        r.leave.onKey(RemoteKey.OK)
        runCurrent()
        assertTrue(r.tried.isEmpty())
        r.leave.type("1234567")
        assertEquals(LeaveBand(digits = 6, focus = PinPad.OK), r.leave.band.value)
        r.leave.onKey(RemoteKey.OK)
        runCurrent()
        assertEquals(listOf("123456"), r.tried)
    }

    @Test
    fun `a PIN removed meanwhile closes the band`() = runTest {
        val r = rig(verdicts = mutableListOf(PinVerdict.NoPin))
        r.leave.onMenuDown(); advanceTimeBy(5_001)
        r.leave.type("1234"); r.leave.onKey(RemoteKey.OK)
        runCurrent()
        assertNull(r.leave.band.value)
        assertEquals(0, r.unlocked)
    }

    @Test
    fun `the PIN can be typed with the arrows and OK on the band's pad - no number keys needed`() = runTest {
        val r = rig()
        r.leave.onMenuDown(); advanceTimeBy(4_001)
        assertEquals(PinPad.FIVE, r.leave.band.value?.focus)
        // 5 -> 4 -> 1, OK; 2, OK; 3, OK; then down to 6, left twice to 4, OK.
        listOf(RemoteKey.LEFT, RemoteKey.UP, RemoteKey.OK, RemoteKey.RIGHT, RemoteKey.OK, RemoteKey.RIGHT, RemoteKey.OK,
            RemoteKey.DOWN, RemoteKey.LEFT, RemoteKey.LEFT, RemoteKey.OK).forEach { r.leave.onKey(it) }
        assertEquals(4, r.leave.band.value?.digits)
        // A wrong extra digit, then Delete (down twice from 4, to 7 then Delete) takes it back.
        listOf(RemoteKey.OK, RemoteKey.DOWN, RemoteKey.DOWN, RemoteKey.OK).forEach { r.leave.onKey(it) }
        assertEquals(4, r.leave.band.value?.digits)
        // Right twice to the pad's OK: the PIN is tried.
        listOf(RemoteKey.RIGHT, RemoteKey.RIGHT, RemoteKey.OK).forEach { r.leave.onKey(it) }
        runCurrent()
        assertEquals(listOf("1234"), r.tried)
        assertEquals(1, r.unlocked)
    }

    @Test
    fun `a number key moves the pad's focus to its OK so number keys then OK still submit`() = runTest {
        val r = rig()
        r.leave.onMenuDown(); advanceTimeBy(4_001)
        r.leave.type("12")
        assertEquals(PinPad.OK, r.leave.band.value?.focus)
    }

    @Test
    fun `the pad stops at its edges and never wraps`() {
        assertEquals(0, LeaveSimple.move(0, RemoteKey.UP))
        assertEquals(0, LeaveSimple.move(0, RemoteKey.LEFT))
        assertEquals(PinPad.OK, LeaveSimple.move(PinPad.OK, RemoteKey.RIGHT))
        assertEquals(PinPad.OK, LeaveSimple.move(PinPad.OK, RemoteKey.DOWN))
        assertEquals(PinPad.ZERO, LeaveSimple.move(PinPad.OK, RemoteKey.LEFT))
    }

    @Test
    fun `only the button that started a hold ends it`() = runTest {
        val r = rig()
        r.leave.onMenuDown(code = 23)
        advanceTimeBy(1_000)
        // Another button's release (or this one under a new job) does not end it...
        r.leave.onMenuUp(heldMs = 1_000, code = 82)
        // ...and a second press does not restart it.
        r.leave.onMenuDown(code = 82)
        advanceTimeBy(500)
        r.leave.onMenuUp(heldMs = 1_500, code = 23)
        advanceTimeBy(10_000)
        assertNull(r.leave.band.value, "released after 1.5 s: no band")
    }
}
