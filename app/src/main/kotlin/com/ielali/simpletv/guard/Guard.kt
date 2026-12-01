package com.ielali.simpletv.guard

import kotlinx.serialization.json.JsonElement

/**
 * What the rest of Telly needs from the home guard (ADR-033, S7). Only the `sideload` build has a
 * guard: its `GuardFactory` returns the accessibility-service guard. The `play` build's returns
 * `NoGuard`, so the YouTube-app hand-off still works, with no banner drawn over YouTube.
 *
 * Each flavour defines `com.ielali.simpletv.guard.GuardFactory.create(context)`; main code never
 * names a guard class itself.
 */
interface Guard {
    /** False in the play build: there is no guard to switch on, pause or teach. */
    val available: Boolean

    /** The accessibility service is switched on in Android's settings. */
    fun isServiceEnabled(): Boolean

    /** Telly holds WRITE_SECURE_SETTINGS and can switch its own service on and off. */
    fun canSelfManage(): Boolean

    /** Switches the service to [enabled]; true when Android's settings now match. */
    fun apply(enabled: Boolean): Boolean

    /** Self-repair at app start and boot: Android can switch services off after a crash or update. */
    fun ensureEnabledIfWanted(wanted: Boolean)

    /** YouTube's "Who's watching?" screen: what the guard knows of it. */
    fun picker(): PickerStatus

    /** Remembers the screen on the TV now as YouTube's account screen. */
    suspend fun rememberPicker(): RememberResult

    suspend fun forgetPicker()

    /** What the guard last saw on YouTube's screen (/api/debug/youtube-screen); null without a guard. */
    fun youtubeScreen(): JsonElement?
}

data class PickerStatus(
    /** Last automatic choice on YouTube's account screen; 0 if it never happened. */
    val lastActionAt: Long = 0L,
    val lastAction: String = "",
    /** When the account screen's look was remembered; 0 if never. */
    val learnedAt: Long = 0L,
    /** Recognising it needs screenshots (Android 11) and pressing OK (Android 13). */
    val supported: Boolean = false,
)

enum class RememberResult { SAVED, NO_GUARD, NEEDS_ANDROID_13, NOT_RUNNING, NO_CAPTURE, BLANK }
