package com.ielali.simpletv.guard

/**
 * Jobs a caregiver can give a remote button from the key log on the config page (ADR-022): open the
 * channel list, go back to the previous channel, or be MENU (ADR-039) on remotes without one. Pure, so the guard, the screen and the settings
 * sanitiser agree on which buttons may take a job.
 *
 * Buttons are platform key codes here, as settings.json has always stored them (S8): Android's
 * `KeyEvent` codes, listed in [SavedKeyCodes]. Shared logic otherwise sees `RemoteKey`s; only the
 * role check and the sanitiser read codes (ADR-035).
 */
object ButtonRoles {
    enum class Role {
        CHANNEL_LIST, PREVIOUS_CHANNEL,

        /** Acts as MENU in both modes: the settings card in Simple mode, a hold for the PIN; options in Full. */
        MENU,
    }

    /**
     * Out of the box the blue "Live TV" button opens the channel list. Remotes send it as TV, GUIDE or
     * (the Kogan remote) FEATURED_APP_1, so all three do the same.
     */
    val DEFAULT_LIST: List<Int> = listOf(SavedKeyCodes.TV, SavedKeyCodes.GUIDE, SavedKeyCodes.FEATURED_APP_1)

    /** Buttons with a fixed job (digits, arrows, OK, BACK, volume, power, Home, Menu...) never take another. */
    fun assignable(keyCode: Int): Boolean =
        keyCode == SavedKeyCodes.TV || keyCode == SavedKeyCodes.GUIDE || keyCode == SavedKeyCodes.INFO ||
            isBlockable(keyCode)

    data class Assignment(val list: List<Int>, val previous: List<Int>, val blocked: List<Int>, val menu: List<Int> = emptyList())

    /**
     * One job per button: the channel list wins over previous channel, previous channel over Menu, and a
     * button with a job is not blocked.
     */
    fun sanitize(list: List<Int>, previous: List<Int>, blocked: List<Int>, menu: List<Int> = emptyList()): Assignment {
        val l = list.filter(::assignable).distinct().take(MAX_PER_ROLE)
        val p = previous.filter { assignable(it) && it !in l }.distinct().take(MAX_PER_ROLE)
        val m = menu.filter { assignable(it) && it !in l && it !in p }.distinct().take(MAX_PER_ROLE)
        val b = sanitizeBlockedKeys(blocked).filter { it !in l && it !in p && it !in m }
        return Assignment(l.sorted(), p.sorted(), b, m.sorted())
    }

    fun roleOf(keyCode: Int, list: Collection<Int>, previous: Collection<Int>, menu: Collection<Int> = emptyList()): Role? =
        when (keyCode) {
            in list -> Role.CHANNEL_LIST
            in previous -> Role.PREVIOUS_CHANNEL
            in menu -> Role.MENU
            else -> null
        }

    /**
     * Keys a caregiver may add to the guard's block list: never protected keys, never the home keys, no
     * duplicates. The same rule as the guard's `HomeGuardPolicy.sanitizeBlockedKeys` (a test in the app
     * keeps them equal).
     */
    fun sanitizeBlockedKeys(keys: List<Int>): List<Int> =
        keys.filter { it > 0 && it !in SavedKeyCodes.PROTECTED && it !in SavedKeyCodes.GO_HOME }.distinct().sorted()

    fun isBlockable(keyCode: Int): Boolean = sanitizeBlockedKeys(listOf(keyCode)).isNotEmpty()

    private const val MAX_PER_ROLE = 4
}

/**
 * The Android key codes settings.json speaks in (listButtons, previousButtons, menuButtons, guardBlockedKeys), as
 * the rules above need them. Values are `android.view.KeyEvent`'s; the app's `GuardKeys` has the same
 * ones for the guard, and a test in the app keeps the two equal.
 */
object SavedKeyCodes {
    const val HOME = 3
    const val BACK = 4
    const val DIGIT_0 = 7
    const val DIGIT_9 = 16
    const val DPAD_UP = 19
    const val DPAD_DOWN = 20
    const val DPAD_LEFT = 21
    const val DPAD_RIGHT = 22
    const val DPAD_CENTER = 23
    const val VOLUME_UP = 24
    const val VOLUME_DOWN = 25
    const val POWER = 26
    const val ENTER = 66
    const val MENU = 82
    const val MEDIA_PLAY_PAUSE = 85
    const val MEDIA_STOP = 86
    const val MEDIA_NEXT = 87
    const val MEDIA_PREVIOUS = 88
    const val MEDIA_REWIND = 89
    const val MEDIA_FAST_FORWARD = 90
    const val MUTE = 91
    const val PAGE_UP = 92
    const val PAGE_DOWN = 93
    const val ESCAPE = 111
    const val MEDIA_PLAY = 126
    const val MEDIA_PAUSE = 127
    const val NUMPAD_0 = 144
    const val NUMPAD_9 = 153
    const val NUMPAD_ENTER = 160
    const val VOLUME_MUTE = 164
    const val INFO = 165
    const val CHANNEL_UP = 166
    const val CHANNEL_DOWN = 167
    const val TV = 170
    const val GUIDE = 172
    const val SETTINGS = 176
    const val TV_POWER = 177
    const val SLEEP = 223
    const val WAKEUP = 224
    const val FEATURED_APP_1 = 297

    /** Buttons that bring Telly back; never blocked. */
    val GO_HOME: Set<Int> = setOf(HOME, TV)

    /** Keys Telly, the YouTube app or the system need: never blocked, never given a job. */
    val PROTECTED: Set<Int> = setOf(
        BACK, DPAD_UP, DPAD_DOWN, DPAD_LEFT, DPAD_RIGHT, DPAD_CENTER, ENTER, NUMPAD_ENTER, ESCAPE,
        VOLUME_UP, VOLUME_DOWN, VOLUME_MUTE, MUTE, POWER, TV_POWER, SLEEP, WAKEUP,
        MENU, SETTINGS, INFO, GUIDE, CHANNEL_UP, CHANNEL_DOWN, PAGE_UP, PAGE_DOWN,
        MEDIA_PLAY_PAUSE, MEDIA_STOP, MEDIA_NEXT, MEDIA_PREVIOUS, MEDIA_REWIND, MEDIA_FAST_FORWARD,
        MEDIA_PLAY, MEDIA_PAUSE,
    ) + (DIGIT_0..DIGIT_9) + (NUMPAD_0..NUMPAD_9)
}
