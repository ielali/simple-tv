package com.ielali.simpletv.tv

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hidden categories shown for the session (F4, ADR-036): the PIN shows them, and they hide again
 * when Telly closes, the TV's screen turns off, Simple mode starts, the PIN is changed or removed
 * on the page, or the household hides them.
 * App-scoped, so every Full mode screen asks the same one.
 */
class HiddenReveal {
    private val _shown = MutableStateFlow(false)
    val shown: StateFlow<Boolean> = _shown.asStateFlow()

    fun show() { _shown.value = true }

    fun hide() { _shown.value = false }

    /**
     * The page's PIN changed or was removed: nothing the old one showed stays shown (plan Q5); a new
     * PIN is how a household takes back what an old one let in.
     */
    fun pinChanged() = hide()
}
