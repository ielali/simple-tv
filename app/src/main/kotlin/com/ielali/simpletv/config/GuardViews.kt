package com.ielali.simpletv.config

import com.ielali.simpletv.data.AppSettings
import com.ielali.simpletv.guard.ButtonRoles
import com.ielali.simpletv.guard.GuardKeys
import com.ielali.simpletv.guard.HomeGuardPolicy
import com.ielali.simpletv.guard.KeyLogEntry
import kotlinx.serialization.Serializable

/**
 * What the page sees of the remote's buttons (/api/keys). Android-free so both builds' answers are
 * unit tested: the play build has no guard (ADR-033, S7), so no button there is blocked or brings
 * Telly back. /api/guard itself is each flavour's GuardRoutes.
 */
object GuardViews {

    @Serializable
    data class KeyRow(
        val atMillis: Long, val keyCode: Int, val name: String, val source: String, val action: String,
        val needed: Boolean, val blockedByDefault: Boolean, val blocked: Boolean, val blockable: Boolean,
        val returnsHome: Boolean,
        /** "list", "previous", "menu" or "" (ButtonRoles), and whether the button may be given a job. */
        val role: String = "",
        val assignable: Boolean = false,
    )

    /** Without a guard nothing blocks a button or sends HOME back to Telly, so none is offered. */
    fun keyRows(entries: List<KeyLogEntry>, s: AppSettings, guarded: Boolean): List<KeyRow> {
        val extra = s.guardBlockedKeys.toSet()
        return entries.map {
            KeyRow(
                it.atMillis, it.keyCode, it.name, it.source, it.action,
                needed = it.keyCode in GuardKeys.PROTECTED,
                blockedByDefault = guarded && it.keyCode in GuardKeys.DEFAULT_BLOCKED,
                blocked = guarded && it.keyCode in extra,
                blockable = guarded && HomeGuardPolicy.isBlockable(it.keyCode),
                returnsHome = guarded && it.keyCode in GuardKeys.GO_HOME,
                role = when (ButtonRoles.roleOf(it.keyCode, s.listButtons, s.previousButtons, s.menuButtons)) {
                    ButtonRoles.Role.CHANNEL_LIST -> "list"
                    ButtonRoles.Role.PREVIOUS_CHANNEL -> "previous"
                    ButtonRoles.Role.MENU -> "menu"
                    null -> ""
                },
                assignable = ButtonRoles.assignable(it.keyCode),
            )
        }
    }
}
