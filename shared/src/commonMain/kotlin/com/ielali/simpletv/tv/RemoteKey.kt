package com.ielali.simpletv.tv

/**
 * A remote button, by what it is on the remote (ADR-035). Each platform turns its own key events into
 * these once, where they arrive (Android: `RemoteKeys` in the app), so the shared logic never sees a
 * platform key code. Buttons no shared logic reacts to (volume, mute, power...) have no entry and
 * reach the system untouched (A1).
 *
 * Buttons the caregiver gives a job (the channel list, previous channel) are stored as the platform's
 * own codes in settings.json, so that role check takes the code itself (`TvController.roleOf`).
 */
enum class RemoteKey {
    DIGIT_0, DIGIT_1, DIGIT_2, DIGIT_3, DIGIT_4, DIGIT_5, DIGIT_6, DIGIT_7, DIGIT_8, DIGIT_9,
    UP, DOWN, LEFT, RIGHT,
    /** OK, the centre of the D-pad; a keyboard's Enter does the same. */
    OK,
    BACK,
    /** A keyboard's Esc: closes the channel list like BACK, and does nothing else. */
    ESCAPE,
    MENU,
    /** A separate Settings button, on remotes that have one. */
    SETTINGS,
    INFO,
    GUIDE,
    HOME,
    /** The TV or Live TV button. */
    TV,
    CHANNEL_UP, CHANNEL_DOWN,
    PAGE_UP, PAGE_DOWN,
    PLAY_PAUSE, PLAY, PAUSE,
    NEXT, PREVIOUS,
    FAST_FORWARD, REWIND,
    ;

    /** 0–9 for a number key, else null. */
    val digit: Int? get() = DIGITS.indexOf(this).takeIf { it >= 0 }

    companion object {
        val DIGITS: List<RemoteKey> = listOf(
            DIGIT_0, DIGIT_1, DIGIT_2, DIGIT_3, DIGIT_4, DIGIT_5, DIGIT_6, DIGIT_7, DIGIT_8, DIGIT_9,
        )

        /** The number key for [n], 0–9. */
        fun digit(n: Int): RemoteKey = DIGITS[n]
    }
}
