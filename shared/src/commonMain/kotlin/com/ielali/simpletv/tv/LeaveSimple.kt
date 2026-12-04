package com.ielali.simpletv.tv

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the PIN check said (the page's sign-in rules: 5 tries, then a 5-minute lock). */
sealed interface PinVerdict {
    data object Ok : PinVerdict
    data class Wrong(val triesLeft: Int) : PinVerdict
    /** Locked until [until] (the clock's millis). */
    data class Locked(val until: Long) : PinVerdict
    /** No PIN is set any more. */
    data object NoPin : PinVerdict
}

/**
 * The leave-PIN band on screen: how many digits are typed (never which), and what went wrong.
 * Exactly one of [triesLeft] and [lockedUntil] is set after a failure.
 */
data class LeaveBand(val digits: Int, val triesLeft: Int? = null, val lockedUntil: Long? = null)

/**
 * Leaving Simple mode from the remote (S6, ADR-033/036/039): hold OK or MENU for 4 s, type the PIN with the
 * number keys, then OK. Off while no PIN is set. BACK, or 20 s without a key, returns to the channel.
 * Tries count against the page's lock ([verify]); the band never says what the PIN unlocks.
 *
 * Driven by the screen and, over the YouTube app, by the home guard. [onMenuDown] may be called for
 * every key repeat; the hold is timed from the first, and [onMenuUp] ends it.
 */
class LeaveSimple(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val pinSet: () -> Boolean,
    /** Until when the page's sign-in is locked (0 when it is not). */
    private val lockedUntil: () -> Long,
    private val verify: suspend (String) -> PinVerdict,
    private val onUnlock: suspend () -> Unit,
    private val holdMs: Long = HOLD_MS,
    private val idleMs: Long = IDLE_MS,
) {
    private val _band = MutableStateFlow<LeaveBand?>(null)
    val band: StateFlow<LeaveBand?> = _band.asStateFlow()

    private var entered = ""
    private var holdJob: Job? = null
    private var idleJob: Job? = null
    private var checking = false

    val isOpen: Boolean get() = _band.value != null

    fun onMenuDown() {
        if (isOpen || holdJob?.isActive == true || !pinSet()) return
        holdJob = scope.launch {
            delay(holdMs)
            open()
        }
    }

    /**
     * MENU let go. [heldMs] is how long the remote says it was held (the key events' own times): a
     * 4 s hold whose key-down reached Telly late still counts, on remotes that send no repeats.
     */
    fun onMenuUp(heldMs: Long? = null) {
        val waiting = holdJob?.isActive == true
        holdJob?.cancel()
        holdJob = null
        if (waiting && heldMs != null && heldMs >= holdMs && !isOpen && pinSet()) open()
    }

    /** A key while the band may be open; true when the band took it (every key does while it is open). */
    fun onKey(key: RemoteKey?): Boolean {
        val band = _band.value ?: return false
        restartIdle()
        val digit = key?.digit
        when {
            key == RemoteKey.BACK || key == RemoteKey.ESCAPE -> close()
            band.lockedUntil != null && clock() < band.lockedUntil -> Unit
            digit != null -> if (entered.length < MAX_DIGITS) {
                entered += digit
                _band.value = band.copy(digits = entered.length, lockedUntil = null)
            }
            key == RemoteKey.OK -> submit()
        }
        return true
    }

    fun close() {
        idleJob?.cancel()
        entered = ""
        _band.value = null
    }

    private fun open() {
        entered = ""
        val until = lockedUntil()
        _band.value = LeaveBand(digits = 0, lockedUntil = until.takeIf { it > clock() })
        restartIdle()
    }

    private fun submit() {
        if (entered.isEmpty() || checking) return
        val attempt = entered
        entered = ""
        checking = true
        scope.launch {
            try {
                when (val v = verify(attempt)) {
                    // The switch first: the band closing lets a YouTube channel go back to its app, which
                    // must not happen while the TV is still in Simple mode.
                    PinVerdict.Ok -> { onUnlock(); close() }
                    is PinVerdict.Wrong -> if (isOpen) _band.value = LeaveBand(digits = 0, triesLeft = v.triesLeft)
                    is PinVerdict.Locked -> if (isOpen) _band.value = LeaveBand(digits = 0, lockedUntil = v.until)
                    PinVerdict.NoPin -> close()
                }
            } finally {
                checking = false
            }
        }
    }

    private fun restartIdle() {
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(idleMs)
            close()
        }
    }

    companion object {
        /**
         * 4 s, not 5: the Kogan's remote may let go of a held button after about 5 s, and a hold must
         * end well inside what the remote can send (ADR-039).
         */
        const val HOLD_MS = 4_000L
        const val IDLE_MS = 20_000L
        const val MAX_DIGITS = 6

        /**
         * The keys a hold is timed on: OK, which every remote has (the Kogan's has no MENU), and MENU.
         * A caregiver's Menu button arrives here already named MENU (ScreenKeys.named).
         */
        fun holdKey(key: RemoteKey?): Boolean = key == RemoteKey.OK || key == RemoteKey.MENU
    }
}
