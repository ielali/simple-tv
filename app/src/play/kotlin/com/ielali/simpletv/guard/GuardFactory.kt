package com.ielali.simpletv.guard

import android.content.Context

/** The play build has no home guard (ADR-033, S7): no accessibility service, no WRITE_SECURE_SETTINGS. */
object GuardFactory {
    @Suppress("UNUSED_PARAMETER")
    fun create(context: Context): Guard = NoGuard
}

/** Nothing to switch on, pause or teach. The YouTube-app hand-off works without a banner over YouTube. */
object NoGuard : Guard {
    override val available = false
    override fun apply(enabled: Boolean) = !enabled
    override fun ensureEnabledIfWanted(wanted: Boolean) = Unit
}
