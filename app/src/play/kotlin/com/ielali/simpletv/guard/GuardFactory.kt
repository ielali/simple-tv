package com.ielali.simpletv.guard

import android.content.Context
import kotlinx.serialization.json.JsonElement

/** The play build has no home guard (ADR-033, S7): no accessibility service, no WRITE_SECURE_SETTINGS. */
object GuardFactory {
    @Suppress("UNUSED_PARAMETER")
    fun create(context: Context): Guard = NoGuard
}

/** Nothing to switch on, pause or teach. The YouTube-app hand-off works without a banner over YouTube. */
object NoGuard : Guard {
    override val available = false
    override fun isServiceEnabled() = false
    override fun canSelfManage() = false
    override fun apply(enabled: Boolean) = !enabled
    override fun ensureEnabledIfWanted(wanted: Boolean) = Unit
    override fun picker() = PickerStatus()
    override suspend fun rememberPicker() = RememberResult.NO_GUARD
    override suspend fun forgetPicker() = Unit
    override fun youtubeScreen(): JsonElement? = null
}
