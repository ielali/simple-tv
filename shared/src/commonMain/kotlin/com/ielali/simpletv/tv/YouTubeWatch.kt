package com.ielali.simpletv.tv

import com.ielali.simpletv.player.QueueKeys
import com.ielali.simpletv.youtube.YouTubeReports
import com.ielali.simpletv.youtube.YouTubeReports.Report

/**
 * What Full mode's YouTube page tells the TV, heard for the channel full screen (M7b slice 4): its
 * reports reach [player] as the engine's would, a playlist's video and pause show on the banner, and
 * the remote's moves become the page's commands. [now] is the clock in milliseconds.
 *
 * Where the video is ([positionMs]) runs on from the last report while it plays, so LEFT restarts a
 * video that has played past [QueueKeys.RESTART_WINDOW_MS] even when the page last spoke before that.
 */
class YouTubeWatch(private val player: PlaybackController, private val now: () -> Long) {
    /** The channel full screen plays (its Channel id: a lineup id or a catalog key), or null. */
    var channelId: String? = null
        private set
    private var playlist = false
    private var paused = false
    private var playing = false
    private var title: String? = null
    private var seconds = 0
    private var at = 0L

    /** A new channel full screen: nothing of the last one's video carries over. */
    fun start(id: String?, playlist: Boolean) {
        channelId = id; this.playlist = playlist
        paused = false; playing = false; title = null; seconds = 0; at = now()
    }

    /** Where the video playing is, in milliseconds: the last report, and the time played since. */
    val positionMs: Long
        get() = seconds * 1000L + if (playing) (now() - at).coerceAtLeast(0L) else 0L

    /** A new page for the channel (built again): it must show its picture in time (A2). */
    fun page(id: String) {
        if (id == channelId) player.newPage(id)
    }

    /**
     * A report from the page of [channelId]'s player. For a playlist, the spot to resume from
     * (ADR-023) when the report names one, else null.
     */
    fun report(r: Report, channelId: String? = this.channelId): Report? {
        val id = this.channelId ?: return null
        if (channelId != id) return null
        seconds = r.seconds; at = now()
        when (r.state) {
            YouTubeReports.PLAYING -> playing = true
            YouTubeReports.PAUSED, YouTubeReports.ENDED, YouTubeReports.BUFFERING, YouTubeReports.STUCK -> playing = false
        }
        YouTubeReports.playback(r.state)?.let { player.onStream(id, it) }
        YouTubeReports.paused(r.state)?.let { paused = it }
        if (r.title.isNotBlank()) title = r.title
        if (!playlist) return null
        player.queueState(id, title, paused)
        return r.takeIf { it.videoId.isNotBlank() && it.index >= 0 }
    }

    /** A playlist's move (RIGHT, LEFT, OK and the media keys), as the page's `stvCmd` takes it. */
    fun move(action: QueueKeys.Action): String {
        val cmd = YouTubeReports.command(action, paused)
        when (cmd) {
            "pause" -> { paused = true; seconds = (positionMs / 1000L).toInt(); at = now(); playing = false }
            "play" -> paused = false
            "next", "prev", "restart" -> { paused = false; seconds = 0; at = now() }
        }
        channelId?.let { player.queueState(it, title, paused) }
        return cmd
    }
}
