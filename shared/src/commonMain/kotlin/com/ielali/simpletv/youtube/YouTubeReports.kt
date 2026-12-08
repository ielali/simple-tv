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
    /** The page's word for "the player is ready" (its onReady), before any picture. */
    const val READY = -3

    /** One report from the page's `SimpleTv.report(index, videoId, title, seconds, state)`. */
    data class Report(val index: Int, val videoId: String, val title: String, val seconds: Int, val state: Int) {
        companion object {
            /** As the bridge hands it over: missing words are empty, a negative time is the start. */
            fun of(index: Int, videoId: String?, title: String?, seconds: Int, state: Int) =
                Report(index, videoId.orEmpty(), title.orEmpty(), seconds.coerceAtLeast(0), state)
        }
    }

    /** What handing a channel to the YouTube app came to: opened in one of [APPS], or none is here. */
    sealed interface Launch {
        data class Opened(val app: String) : Launch
        data object Missing : Launch
    }

    /**
     * Hands a channel to the first official YouTube app that [open] manages to start. With none on
     * the TV it is [Launch.Missing], and the TV says so: never a browser (A4).
     */
    fun launch(open: (String) -> Boolean): Launch =
        APPS.firstOrNull(open)?.let { Launch.Opened(it) } ?: Launch.Missing

    /** The official YouTube apps, the only ones a channel is handed to (A4): never a browser. */
    val APPS = listOf("com.google.android.youtube.tv", "com.google.android.youtube")

    /**
     * The engine's word for a report, as full screen hears it: the picture, or a failure. Buffering
     * comes before the first picture too, so it says nothing; nor do pauses and the rest. Ready is
     * the engine's tuning: the wait for the picture counts from it.
     */
    fun playback(state: Int): PlaybackState? = when (state) {
        PLAYING -> PlaybackState.PLAYING
        STUCK -> PlaybackState.ERROR
        READY -> PlaybackState.TUNING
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
