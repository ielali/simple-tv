package com.ielali.simpletv.tv

import com.ielali.simpletv.data.PageRefusal
import com.ielali.simpletv.data.TvLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Settings' end side (M7, board Settings), beyond the sections on its start side: the list of a
 * section that has one ([list], with [index] focused), and the confirmation before the setup page goes
 * off ([confirmOff], [confirmFocus] 0 Keep on, 1 Turn off). [refused] says why the page did not change.
 */
data class SettingsState(
    val list: SettingsItem? = null,
    val index: Int = 0,
    val confirmOff: Boolean = false,
    val confirmFocus: Int = KEEP_ON,
    val busy: Boolean = false,
    val refused: PageRefusal? = null,
) {
    companion object {
        const val KEEP_ON = 0
        const val TURN_OFF = 1
    }
}

/** What a key in Settings' lists asks the shell for. */
enum class SettingsAction { ADD_SUBSCRIPTION }

data class SettingsResult(val handled: Boolean, val action: SettingsAction? = null)

/**
 * Full mode's Settings beyond its sections (M7 slice 4): Subscriptions' Add subscription, the TV's
 * language, and the setup page on or off (Q6: no PIN, a confirmation before off, refused while a
 * restore waits). The sections themselves, the TV mode dialog, the PIN pad and the form are the
 * shell's ([ShellController]); this has the keys only while one of its lists or its confirmation is
 * open ([isOpen]). Pure: the screen draws [state].
 */
class SettingsController(
    private val scope: CoroutineScope,
    /** The TV's own language ([language]) and the choices, the system's first. */
    private val language: () -> String,
    private val setLanguage: (String) -> Unit,
    /** Whether the setup page runs, and turning it on or off: null when done, else why not. */
    private val pageOn: () -> Boolean,
    private val setPage: suspend (Boolean) -> PageRefusal?,
    val languages: List<String> = listOf(TvLanguage.SYSTEM) + TvLanguage.SUPPORTED.keys,
) {
    private val _state = MutableStateFlow(SettingsState())
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    /** One of the lists, or the confirmation, has the keys. */
    val isOpen: Boolean get() = _state.value.list != null || _state.value.confirmOff

    /** Sections whose OK moves focus into their list, as the arrow toward the end side does. */
    fun hasList(section: SettingsItem) = section == SettingsItem.SUBSCRIPTIONS || section == SettingsItem.LANGUAGE

    /** Focus into [section]'s list: Add subscription, or the language the TV has now. False when it has none. */
    fun enter(section: SettingsItem): Boolean {
        if (!hasList(section)) return false
        val index = if (section == SettingsItem.LANGUAGE) languages.indexOf(TvLanguage.normalise(language())).coerceAtLeast(0) else 0
        _state.value = _state.value.copy(list = section, index = index, confirmOff = false)
        return true
    }

    /** Back to the sections, any confirmation dropped. */
    fun close() {
        val s = _state.value
        if (s.list != null || s.confirmOff || s.refused != null) _state.value = s.copy(list = null, index = 0, confirmOff = false, refused = null)
    }

    /**
     * OK on the setup page's section: on, the confirmation first (board's wording: Keep on focused, so
     * a stray OK changes nothing); off, it turns on at once.
     */
    fun page() {
        val s = _state.value
        if (s.busy) return
        if (pageOn()) _state.value = s.copy(list = null, confirmOff = true, confirmFocus = SettingsState.KEEP_ON, refused = null)
        else save(on = true)
    }

    private fun save(on: Boolean) {
        _state.value = _state.value.copy(confirmOff = false, busy = true, refused = null)
        scope.launch {
            val why = try {
                setPage(on)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A write that failed (a full disk): the TV stays up and says so.
                PageRefusal.FAILED
            } finally {
                _state.value = _state.value.copy(busy = false)
            }
            _state.value = _state.value.copy(refused = why)
        }
    }

    /**
     * Keys while [isOpen]. [rtl]: the arrows mirror, so the start side is on the right. A held key's
     * repeats move focus and do nothing else. Number keys and keys Telly has no name for are not taken.
     */
    fun onKey(key: RemoteKey?, rtl: Boolean, repeat: Boolean = false): SettingsResult {
        val s = _state.value
        if (key == null || key.digit != null || !isOpen) return NOT_HANDLED
        val toEnd = if (rtl) RemoteKey.LEFT else RemoteKey.RIGHT
        val toStart = if (rtl) RemoteKey.RIGHT else RemoteKey.LEFT
        if (repeat && key !in ARROWS) return HANDLED
        if (s.confirmOff) {
            when (key) {
                toStart -> _state.value = s.copy(confirmFocus = SettingsState.KEEP_ON)
                toEnd -> _state.value = s.copy(confirmFocus = SettingsState.TURN_OFF)
                RemoteKey.OK -> confirm(s.confirmFocus)
                RemoteKey.BACK, RemoteKey.ESCAPE -> _state.value = s.copy(confirmOff = false)
                else -> Unit
            }
            return HANDLED
        }
        val size = size(s.list)
        return when (key) {
            RemoteKey.UP -> { _state.value = s.copy(index = (s.index - 1).coerceAtLeast(0)); HANDLED }
            RemoteKey.DOWN -> { _state.value = s.copy(index = (s.index + 1).coerceAtMost(size - 1)); HANDLED }
            toStart, RemoteKey.BACK, RemoteKey.ESCAPE -> { close(); HANDLED }
            RemoteKey.OK -> choose(s.list, s.index)
            else -> HANDLED
        }
    }

    private fun size(list: SettingsItem?) = when (list) {
        SettingsItem.LANGUAGE -> languages.size
        else -> 1
    }

    private fun choose(list: SettingsItem?, i: Int): SettingsResult = when (list) {
        SettingsItem.SUBSCRIPTIONS -> SettingsResult(true, SettingsAction.ADD_SUBSCRIPTION)
        SettingsItem.LANGUAGE -> {
            val tag = languages[i]
            // The screen is built again in the new language; focus stays on it there.
            if (tag != TvLanguage.normalise(language())) setLanguage(tag)
            HANDLED
        }
        else -> HANDLED
    }

    private fun confirm(choice: Int) {
        if (choice == SettingsState.TURN_OFF) save(on = false)
        else _state.value = _state.value.copy(confirmOff = false)
    }

    // Touch and accessibility actions (ADR-035).

    /** A tap on [i] of [section]'s list. */
    fun tap(section: SettingsItem, i: Int): SettingsResult {
        if (!hasList(section) || i !in 0 until size(section)) return NOT_HANDLED
        _state.value = _state.value.copy(list = section, index = i, confirmOff = false)
        return choose(section, i)
    }

    /** A tap on the confirmation's Keep on (0) or Turn off (1). */
    fun tapConfirm(choice: Int) {
        if (_state.value.confirmOff) confirm(choice)
    }

    private companion object {
        val ARROWS = setOf(RemoteKey.UP, RemoteKey.DOWN, RemoteKey.LEFT, RemoteKey.RIGHT)
        val HANDLED = SettingsResult(true)
        val NOT_HANDLED = SettingsResult(false)
    }
}
