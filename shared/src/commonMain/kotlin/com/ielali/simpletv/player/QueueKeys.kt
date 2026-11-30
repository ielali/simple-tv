package com.ielali.simpletv.player

import com.ielali.simpletv.tv.RemoteKey

/**
 * Remote keys on a film or series channel (ADR-019). Up/down and the channel rocker still change
 * channel; these only add moving within the channel. Pure so the mapping is unit tested.
 *
 * Right: next film or episode. Left: back to the start of this one, or to the previous one when it
 * has only just started. OK: pause and carry on. Media keys, on remotes that have them, do the same.
 */
object QueueKeys {
    enum class Action { NEXT, RESTART, PREVIOUS, TOGGLE_PAUSE, PLAY, PAUSE, FORWARD, BACK }

    /** Within this much of the start, Left goes to the previous item instead of restarting. */
    const val RESTART_WINDOW_MS = 10_000L
    const val JUMP_MS = 30_000L

    val KEYS: Set<RemoteKey> = setOf(
        RemoteKey.LEFT, RemoteKey.RIGHT, RemoteKey.OK,
        RemoteKey.PLAY_PAUSE, RemoteKey.PLAY, RemoteKey.PAUSE,
        RemoteKey.NEXT, RemoteKey.PREVIOUS, RemoteKey.FAST_FORWARD, RemoteKey.REWIND,
    )

    fun action(key: RemoteKey, positionMs: Long): Action? = when (key) {
        RemoteKey.RIGHT, RemoteKey.NEXT -> Action.NEXT
        RemoteKey.LEFT, RemoteKey.PREVIOUS -> if (positionMs > RESTART_WINDOW_MS) Action.RESTART else Action.PREVIOUS
        RemoteKey.OK, RemoteKey.PLAY_PAUSE -> Action.TOGGLE_PAUSE
        RemoteKey.PLAY -> Action.PLAY
        RemoteKey.PAUSE -> Action.PAUSE
        RemoteKey.FAST_FORWARD -> Action.FORWARD
        RemoteKey.REWIND -> Action.BACK
        else -> null
    }

    /** Same actions from the config page's buttons. */
    fun fromName(name: String): Action? = when (name.lowercase()) {
        "next" -> Action.NEXT
        "restart" -> Action.RESTART
        "previous" -> Action.PREVIOUS
        "pause" -> Action.PAUSE
        "resume", "play" -> Action.PLAY
        else -> null
    }
}
