package com.ielali.simpletv.boot

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.ielali.simpletv.data.AppSettings
import com.ielali.simpletv.data.ModeEffects
import com.ielali.simpletv.data.SettingsRepository
import com.ielali.simpletv.data.TvMode
import com.ielali.simpletv.guard.Guard
import com.ielali.simpletv.guard.applyForMode

/**
 * A mode switch's steps on Android (ADR-033). The home screen offer is the `HomeEntry` activity alias:
 * switched off, Google TV's home is the only one left, and switched on it returns to the manifest's
 * default. Only Telly's own component changes; the stock home is never touched (A5).
 */
class AndroidModeEffects(
    private val context: Context,
    private val settings: SettingsRepository,
    private val guard: Guard,
    private val serverOn: () -> Boolean,
    private val bringForward: () -> Unit,
) : ModeEffects {

    override fun current(): AppSettings = settings.current()

    override suspend fun save(mode: TvMode): AppSettings = settings.update { com.ielali.simpletv.data.ModeRules.withMode(it, mode) }

    override fun serverOn(): Boolean = serverOn.invoke()

    override fun offerHome(offered: Boolean): Boolean = runCatching {
        val state = if (offered) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val pm = context.packageManager
        val home = ComponentName(context, HOME_ENTRY)
        if (pm.getComponentEnabledSetting(home) != state) {
            pm.setComponentEnabledSetting(home, state, PackageManager.DONT_KILL_APP)
        }
        true
    }.getOrElse { Log.w(TAG, "Could not change the home screen offer", it); false }

    override fun applyGuard(wanted: Boolean): Boolean = guard.applyForMode(wanted)

    override fun ensureGuard(wanted: Boolean) = guard.ensureEnabledIfWanted(wanted)

    override fun bringForward() = bringForward.invoke()

    private companion object {
        const val TAG = "TellyMode"
        /** The alias in AndroidManifest.xml; the namespace, not the package, so debug builds find it too. */
        const val HOME_ENTRY = "com.ielali.simpletv.HomeEntry"
    }
}
