package com.ielali.simpletv.boot

/**
 * Which Telly brings the TV up after a boot or an update (S8). The debug build
 * (`com.ielali.simpletv.debug`) can sit beside the release app on the same TV; then the release app
 * owns the screen and the guard: the debug one stays down until it is opened by hand, and never
 * turns its own guard on (YieldingGuard).
 */
object BootTakeover {
    const val DEBUG_SUFFIX = ".debug"

    /** The release app's package: [ownPackage] itself, or without the debug suffix. */
    fun releasePackageOf(ownPackage: String): String = ownPackage.removeSuffix(DEBUG_SUFFIX)

    /** True unless this is a debug build and the release app is installed ([isInstalled] asks). */
    fun shouldStart(ownPackage: String, isInstalled: (String) -> Boolean): Boolean {
        val release = releasePackageOf(ownPackage)
        return ownPackage == release || !isInstalled(release)
    }

    /** True for a debug build while the release app is installed: it leaves the TV to that app. */
    fun yieldsToRelease(ownPackage: String, isInstalled: (String) -> Boolean): Boolean =
        !shouldStart(ownPackage, isInstalled)
}
