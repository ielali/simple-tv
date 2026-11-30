package com.ielali.simpletv.tv

import android.view.KeyEvent

/**
 * The one place Android's key codes become Telly's own key names (ADR-035). MainActivity and the home
 * guard call it for every key before shared code sees it.
 *
 * Codes that act alike everywhere share a name: the numpad's digits are the digits, and ENTER and
 * NUMPAD_ENTER are OK. Codes no shared logic reacts to map to null, so volume, mute and power reach the
 * system untouched (A1); a button the caregiver gave a job is still recognised by its code
 * (TvController.roleOf). RemoteKeysEquivalenceTest checks every code from 0 to 320 against the old
 * code-based logic.
 */
object RemoteKeys {
    fun of(keyCode: Int): RemoteKey? = when (keyCode) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> RemoteKey.digit(keyCode - KeyEvent.KEYCODE_0)
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> RemoteKey.digit(keyCode - KeyEvent.KEYCODE_NUMPAD_0)
        KeyEvent.KEYCODE_DPAD_UP -> RemoteKey.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> RemoteKey.DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> RemoteKey.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> RemoteKey.RIGHT
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> RemoteKey.OK
        KeyEvent.KEYCODE_BACK -> RemoteKey.BACK
        KeyEvent.KEYCODE_ESCAPE -> RemoteKey.ESCAPE
        KeyEvent.KEYCODE_MENU -> RemoteKey.MENU
        KeyEvent.KEYCODE_SETTINGS -> RemoteKey.SETTINGS
        KeyEvent.KEYCODE_INFO -> RemoteKey.INFO
        KeyEvent.KEYCODE_GUIDE -> RemoteKey.GUIDE
        KeyEvent.KEYCODE_HOME -> RemoteKey.HOME
        KeyEvent.KEYCODE_TV -> RemoteKey.TV
        KeyEvent.KEYCODE_CHANNEL_UP -> RemoteKey.CHANNEL_UP
        KeyEvent.KEYCODE_CHANNEL_DOWN -> RemoteKey.CHANNEL_DOWN
        KeyEvent.KEYCODE_PAGE_UP -> RemoteKey.PAGE_UP
        KeyEvent.KEYCODE_PAGE_DOWN -> RemoteKey.PAGE_DOWN
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> RemoteKey.PLAY_PAUSE
        KeyEvent.KEYCODE_MEDIA_PLAY -> RemoteKey.PLAY
        KeyEvent.KEYCODE_MEDIA_PAUSE -> RemoteKey.PAUSE
        KeyEvent.KEYCODE_MEDIA_NEXT -> RemoteKey.NEXT
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> RemoteKey.PREVIOUS
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> RemoteKey.FAST_FORWARD
        KeyEvent.KEYCODE_MEDIA_REWIND -> RemoteKey.REWIND
        else -> null
    }
}
