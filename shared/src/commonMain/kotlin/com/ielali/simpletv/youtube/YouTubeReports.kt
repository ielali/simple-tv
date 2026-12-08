package com.ielali.simpletv.youtube

import com.ielali.simpletv.player.PlaybackState
import com.ielali.simpletv.player.QueueKeys

/**
 * What Full mode's YouTube page tells the TV, and what the TV tells it (M7b slice 4). The page is
 * YouTube's official IFrame player ([YouTubeEmbed.watchHtml], [YouTubeEmbed.playlistHtml]); it reports
 * the player's state through the `SimpleTv` bridge, and a playlist takes the remote's moves as
 * commands (`stvCmd`). Simple mode keeps its own mapping in its view model.
 */
object YouTubeReports {
    /** The IFrame player's states, and the page's own word for "cannot play here". */
    const val ENDED = 0
    const val PLAYING = 1
    const val PAUSED = 2
    const val BUFFERING = 3
    const val STUCK = -2

    /** The official YouTube apps, the only ones a channel is handed to (A4): never a browser. */
    val APPS = listOf("com.google.android.youtube.tv", "com.google.android.youtube")

    /**
     * The engine's word for a report, as full screen hears it: the picture, or a failure. Buffering
     * comes before the first picture too, so it says nothing; nor do pauses and the rest.
     */
    fun playback(state: Int): PlaybackState? = when (state) {
        PLAYING -> PlaybackState.PLAYING
        STUCK -> PlaybackState.ERROR
        else -> null
    }

    /** Whether the report says the video is paused (true), playing (false), or neither (null). */
    fun paused(state: Int): Boolean? = when (state) {
        PAUSED -> true
        PLAYING -> false
        else -> null
    }

    /** A playlist's move (ADR-023), as the page's `stvCmd` takes it. */
    fun command(action: QueueKeys.Action, paused: Boolean): String = when (action) {
        QueueKeys.Action.NEXT -> "next"
        QueueKeys.Action.PREVIOUS -> "prev"
        QueueKeys.Action.RESTART -> "restart"
        QueueKeys.Action.TOGGLE_PAUSE -> if (paused) "play" else "pause"
        QueueKeys.Action.PAUSE -> "pause"
        QueueKeys.Action.PLAY -> "play"
        QueueKeys.Action.FORWARD -> "fwd"
        QueueKeys.Action.BACK -> "back"
    }
}
