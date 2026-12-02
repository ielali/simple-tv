package com.ielali.simpletv.guard

import com.ielali.simpletv.data.AppSettings

/**
 * What the rest of Telly needs from the home guard (ADR-033, S7). Only the `sideload` build has a
 * guard: its `GuardFactory` returns the accessibility-service guard. The `play` build's returns
 * `NoGuard`, so the YouTube-app hand-off still works, with no banner drawn over YouTube.
 *
 * Each flavour defines `com.ielali.simpletv.guard.GuardFactory.create(context)` and
 * `com.ielali.simpletv.config.GuardRoutes`; main code never names a guard class itself.
 */
interface Guard {
    /** False in the play build: there is no guard to switch on, pause or teach. */
    val available: Boolean

    /** Switches the service to [enabled]; true when Android's settings now match. */
    fun apply(enabled: Boolean): Boolean

    /** Self-repair at app start and boot: Android can switch services off after a crash or update. */
    fun ensureEnabledIfWanted(wanted: Boolean)
}

/**
 * A mode switch's guard step: done when Android matches [wanted], and also when this build has no
 * guard (play), since there is nothing to switch and the page should not ask for a restart.
 */
fun Guard.applyForMode(wanted: Boolean): Boolean = !available || apply(wanted)

object GuardPause {
    /**
     * Until when the TV says "Telly is paused" (0 = not paused). Only a guard that exists and is
     * wanted can be paused: a play build never shows it, whatever settings.json holds (say, copied
     * from a sideload install).
     */
    fun shownUntil(s: AppSettings, guardAvailable: Boolean): Long =
        if (guardAvailable && com.ielali.simpletv.data.ModeRules.guardWanted(s)) s.guardPausedUntil else 0L
}
