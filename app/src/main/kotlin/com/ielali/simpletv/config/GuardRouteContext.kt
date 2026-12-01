package com.ielali.simpletv.config

import com.ielali.simpletv.data.AppSettings
import com.ielali.simpletv.guard.Guard

/**
 * What each flavour's `GuardRoutes.install` may use. Plain values and functions, so the routes can
 * be served by a test engine without an Android context.
 */
class GuardRouteContext(
    val guard: Guard,
    val settings: () -> AppSettings,
    val saveSettings: suspend (AppSettings) -> AppSettings,
    val clock: () -> Long = System::currentTimeMillis,
)
