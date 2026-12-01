package com.ielali.simpletv.config

import com.ielali.simpletv.data.AppSettings
import com.ielali.simpletv.guard.ButtonRoles
import com.ielali.simpletv.guard.Guard
import com.ielali.simpletv.guard.GuardKeys
import com.ielali.simpletv.guard.HomeGuardPolicy
import com.ielali.simpletv.guard.KeyLogEntry
import kotlinx.serialization.Serializable

/**
 * What the page sees of the home guard (/api/guard) and of the remote's buttons (/api/keys).
 * Android-free so both builds' answers are unit tested: the play build has no guard (ADR-033, S7),
 * so it says `available: false`, and no button there is blocked or brings Telly back.
 */
object GuardViews {

    @Serializable
    data class KeyName(val code: Int, val name: String)

    @Serializable
    data class GuardStatus(
        val guardEnabled: Boolean,
        val serviceEnabled: Boolean,
        val canSelfManage: Boolean,
        val pausedUntil: Long,
        val now: Long,
        val blockedKeys: List<KeyName>,
        /** Last automatic choice on YouTube's account screen; 0 if it never happened. */
        val youtubePickerAt: Long = 0L,
        val youtubePickerAction: String = "",
        /** When the account screen's look was remembered; 0 if never. */
        val youtubePickerLearnedAt: Long = 0L,
        /** Recognising it needs screenshots (Android 11) and pressing OK (Android 13). */
        val youtubePickerSupported: Boolean = false,
        /** False in the play build, which has no guard: the page leaves the guard card out. */
        val available: Boolean = true,
    )

    @Serializable
    data class KeyRow(
        val atMillis: Long, val keyCode: Int, val name: String, val source: String, val action: String,
        val needed: Boolean, val blockedByDefault: Boolean, val blocked: Boolean, val blockable: Boolean,
        val returnsHome: Boolean,
        /** "list", "previous" or "" (ButtonRoles), and whether the button may be given a job. */
        val role: String = "",
        val assignable: Boolean = false,
    )

    fun status(guard: Guard, s: AppSettings, now: Long, keyName: (Int) -> String): GuardStatus {
        val picker = guard.picker()
        return GuardStatus(
            guardEnabled = s.guardEnabled,
            serviceEnabled = guard.isServiceEnabled(),
            canSelfManage = guard.canSelfManage(),
            pausedUntil = s.guardPausedUntil,
            now = now,
            blockedKeys = s.guardBlockedKeys.map { KeyName(it, keyName(it)) },
            youtubePickerAt = picker.lastActionAt,
            youtubePickerAction = picker.lastAction,
            youtubePickerLearnedAt = picker.learnedAt,
            youtubePickerSupported = picker.supported,
            available = guard.available,
        )
    }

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
                role = when (ButtonRoles.roleOf(it.keyCode, s.listButtons, s.previousButtons)) {
                    ButtonRoles.Role.CHANNEL_LIST -> "list"
                    ButtonRoles.Role.PREVIOUS_CHANNEL -> "previous"
                    null -> ""
                },
                assignable = ButtonRoles.assignable(it.keyCode),
            )
        }
    }
}
