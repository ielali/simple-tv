package com.ielali.simpletv.guard

/**
 * The guard as the app uses it: [inner], except that while [yields] (a debug build beside the release
 * app, BootTakeover.yieldsToRelease) it never turns itself on, whether at start-up, at boot or from
 * the page. Two guards would fight over HOME (S8); turning it off is always allowed.
 */
class YieldingGuard(private val inner: Guard, private val yields: () -> Boolean) : Guard by inner {

    override fun apply(enabled: Boolean): Boolean =
        if (enabled && yields()) false else inner.apply(enabled)

    override fun ensureEnabledIfWanted(wanted: Boolean) {
        if (!yields()) inner.ensureEnabledIfWanted(wanted)
    }

    val wrapped: Guard get() = inner
}

/** The flavour's own guard, behind any [YieldingGuard], for flavour code that needs its extras. */
fun Guard.unwrapped(): Guard = if (this is YieldingGuard) wrapped else this
