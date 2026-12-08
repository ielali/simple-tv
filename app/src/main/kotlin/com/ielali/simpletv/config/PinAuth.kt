package com.ielali.simpletv.config

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom

/**
 * PIN sign-in for the config page: 4 to 6 digits, 5 wrong tries then a 5-minute lock, sessions held
 * in memory so they end when the TV restarts. Plain HTTP on the home network (HTTPS is parked), so
 * this guards against casual access, not a determined attacker on the Wi-Fi.
 *
 * Pure apart from the random token source, so the rules are unit tested with a fake clock.
 */
class PinAuth(
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    private val maxTries: Int = 5,
    private val lockMs: Long = 5 * 60_000L,
    private val codeMs: Long = CODE_MS,
) {
    /** A one-time sign-in code the TV shows for [codeMs] when the page's "Forgot PIN?" asks (ADR-033). */
    data class OneTimeCode(val code: String, val expiresAt: Long)

    sealed interface CodeRequest {
        /** A new code is on the TV until [expiresAt]. */
        data class Shown(val expiresAt: Long) : CodeRequest
        /** One is already showing: it stays, so asking again cannot keep changing the TV's screen. */
        data class AlreadyShowing(val expiresAt: Long) : CodeRequest
        data class Locked(val retryAfterSeconds: Long) : CodeRequest
        data object NoPin : CodeRequest
    }

    sealed interface LoginResult {
        data class Ok(val token: String) : LoginResult
        data class Wrong(val triesLeft: Int) : LoginResult
        data class Locked(val retryAfterSeconds: Long) : LoginResult
        data object NoPin : LoginResult
    }

    private val _code = MutableStateFlow<OneTimeCode?>(null)

    /** The code the TV should show now, if any; the screen hides it once [OneTimeCode.expiresAt] passes. */
    val code: StateFlow<OneTimeCode?> = _code.asStateFlow()

    private val sessions = HashSet<String>()
    private var failures = 0
    private var lockedUntil = 0L

    @Synchronized
    fun lockedUntil(): Long = if (clock() < lockedUntil) lockedUntil else 0L

    @Synchronized
    fun login(entered: String, pin: String?): LoginResult = attempt(entered, pin) { LoginResult.Ok(issue()) }

    /**
     * The TV's own PIN check (holding MENU to leave Simple mode): the same tries and lock as the page,
     * but no session, since nothing on the TV signs in. Ok carries an empty token.
     */
    @Synchronized
    fun check(entered: String, pin: String?): LoginResult = attempt(entered, pin) { LoginResult.Ok("") }

    private fun attempt(entered: String, pin: String?, ok: () -> LoginResult): LoginResult {
        if (pin.isNullOrEmpty()) return LoginResult.NoPin
        val now = clock()
        if (now < lockedUntil) return LoginResult.Locked((lockedUntil - now + 999) / 1000)
        if (constantTimeEquals(entered, pin)) {
            failures = 0
            return ok()
        }
        return fail(now)
    }

    private fun fail(now: Long): LoginResult {
        failures++
        if (failures >= maxTries) {
            failures = 0
            lockedUntil = now + lockMs
            _code.value = null
            return LoginResult.Locked((lockMs + 999) / 1000)
        }
        return LoginResult.Wrong(maxTries - failures)
    }

    /**
     * "Forgot PIN?": puts a 6-digit code on the TV for 2 minutes. Only with a PIN set (otherwise the
     * page is open anyway), not while locked, and never a second code while one is showing.
     */
    @Synchronized
    fun requestCode(pinSet: Boolean): CodeRequest {
        if (!pinSet) return CodeRequest.NoPin
        val now = clock()
        if (now < lockedUntil) return CodeRequest.Locked((lockedUntil - now + 999) / 1000)
        _code.value?.takeIf { now < it.expiresAt }?.let { return CodeRequest.AlreadyShowing(it.expiresAt) }
        val digits = (0 until 6).joinToString("") { random.nextInt(10).toString() }
        val c = OneTimeCode(digits, now + codeMs)
        _code.value = c
        return CodeRequest.Shown(c.expiresAt)
    }

    /**
     * Signs in with the TV's one-time code: once only, before it expires. A wrong code counts as a
     * wrong PIN, so guessing codes meets the same lock.
     */
    @Synchronized
    fun loginWithCode(entered: String, pin: String?): LoginResult {
        if (pin.isNullOrEmpty()) return LoginResult.NoPin
        val now = clock()
        if (now < lockedUntil) return LoginResult.Locked((lockedUntil - now + 999) / 1000)
        val live = _code.value?.takeIf { now < it.expiresAt }
        if (live != null && constantTimeEquals(entered, live.code)) {
            _code.value = null
            failures = 0
            return LoginResult.Ok(issue())
        }
        return fail(now)
    }

    /** BACK on the TV closes the code early; it then no longer works. */
    @Synchronized
    fun dismissCode() { _code.value = null }

    /** Clears [expired] once it runs out; a newer code (asked for at that very moment) stays. */
    @Synchronized
    fun expire(expired: OneTimeCode) { if (_code.value == expired) _code.value = null }

    /** A new session, for whoever just set the PIN (they proved nothing more is needed). */
    @Synchronized
    fun issue(): String {
        val token = ByteArray(24).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        sessions += token
        return token
    }

    @Synchronized
    fun isValid(token: String?): Boolean = token != null && token in sessions

    @Synchronized
    fun revoke(token: String?) { if (token != null) sessions.remove(token) }

    /** Setting or changing the PIN signs everyone out. */
    @Synchronized
    fun reset() {
        _code.value = null
        sessions.clear()
        failures = 0
        lockedUntil = 0L
    }

    companion object {
        /** How long the one-time code shows on the TV. */
        const val CODE_MS = 2 * 60_000L

        private val valid = Regex("""^[0-9]{4,6}$""")
        fun isValidPin(pin: String): Boolean = valid.matches(pin)

        private fun constantTimeEquals(a: String, b: String): Boolean {
            if (a.length != b.length) return false
            var diff = 0
            for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
            return diff == 0
        }
    }
}
