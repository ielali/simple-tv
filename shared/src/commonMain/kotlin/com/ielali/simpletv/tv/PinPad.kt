package com.ielali.simpletv.tv

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the PIN pad's dialog shows: the pad, the way to a forgotten PIN, or that no PIN is set yet. */
enum class PadPanel {
    PAD,
    /** Forgot PIN? (plan Q7): the page's address and QR code; the page then asks the TV for a one-time code. */
    FORGOT,
    /** No PIN set (plan Q5): hidden categories stay hidden; the page is where one is chosen. */
    NO_PIN,
}

/**
 * The PIN pad on screen (boards Pin, Pin-wrong, Pin-locked). [digits] is how many are typed, never
 * which: six slots whatever the PIN's length. [focus] is a key of [PinPad.KEYS]. After a failure
 * exactly one of [triesLeft] and [lockedUntil] is set.
 */
data class PinPadState(
    val panel: PadPanel = PadPanel.PAD,
    val digits: Int = 0,
    val focus: Int = PinPad.FIVE,
    val triesLeft: Int? = null,
    val lockedUntil: Long? = null,
) {
    fun locked(now: Long) = lockedUntil != null && now < lockedUntil
}

/**
 * Full mode's PIN pad (M4, F4): shows hidden categories for the session. A 3×4 grid (1–9, Delete,
 * 0, OK) and Forgot PIN? below it, never mirrored (handover section 6). Number keys type too, and
 * tune nothing while it is open (ADR-036). Tries go through [verify], the page's sign-in check, so
 * the TV and the page share 5 tries and the 5-minute lock. The TV never shows the PIN (A8).
 */
class PinPad(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val pinSet: () -> Boolean,
    /** Until when the page's sign-in is locked (0 when it is not). */
    private val lockedUntil: () -> Long,
    private val verify: suspend (String) -> PinVerdict,
    private val onUnlock: () -> Unit,
) {
    private val _state = MutableStateFlow<PinPadState?>(null)
    val state: StateFlow<PinPadState?> = _state.asStateFlow()

    private var entered = ""
    private var checking = false
    /** Counts the pad's openings: a check that lands after the pad closed (or opened again) is dropped. */
    private var session = 0

    val isOpen: Boolean get() = _state.value != null

    fun open() {
        session++
        checking = false
        entered = ""
        if (!pinSet()) { _state.value = PinPadState(panel = PadPanel.NO_PIN); return }
        val until = lockedUntil().takeIf { it > clock() }
        _state.value = PinPadState(focus = if (until != null) FORGOT else FIVE, lockedUntil = until)
    }

    fun close() {
        session++
        checking = false
        entered = ""
        _state.value = null
    }

    /** Every key while open is the pad's (true); [repeat]: a held key, of which only the arrows act. */
    fun onKey(key: RemoteKey?, repeat: Boolean = false): Boolean {
        if (_state.value == null) return false
        // Keys Telly has no name for (volume, mute, power) go on to the system (A1).
        if (key == null) return false
        syncLock()
        val s = _state.value ?: return false
        if (repeat && key !in ARROWS) return true
        if (s.panel != PadPanel.PAD) {
            if (key == RemoteKey.BACK || key == RemoteKey.ESCAPE || key == RemoteKey.OK) back()
            return true
        }
        key?.digit?.let { type(it); return true }
        when (key) {
            RemoteKey.UP -> moveTo(up(s.focus))
            RemoteKey.DOWN -> moveTo(down(s.focus))
            RemoteKey.LEFT -> moveTo(side(s.focus, -1))
            RemoteKey.RIGHT -> moveTo(side(s.focus, 1))
            RemoteKey.OK -> press(s.focus)
            RemoteKey.BACK, RemoteKey.ESCAPE -> close()
            else -> Unit
        }
        return true
    }

    /**
     * Back from Forgot PIN? to the pad, as the page has things now (a PIN removed, a lock cleared);
     * from the no-PIN panel, closed. Also a tap on the panel's BACK hint.
     */
    fun back() {
        val s = _state.value ?: return
        when {
            s.panel == PadPanel.PAD -> close()
            s.panel == PadPanel.NO_PIN -> close()
            !pinSet() -> _state.value = PinPadState(panel = PadPanel.NO_PIN)
            else -> { _state.value = s.copy(panel = PadPanel.PAD); syncLock() }
        }
    }

    /** A key of the pad pressed: OK on it, or a tap. */
    fun press(i: Int) {
        val s = _state.value ?: return
        if (s.panel != PadPanel.PAD) return
        _state.value = s.copy(focus = i.coerceIn(0, FORGOT))
        when (i) {
            DELETE -> if (entered.isNotEmpty() && !checking && !lockedNow()) {
                entered = entered.dropLast(1)
                _state.value = _state.value?.copy(digits = entered.length)
            }
            OK -> submit()
            FORGOT -> _state.value = _state.value?.copy(panel = PadPanel.FORGOT)
            in 0 until KEYS.size -> KEYS[i].digitOf()?.let(::type)
        }
    }

    /**
     * The lock as the page's sign-in has it now: one that started on the page while the pad was open
     * holds here too, and one a PIN change cleared lets the new PIN be typed at once.
     */
    private fun syncLock() {
        val s = _state.value ?: return
        if (s.panel != PadPanel.PAD) return
        val until = lockedUntil().takeIf { it > clock() }
        if (until == s.lockedUntil) return
        _state.value = when {
            until != null -> s.copy(lockedUntil = until, triesLeft = null, digits = 0, focus = FORGOT).also { entered = "" }
            else -> s.copy(lockedUntil = null)
        }
    }

    private fun type(d: Int) {
        val s = _state.value ?: return
        // While a try is checked the slots belong to it; typing waits for the answer.
        if (checking || lockedNow() || entered.length >= MAX_DIGITS) return
        entered += d
        // A lock that has run out is over once typing starts; the tries left stay said until the next OK.
        _state.value = s.copy(digits = entered.length, lockedUntil = null)
    }

    private fun lockedNow(): Boolean {
        val s = _state.value ?: return false
        if (s.lockedUntil == null) return false
        if (clock() < s.lockedUntil) return true
        _state.value = s.copy(lockedUntil = null)
        return false
    }

    private fun submit() {
        if (entered.isEmpty() || checking || lockedNow()) return
        val attempt = entered
        entered = ""
        checking = true
        _state.value = _state.value?.copy(digits = 0)
        val mine = session
        scope.launch {
            try {
                val v = verify(attempt)
                // Closed (BACK, Telly leaving) while it was checked: the answer shows nothing.
                if (mine != session) return@launch
                when (v) {
                    PinVerdict.Ok -> { onUnlock(); close() }
                    // Board Pin-wrong: the slots empty and focus goes back to 5 for the next try.
                    is PinVerdict.Wrong -> _state.value = _state.value?.copy(digits = 0, triesLeft = v.triesLeft, lockedUntil = null, focus = FIVE)
                    is PinVerdict.Locked -> _state.value = _state.value?.copy(digits = 0, triesLeft = null, lockedUntil = v.until, focus = FORGOT)
                    PinVerdict.NoPin -> if (isOpen) _state.value = PinPadState(panel = PadPanel.NO_PIN)
                }
            } finally {
                if (mine == session) checking = false
            }
        }
    }

    /** While locked the grid is dimmed and does nothing, so focus stays on Forgot PIN?. */
    private fun moveTo(i: Int) { if (!lockedNow()) _state.value = _state.value?.copy(focus = i) }

    private fun up(i: Int) = when {
        i == FORGOT -> ZERO
        i < COLUMNS -> i
        else -> i - COLUMNS
    }

    private fun down(i: Int) = when {
        i == FORGOT -> FORGOT
        i >= KEYS.size - COLUMNS -> FORGOT
        else -> i + COLUMNS
    }

    private fun side(i: Int, dir: Int): Int {
        if (i == FORGOT) return FORGOT
        val col = i % COLUMNS + dir
        return if (col in 0 until COLUMNS) i + dir else i
    }

    companion object {
        /** The grid's keys, row by row, left to right in every language. */
        val KEYS = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "DEL", "0", "OK")
        const val COLUMNS = 3
        const val FIVE = 4
        const val DELETE = 9
        const val ZERO = 10
        const val OK = 11
        /** Forgot PIN?, below the grid. */
        const val FORGOT = 12
        const val MAX_DIGITS = 6
        val ARROWS = setOf(RemoteKey.UP, RemoteKey.DOWN, RemoteKey.LEFT, RemoteKey.RIGHT)

        private fun String.digitOf(): Int? = singleOrNull()?.takeIf { it in '0'..'9' }?.let { it - '0' }
    }
}
