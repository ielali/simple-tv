package com.ielali.simpletv.tv

import com.ielali.simpletv.data.TvMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Full mode's sections, in the tab row's order: Settings is its last item (ADR-036). */
enum class Tab { LIVE, GUIDE, FILMS, SERIES, SEARCH, SETTINGS }

/** Where focus is: the tab row, or the open tab's content. */
enum class ShellFocus { TABS, CONTENT }

/** Settings' rows. M3 has only the TV mode; M7 brings the rest of the Settings board. */
enum class SettingsItem { TV_MODE }

/** The TV mode dialog (board Mode): the focused card, and whether Simple waits for a second OK. */
data class ModeDialog(val focused: TvMode, val confirming: Boolean = false)

data class ShellState(
    val tab: Tab = Tab.LIVE,
    val focus: ShellFocus = ShellFocus.TABS,
    val settingsItem: SettingsItem = SettingsItem.TV_MODE,
    val modeDialog: ModeDialog? = null,
)

enum class ShellAction {
    /** BACK on Live TV's tab: Telly leaves for the TV's home, as an ordinary app does (F5, Q1). */
    EXIT,
    /** The household chose Simple mode and confirmed it. No PIN: Simple mode only takes away (S6). */
    SWITCH_TO_SIMPLE,
}

data class ShellResult(val handled: Boolean, val action: ShellAction? = null)

/**
 * Full mode's shell (M3): the tab row, Settings with the TV mode, and BACK at the top level (Q1:
 * content → tab row, another tab → Live TV, Live TV → leave Telly). Pure: the screen draws [state]
 * and sends every remote key here; [ShellResult.handled] false lets the system have it.
 */
class ShellController {
    private val _state = MutableStateFlow(ShellState())
    val state: StateFlow<ShellState> = _state.asStateFlow()

    /** [rtl]: the TV reads right to left, so the arrows mirror along the tab row. */
    fun onKey(key: RemoteKey?, rtl: Boolean): ShellResult {
        val s = _state.value
        s.modeDialog?.let { return onDialogKey(key, it, rtl) }
        return when (s.focus) {
            ShellFocus.TABS -> onTabKey(key, s, rtl)
            ShellFocus.CONTENT -> onContentKey(key, s)
        }
    }

    private fun onTabKey(key: RemoteKey?, s: ShellState, rtl: Boolean): ShellResult {
        val next = if (rtl) RemoteKey.LEFT else RemoteKey.RIGHT
        val previous = if (rtl) RemoteKey.RIGHT else RemoteKey.LEFT
        val tabs = Tab.entries
        return when (key) {
            next -> { move(tabs[(s.tab.ordinal + 1).coerceAtMost(tabs.lastIndex)]); HANDLED }
            previous -> { move(tabs[(s.tab.ordinal - 1).coerceAtLeast(0)]); HANDLED }
            RemoteKey.DOWN, RemoteKey.OK -> {
                if (hasContent(s.tab)) _state.value = s.copy(focus = ShellFocus.CONTENT)
                HANDLED
            }
            RemoteKey.UP -> HANDLED
            RemoteKey.BACK, RemoteKey.ESCAPE ->
                if (s.tab != Tab.LIVE) { move(Tab.LIVE); HANDLED } else ShellResult(true, ShellAction.EXIT)
            else -> NOT_HANDLED
        }
    }

    private fun onContentKey(key: RemoteKey?, s: ShellState): ShellResult = when (key) {
        // Settings' list has one row in M3: up from its top goes back to the tab row.
        RemoteKey.UP, RemoteKey.BACK, RemoteKey.ESCAPE -> { _state.value = s.copy(focus = ShellFocus.TABS); HANDLED }
        RemoteKey.OK -> {
            if (s.tab == Tab.SETTINGS && s.settingsItem == SettingsItem.TV_MODE) {
                _state.value = s.copy(modeDialog = ModeDialog(focused = TvMode.FULL))
            }
            HANDLED
        }
        RemoteKey.DOWN, RemoteKey.LEFT, RemoteKey.RIGHT -> HANDLED
        else -> NOT_HANDLED
    }

    /** The dialog keeps every named key while it is open; two cards, Full first. */
    private fun onDialogKey(key: RemoteKey?, d: ModeDialog, rtl: Boolean): ShellResult {
        val s = _state.value
        val toSimple = if (rtl) RemoteKey.LEFT else RemoteKey.RIGHT
        val toFull = if (rtl) RemoteKey.RIGHT else RemoteKey.LEFT
        return when (key) {
            null -> NOT_HANDLED
            toSimple -> { _state.value = s.copy(modeDialog = ModeDialog(TvMode.SIMPLE)); HANDLED }
            toFull -> { _state.value = s.copy(modeDialog = ModeDialog(TvMode.FULL)); HANDLED }
            RemoteKey.OK -> when {
                d.focused == TvMode.FULL -> { _state.value = s.copy(modeDialog = null); HANDLED }
                !d.confirming -> { _state.value = s.copy(modeDialog = d.copy(confirming = true)); HANDLED }
                else -> { _state.value = s.copy(modeDialog = null); ShellResult(true, ShellAction.SWITCH_TO_SIMPLE) }
            }
            RemoteKey.BACK, RemoteKey.ESCAPE -> {
                _state.value = s.copy(modeDialog = if (d.confirming) d.copy(confirming = false) else null)
                HANDLED
            }
            else -> HANDLED
        }
    }

    private fun move(tab: Tab) {
        _state.value = _state.value.copy(tab = tab, focus = ShellFocus.TABS)
    }

    /** Tabs with something to focus in M3. Live TV joins in slice 4, the rest in their milestones. */
    private fun hasContent(tab: Tab) = tab == Tab.SETTINGS

    private companion object {
        val HANDLED = ShellResult(true)
        val NOT_HANDLED = ShellResult(false)
    }
}
