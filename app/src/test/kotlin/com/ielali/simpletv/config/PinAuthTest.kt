package com.ielali.simpletv.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinAuthTest {

    private var now = 0L
    private val auth = PinAuth(clock = { now })

    @Test
    fun `right pin gives a session token`() {
        val r = auth.login("1234", "1234") as PinAuth.LoginResult.Ok
        assertTrue(auth.isValid(r.token))
        assertFalse(auth.isValid("nope"))
        assertFalse(auth.isValid(null))
    }

    @Test
    fun `five wrong tries lock for five minutes`() {
        (4 downTo 1).forEach { left ->
            assertEquals(PinAuth.LoginResult.Wrong(left), auth.login("0000", "1234"))
        }
        val locked = auth.login("0000", "1234") as PinAuth.LoginResult.Locked
        assertEquals(300L, locked.retryAfterSeconds)
        now += 60_000
        assertEquals(PinAuth.LoginResult.Locked(240), auth.login("1234", "1234"))
        now += 240_000
        assertTrue(auth.login("1234", "1234") is PinAuth.LoginResult.Ok)
    }

    @Test
    fun `a right pin resets the count`() {
        repeat(3) { auth.login("0000", "1234") }
        auth.login("1234", "1234")
        assertEquals(PinAuth.LoginResult.Wrong(4), auth.login("0000", "1234"))
    }

    @Test
    fun `reset signs everyone out`() {
        val r = auth.login("1234", "1234") as PinAuth.LoginResult.Ok
        auth.reset()
        assertFalse(auth.isValid(r.token))
    }

    @Test
    fun `pins are 4 to 6 digits`() {
        assertTrue(PinAuth.isValidPin("1234"))
        assertTrue(PinAuth.isValidPin("123456"))
        assertFalse(PinAuth.isValidPin("123"))
        assertFalse(PinAuth.isValidPin("12a4"))
        // Digits the remote cannot type (Android's \d takes them; the JVM's does not, so this guards the spelling).
        assertFalse(PinAuth.isValidPin("\u0661\u0662\u0663\u0664"))
        assertFalse(PinAuth.isValidPin("\uFF11\uFF12\uFF13\uFF14"))
        assertEquals(PinAuth.LoginResult.NoPin, auth.login("1234", null))
    }

    @Test
    fun `issued and revoked sessions`() {
        val auth = PinAuth(clock = { 0L })
        val t = auth.issue()
        assertTrue(auth.isValid(t))
        auth.revoke(t)
        assertFalse(auth.isValid(t))
    }

    @Test
    fun `the TV's check counts tries like the page but opens no session`() {
        assertEquals(PinAuth.LoginResult.Ok(""), auth.check("1234", "1234"))
        repeat(4) { auth.check("0000", "1234") }
        // The page's next wrong try is the fifth: the TV's tries counted.
        assertTrue(auth.login("0000", "1234") is PinAuth.LoginResult.Locked)
        assertTrue(auth.check("1234", "1234") is PinAuth.LoginResult.Locked)
        assertFalse(auth.isValid(""))
    }

    @Test
    fun `a one-time code shows for two minutes and signs in once`() {
        val shown = auth.requestCode(pinSet = true) as PinAuth.CodeRequest.Shown
        assertEquals(120_000L, shown.expiresAt)
        val code = auth.code.value!!.code
        assertEquals(6, code.length)
        assertTrue(code.all { it in '0'..'9' })
        val r = auth.loginWithCode(code, "1234") as PinAuth.LoginResult.Ok
        assertTrue(auth.isValid(r.token))
        assertEquals(null, auth.code.value)
        assertTrue(auth.loginWithCode(code, "1234") is PinAuth.LoginResult.Wrong)
    }

    @Test
    fun `a code stops working after two minutes`() {
        auth.requestCode(pinSet = true)
        val code = auth.code.value!!.code
        now += 120_000
        assertTrue(auth.loginWithCode(code, "1234") is PinAuth.LoginResult.Wrong)
    }

    @Test
    fun `asking again while a code shows keeps it`() {
        auth.requestCode(pinSet = true)
        val first = auth.code.value
        now += 30_000
        assertEquals(PinAuth.CodeRequest.AlreadyShowing(120_000L), auth.requestCode(pinSet = true))
        assertEquals(first, auth.code.value)
        now += 90_000
        assertTrue(auth.requestCode(pinSet = true) is PinAuth.CodeRequest.Shown)
    }

    @Test
    fun `wrong codes count toward the lock and the lock clears the code`() {
        auth.requestCode(pinSet = true)
        val code = auth.code.value!!.code
        val wrong = if (code == "000000") "111111" else "000000"
        repeat(4) { assertTrue(auth.loginWithCode(wrong, "1234") is PinAuth.LoginResult.Wrong) }
        assertTrue(auth.loginWithCode(wrong, "1234") is PinAuth.LoginResult.Locked)
        assertEquals(null, auth.code.value)
        assertTrue(auth.loginWithCode(code, "1234") is PinAuth.LoginResult.Locked)
        assertTrue(auth.requestCode(pinSet = true) is PinAuth.CodeRequest.Locked)
    }

    @Test
    fun `no code without a PIN and none after BACK or a PIN change`() {
        assertEquals(PinAuth.CodeRequest.NoPin, auth.requestCode(pinSet = false))
        auth.requestCode(pinSet = true)
        val code = auth.code.value!!.code
        auth.dismissCode()
        assertTrue(auth.loginWithCode(code, "1234") is PinAuth.LoginResult.Wrong)
        auth.requestCode(pinSet = true)
        auth.reset()
        assertEquals(null, auth.code.value)
    }

    @Test
    fun `an expired code is cleared but a newer one stays`() {
        auth.requestCode(pinSet = true)
        val old = auth.code.value!!
        now += 120_000
        auth.requestCode(pinSet = true)
        val fresh = auth.code.value!!
        auth.expire(old)
        assertEquals(fresh, auth.code.value)
        auth.expire(fresh)
        assertEquals(null, auth.code.value)
    }
}
