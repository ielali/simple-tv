package com.ielali.simpletv.tv

import com.ielali.simpletv.guard.ButtonRoles
import com.ielali.simpletv.player.QueueKeys

/**
 * Which remote keys Telly's TV screen keeps, and what the first press of a kept key does. Everything
 * else (volume, mute, power) must reach the system untouched (A1). Pure, so the screen adapter only
 * performs the answer and the tests check the order of the decisions.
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

    /** What the first press of a kept key does on the TV screen, in the order the screen decides it. */
    sealed interface KeyDown {
        /** A caregiver's list button: open or close the channel list (and hide the settings card). */
        data object ToggleList : KeyDown
        /** A caregiver's previous-channel button (and hide the settings card). */
        data object PreviousChannel : KeyDown
        /** MENU or SETTINGS over the list: close it and show the settings card. */
        data object ListToSettings : KeyDown
        /** Any other key while the list is open: TvController.onListKey decides. */
        data object ListKey : KeyDown
        /** BACK or MENU on the settings card closes it. */
        data object CloseSettings : KeyDown
        /** Any other key on the settings card is consumed and does nothing. */
        data object Swallow : KeyDown
        /** Moving within a film or series channel playing here. */
        data class Film(val action: QueueKeys.Action) : KeyDown
        /** Moving within a YouTube playlist channel playing here. */
        data class Playlist(val action: QueueKeys.Action) : KeyDown
        /** MENU or SETTINGS: show the settings card. */
        data object OpenSettings : KeyDown
        /** Channel control: TvController.onRemoteKey decides (false for a key with no name). */
        data object Remote : KeyDown
    }

    /**
     * The first press of a key [handles] kept. [role] is the caregiver's job for the button, read again
     * now; [filmChannel] and [playlistChannel] are a film/series or YouTube playlist channel playing on
     * this screen; the positions are read only when a film or playlist key needs them.
     */
    fun onKeyDown(
        key: RemoteKey?,
        role: ButtonRoles.Role?,
        listOpen: Boolean,
        settingsVisible: Boolean,
        digitsPending: Boolean,
        filmChannel: Boolean,
        playlistChannel: Boolean,
        filmPositionMs: () -> Long,
        playlistPositionMs: () -> Long,
    ): KeyDown {
        when (role) {
            ButtonRoles.Role.CHANNEL_LIST -> return KeyDown.ToggleList
            ButtonRoles.Role.PREVIOUS_CHANNEL -> return KeyDown.PreviousChannel
            ButtonRoles.Role.MENU -> return onKeyDown(
                RemoteKey.MENU, null, listOpen, settingsVisible, digitsPending, filmChannel, playlistChannel,
                filmPositionMs, playlistPositionMs,
            )
            null -> Unit
        }
        if (listOpen) {
            return if (key == RemoteKey.MENU || key == RemoteKey.SETTINGS) KeyDown.ListToSettings else KeyDown.ListKey
        }
        if (settingsVisible) {
            return if (key == RemoteKey.BACK || key == RemoteKey.MENU) KeyDown.CloseSettings else KeyDown.Swallow
        }
        if (key != null && filmChannel && !digitsPending) {
            QueueKeys.action(key, filmPositionMs())?.let { return KeyDown.Film(it) }
        }
        if (key != null && playlistChannel && !digitsPending) {
            QueueKeys.action(key, playlistPositionMs())?.let { return KeyDown.Playlist(it) }
        }
        return if (key == RemoteKey.MENU || key == RemoteKey.SETTINGS) KeyDown.OpenSettings else KeyDown.Remote
    }

    /** The key a button is, once its job is counted: a caregiver's Menu button is MENU (ADR-039). */
    fun named(key: RemoteKey?, role: ButtonRoles.Role?): RemoteKey? = if (role == ButtonRoles.Role.MENU) RemoteKey.MENU else key

    /** A held key, after its first press: whether it moves through the open channel list. */
    fun repeatsInList(key: RemoteKey?, listOpen: Boolean): Boolean = key != null && listOpen && key in LIST_REPEAT
}
