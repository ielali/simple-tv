package com.ielali.simpletv.boot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ielali.simpletv.MainActivity
import com.ielali.simpletv.SimpleTvApp
import com.ielali.simpletv.data.ModeRules

/**
 * Brings the TV up after the box boots, and after Simple TV is updated (installing stops the app, and
 * with it the home guard), so the viewer never sees the Android launcher.
 *
 * Android 10+ blocks activity starts from the background, with exemptions. The one Simple TV relies on
 * is an enabled accessibility service (the home guard), so the guard is re-enabled first when it is
 * wanted and the app holds WRITE_SECURE_SETTINGS. See docs/DEPLOYMENT.md.
 *
 * A debug build installed beside the release app does nothing here (BootTakeover): the release app
 * alone takes over the TV.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        if (!BootTakeover.shouldStart(context.packageName) { isInstalled(context, it) }) return
        val app = context.applicationContext as SimpleTvApp
        val s = app.settings.current()
        // Full mode is an ordinary app (F5): it does not come up by itself.
        if (!ModeRules.startsAtBoot(s.mode)) return
        app.guard.ensureEnabledIfWanted(ModeRules.guardWanted(s))
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun isInstalled(context: Context, pkg: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    private companion object {
        val ACTIONS = setOf(Intent.ACTION_BOOT_COMPLETED, "android.intent.action.QUICKBOOT_POWERON", Intent.ACTION_MY_PACKAGE_REPLACED)
    }
}
