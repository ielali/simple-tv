package com.ielali.simpletv.guard

enum class KeyAction {
    PASS,
    GO_HOME,
    SWALLOW,
    /** Send to TvController: channel control while the YouTube app is in front. */
    ROUTE,
    /** A button the caregiver gave the channel list (ADR-022): open or close it, from any screen. */
    CHANNEL_LIST,
    /** A button the caregiver gave "previous channel". */
    PREVIOUS_CHANNEL,
    /**
     * Settings (ADR-040): swallowed, except the release of a 4 s hold ([HomeGuardPolicy.settingsReleasePasses]),
     * on which Google TV opens its quick-settings panel, where Inputs is.
     */
    SETTINGS_HOLD,
}
enum class WindowAction { NONE, GO_HOME }

/** Snapshot of everything the guard needs to decide; built fresh for every event. */
data class GuardConfig(
    val enabled: Boolean = true,
    val pausedUntil: Long = 0L,
    val extraBlockedKeys: Set<Int> = emptySet(),
    /** Apps Simple TV opened on purpose (YouTube hand-off); they may stay in front. */
    val allowedExternalPackages: Set<String> = emptySet(),
    /** Buttons that open the channel list, and that go back to the previous channel (ButtonRoles). */
    val listKeys: Set<Int> = ButtonRoles.DEFAULT_LIST.toSet(),
    val previousKeys: Set<Int> = emptySet(),
    /** Spare buttons that act as MENU (ADR-039): they reach Telly's screen, and over YouTube are MENU. */
    val menuKeys: Set<Int> = emptySet(),
    /** Google TV's quick-settings panel may be up: a Settings hold opened it under 2 minutes ago. */
    val panelOpen: Boolean = false,
)

/**
 * Decides what the accessibility guard does with each key and window change.
 *
 * Idea credit: tv-vibehack (MIT) — github.com/toomramcharan/tv-vibehack. The stock Google TV home is
 * never disabled; it is covered instead, because disabling it can send Android 14 Google TV into a
 * RescueParty recovery loop.
 */
object HomeGuardPolicy {
    const val STOCK_LAUNCHER = "com.google.android.apps.tv.launcherx"
    const val YOUTUBE_TV = "com.google.android.youtube.tv"
    const val YOUTUBE_MOBILE = "com.google.android.youtube"

    /** Apps reachable by sponsored remote buttons. Bounced back to Simple TV unless Simple TV opened them. */
    val YOUTUBE_PACKAGES: Set<String> = setOf(YOUTUBE_TV, YOUTUBE_MOBILE)

    val SPONSORED_APPS: Set<String> = setOf(
        "com.netflix.ninja",
        "com.amazon.amazonvideo.livingroom",
        "com.disney.disneyplus",
        YOUTUBE_TV,
    )

    /** Window packages the accessibility service subscribes to (keeps it idle otherwise). */
    val WATCHED_PACKAGES: Set<String> = SPONSORED_APPS + STOCK_LAUNCHER

    fun isActive(config: GuardConfig, now: Long): Boolean = config.enabled && now >= config.pausedUntil

    fun onKey(keyCode: Int, config: GuardConfig, now: Long): KeyAction = when {
        !isActive(config, now) -> KeyAction.PASS
        keyCode in config.listKeys -> KeyAction.CHANNEL_LIST
        keyCode in config.previousKeys -> KeyAction.PREVIOUS_CHANNEL
        keyCode in config.menuKeys -> KeyAction.PASS
        keyCode in PANEL_KEYS && keyCode !in config.extraBlockedKeys -> settingsKey(config)
        keyCode in GuardKeys.GO_HOME -> KeyAction.GO_HOME
        keyCode in GuardKeys.PROTECTED -> KeyAction.PASS
        keyCode in GuardKeys.DEFAULT_BLOCKED || keyCode in config.extraBlockedKeys -> KeyAction.SWALLOW
        else -> KeyAction.PASS
    }

    /**
     * Keys while the current channel plays in the YouTube app. Channel keys change channel without
     * passing through Simple TV's screen; BACK and MENU do nothing, so the viewer cannot wander into
     * YouTube's browse screens; OK, left/right and media keys still control the video.
     *
     * While the guard is paused the household is using the TV, often YouTube itself: the arrows, OK,
     * BACK, HOME and MENU are theirs, but CH+/CH− and the digits still change channel, since they mean
     * nothing to YouTube and the rocker is how the household gets back to their channels.
     */
    fun onKeyDuringExternal(keyCode: Int, config: GuardConfig, now: Long, digitsPending: Boolean): KeyAction {
        if (!config.enabled) return KeyAction.PASS
        if (!isActive(config, now)) return if (keyCode in PAUSED_CHANNEL_KEYS) KeyAction.ROUTE else KeyAction.PASS
        if (keyCode in config.listKeys) return KeyAction.CHANNEL_LIST
        if (keyCode in config.previousKeys) return KeyAction.PREVIOUS_CHANNEL
        if (keyCode in config.menuKeys) return KeyAction.SWALLOW
        return when (keyCode) {
            in GuardKeys.DIGIT_0..GuardKeys.DIGIT_9, in GuardKeys.NUMPAD_0..GuardKeys.NUMPAD_9,
            GuardKeys.CHANNEL_UP, GuardKeys.CHANNEL_DOWN, GuardKeys.PAGE_UP, GuardKeys.PAGE_DOWN,
            GuardKeys.DPAD_UP, GuardKeys.DPAD_DOWN,
            GuardKeys.INFO, GuardKeys.GUIDE, GuardKeys.HOME, GuardKeys.TV, GuardKeys.BACK -> KeyAction.ROUTE
            GuardKeys.DPAD_CENTER, GuardKeys.ENTER, GuardKeys.NUMPAD_ENTER ->
                if (digitsPending) KeyAction.ROUTE else KeyAction.PASS
            GuardKeys.MENU -> KeyAction.SWALLOW
            GuardKeys.SETTINGS, GuardKeys.NOTIFICATION ->
                if (keyCode in config.extraBlockedKeys) KeyAction.SWALLOW else settingsKey(config)
            else -> onKey(keyCode, config, now)
        }
    }

    /**
     * Over the YouTube app, MENU still does nothing on a short press, but a 4 s hold of it or of OK leaves Simple mode
     * with the PIN as on Telly's own screen (S6). Only while the guard is wanted, so only in Simple mode.
     */
    fun watchesMenuHold(keyCode: Int, config: GuardConfig, externalFront: Boolean, now: Long): Boolean =
        isActive(config, now) && externalFront && keyCode in HOLD_KEYS + config.menuKeys

    /** MENU, and OK, which every remote has (the Kogan's has no MENU; ADR-039). OK still reaches YouTube. */
    private val HOLD_KEYS: Set<Int> = setOf(GuardKeys.MENU, GuardKeys.DPAD_CENTER, GuardKeys.ENTER, GuardKeys.NUMPAD_ENTER)

    /** Over the YouTube hand-off these still change channel while the guard is paused. */
    private val PAUSED_CHANNEL_KEYS: Set<Int> =
        setOf(GuardKeys.CHANNEL_UP, GuardKeys.CHANNEL_DOWN) + (GuardKeys.DIGIT_0..GuardKeys.DIGIT_9) +
            (GuardKeys.NUMPAD_0..GuardKeys.NUMPAD_9)

    /** Buttons on which Google TV opens its quick-settings panel: Settings, and the remote's gear (Dashboard). */
    val PANEL_KEYS: Set<Int> = setOf(GuardKeys.SETTINGS, GuardKeys.NOTIFICATION)

    /** Google TV acts on Settings' release, so only a release after this long reaches it. */
    const val SETTINGS_HOLD_MS = 4_000L

    /** How long the panel opened by a Settings hold may stay up before the guard covers it again. */
    const val PANEL_MS = 2 * 60_000L

    /** Google TV's quick-settings panel (Inputs, picture, network), part of the stock home app. */
    private const val PANEL_PREFIX = "$STOCK_LAUNCHER.dashboard."

    /** Once a hold has opened the panel, Settings is Google TV's again for a while: it closes the panel, or opens it again. */
    private fun settingsKey(config: GuardConfig): KeyAction =
        if (config.panelOpen) KeyAction.PASS else KeyAction.SETTINGS_HOLD

    /**
     * Keys while the panel a Settings hold opened is in front, even over YouTube: they are the panel's
     * (arrows, OK, BACK to close it), except HOME and TV, which bring Telly back as everywhere.
     */
    fun onKeyOverPanel(keyCode: Int, config: GuardConfig, now: Long): KeyAction = when {
        !isActive(config, now) -> KeyAction.PASS
        keyCode in GuardKeys.GO_HOME -> KeyAction.GO_HOME
        else -> KeyAction.PASS
    }

    fun settingsReleasePasses(heldMs: Long, canceled: Boolean): Boolean = !canceled && heldMs >= SETTINGS_HOLD_MS

    fun onWindow(packageName: String?, config: GuardConfig, now: Long, className: String? = null): WindowAction = when {
        packageName == null || !isActive(config, now) -> WindowAction.NONE
        // While the panel may be up, a window of it stays, and so does a check that cannot tell which
        // window of the stock home is in front (no class, as after a wake); the home itself never does.
        packageName == STOCK_LAUNCHER && config.panelOpen && (className == null || className.startsWith(PANEL_PREFIX)) -> WindowAction.NONE
        packageName == STOCK_LAUNCHER -> WindowAction.GO_HOME
        packageName in SPONSORED_APPS && packageName !in config.allowedExternalPackages -> WindowAction.GO_HOME
        else -> WindowAction.NONE
    }

    /** Keys a caregiver may add to the block list: never protected keys, never the home keys, no duplicates. */
    fun sanitizeBlockedKeys(keys: List<Int>): List<Int> =
        keys.filter { it > 0 && it !in GuardKeys.PROTECTED && it !in GuardKeys.GO_HOME }.distinct().sorted()

    fun isBlockable(keyCode: Int): Boolean = sanitizeBlockedKeys(listOf(keyCode)).isNotEmpty()
}

/** Drops repeat triggers inside [windowMs] so one key press or window flicker launches Simple TV once. */
class Debouncer(private val windowMs: Long) {
    private var last: Long? = null

    @Synchronized
    fun tryAcquire(now: Long): Boolean {
        val prev = last
        if (prev != null && now - prev < windowMs) return false
        last = now
        return true
    }
}

/** Process-wide state shared between TvController (which opens YouTube) and the guard service. */
object GuardState : com.ielali.simpletv.tv.HandOffState {
    @Volatile
    override var allowedExternalPackages: Set<String> = emptySet()

    /** When Simple TV last opened the YouTube app; the account-picker helper only acts shortly after. */
    @Volatile
    override var externalLaunchedAt: Long = 0L
}
