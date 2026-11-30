package com.ielali.simpletv.tv

import com.ielali.simpletv.player.QueueKeys

/**
 * Which remote keys Telly's TV screen keeps. Everything else (volume, mute, power) must reach the
 * system untouched (A1). Pure, so the screen adapter and its tests agree.
 */
object ScreenKeys {
    /** Keys the screen always keeps: number keys, channel and arrow keys, OK, INFO, GUIDE, MENU, BACK. */
    val ALWAYS: Set<RemoteKey> = RemoteKey.DIGITS.toSet() + setOf(
        RemoteKey.CHANNEL_UP, RemoteKey.CHANNEL_DOWN,
        RemoteKey.UP, RemoteKey.DOWN,
        RemoteKey.PAGE_UP, RemoteKey.PAGE_DOWN,
        RemoteKey.OK,
        RemoteKey.INFO, RemoteKey.GUIDE,
        RemoteKey.MENU, RemoteKey.SETTINGS,
        RemoteKey.BACK,
    )

    /** A held arrow or channel key keeps moving through the channel list. */
    val LIST_REPEAT: Set<RemoteKey> = setOf(
        RemoteKey.UP, RemoteKey.DOWN, RemoteKey.LEFT, RemoteKey.RIGHT,
        RemoteKey.CHANNEL_UP, RemoteKey.CHANNEL_DOWN, RemoteKey.PAGE_UP, RemoteKey.PAGE_DOWN,
    )

    /**
     * Whether the screen keeps a key: [hasRole] for a button the caregiver gave a job, [listOpen] while
     * the channel list is up, [movesWithin] on a film, series or YouTube playlist channel playing here.
     * [key] is null for a button with no name in Telly.
     */
    fun handles(key: RemoteKey?, hasRole: Boolean, listOpen: Boolean, movesWithin: Boolean): Boolean =
        hasRole || key != null && (
            (listOpen && ChannelListNav.onKey(key, 0, 1, 1) != ChannelListNav.Step.Pass) ||
                (key in QueueKeys.KEYS && movesWithin) ||
                key in ALWAYS
            )
}
