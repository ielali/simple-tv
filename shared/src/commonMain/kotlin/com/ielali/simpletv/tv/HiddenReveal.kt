package com.ielali.simpletv.tv

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hidden categories shown for the session (F4, ADR-036): the PIN shows them, and they hide again
 * when Telly closes, the TV's screen turns off, Simple mode starts, or the household hides them.
 * App-scoped, so every Full mode screen asks the same one.
 */
class HiddenReveal {
    private val _shown = MutableStateFlow(false)
    val shown: StateFlow<Boolean> = _shown.asStateFlow()

    fun show() { _shown.value = true }

    fun hide() { _shown.value = false }
}
