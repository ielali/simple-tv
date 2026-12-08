package com.ielali.simpletv.full

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.data.YouTubeProgress
import com.ielali.simpletv.player.QueueKeys
import com.ielali.simpletv.tv.PlaybackController
import com.ielali.simpletv.youtube.YouTubeEmbed
import com.ielali.simpletv.youtube.YouTubeReports
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

/**
 * Full mode's own YouTube session (M7b slice 4), apart from Simple mode's channel and from Home's
 * tile: the YouTube channel full screen ([channel], set by the screen's player collector), what its
 * page reports, and a playlist's moves. Reports reach [player] as the engine's would.
 */
class FullYouTubeSession(
    private val scope: CoroutineScope,
    private val player: PlaybackController,
    private val progress: () -> YouTubeProgress,
) {
    /** The YouTube channel full screen plays here, with its link; null when there is none. */
    val channel = MutableStateFlow<Channel?>(null)
    private val _commands = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** A playlist's moves for its page (`stvCmd`). */
    val commands: SharedFlow<String> = _commands
    /** Where the video playing is, for LEFT on a playlist: its start, or the video before (QueueKeys). */
    @Volatile var positionMs = 0L
        private set
    private var paused = false
    private var title: String? = null

    /** Where a playlist channel stopped, in Simple mode or here: both carry on from it (ADR-023). */
    fun start(ch: Channel): YouTubeEmbed.Resume? =
        runCatching { progress().get(ch.id) }.getOrNull()?.let { YouTubeEmbed.Resume(it.index, it.videoId, it.seconds) }

    /** A playlist's move (RIGHT, LEFT, OK and the media keys), carried out by its page. */
    fun move(action: QueueKeys.Action) {
        val cmd = YouTubeReports.command(action, paused)
        if (cmd == "pause") paused = true else if (cmd == "play" || cmd == "next" || cmd == "prev" || cmd == "restart") paused = false
        channel.value?.let { player.queueState(it.id, title, paused) }
        _commands.tryEmit(cmd)
    }

    /** A new channel full screen: nothing of the last one's video carries over. */
    fun reset() {
        positionMs = 0L; paused = false; title = null
    }

    /** What the page reports (on the WebView's thread). */
    fun report(channelId: String, index: Int, videoId: String, title: String, seconds: Int, state: Int) {
        scope.launch(Dispatchers.Main) {
            val ch = channel.value ?: return@launch
            if (ch.id != channelId) return@launch
            positionMs = seconds * 1000L
            YouTubeReports.playback(state)?.let { player.onStream(channelId, it) }
            YouTubeReports.paused(state)?.let { paused = it }
            if (title.isNotBlank()) this@FullYouTubeSession.title = title
            if (YouTubeEmbed.isPlaylist(ch.url)) {
                player.queueState(channelId, this@FullYouTubeSession.title, paused)
                if (videoId.isNotBlank() && index >= 0) {
                    runCatching { progress().save(channelId, YouTubeProgress.Spot(index, videoId, seconds, System.currentTimeMillis())) }
                }
            }
        }
    }

    companion object {
        private const val TAG = "FullYouTube"

        /**
         * Opens [ch] in the official YouTube app, and only there (A4): never a browser. False when
         * neither YouTube app is on this TV.
         */
        fun openInApp(context: Context, ch: Channel): Boolean {
            val target = YouTubeEmbed.parse(ch.url) ?: return false
            return openInApp(context, target)
        }

        /** Opens [target] in the official YouTube app only (A4); false when neither app is on this TV. */
        fun openInApp(context: Context, target: YouTubeEmbed.Target): Boolean {
            val uri = Uri.parse(YouTubeEmbed.watchUrl(target))
            for (pkg in YouTubeReports.APPS) {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    return true
                } catch (_: ActivityNotFoundException) {
                    // the next one
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Could not open YouTube", e)
                }
            }
            return false
        }
    }
}

/**
 * YouTube's own player for [ch] (YouTubeEmbed.watchHtml), loaded anew for each [attempt]. Nothing is
 * drawn over it (YouTube's rules): the full-screen banner and panels make room beside it. Gone from
 * the screen, its page is destroyed and its sound stops.
 */
@Composable
fun FullYouTubeView(ch: Channel, attempt: Int, session: FullYouTubeSession, modifier: Modifier = Modifier) {
    key(ch.id, ch.url, attempt) {
        val target = remember { YouTubeEmbed.parse(ch.url) }
        // A link that is not YouTube's: No signal, as for any channel that cannot play (A2).
        if (target == null) LaunchedEffect(Unit) { session.report(ch.id, -1, "", "", 0, YouTubeReports.STUCK) }
        else YouTubePage(ch, target, session, modifier)
    }
}

@Composable
private fun YouTubePage(ch: Channel, target: YouTubeEmbed.Target, session: FullYouTubeSession, modifier: Modifier) {
    val html = remember { YouTubeEmbed.watchHtml(target, session.start(ch)) }
    YouTubeWebPage(
        html, modifier,
        commands = if (target is YouTubeEmbed.Target.Playlist) session.commands else null,
        report = { index, videoId, title, seconds, state -> session.report(ch.id, index, videoId, title, seconds, state) },
    )
}

/**
 * YouTube's official player page [html] in a WebView that never takes focus; what it reports goes to
 * [report] (on the WebView's thread), and [commands] reach a playlist's page. Gone from the screen,
 * the page is destroyed and its sound stops.
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
internal fun YouTubeWebPage(
    html: String,
    modifier: Modifier,
    commands: SharedFlow<String>? = null,
    report: (index: Int, videoId: String, title: String, seconds: Int, state: Int) -> Unit,
) {
    var web by remember { mutableStateOf<WebView?>(null) }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.domStorageEnabled = true
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                setBackgroundColor(android.graphics.Color.BLACK)
                // The remote stays with Telly: the page never takes focus.
                isFocusable = false
                isFocusableInTouchMode = false
                webViewClient = WebViewClient()
                keepScreenOn = true
                // The page reports what plays; the bridge only receives, it exposes nothing.
                addJavascriptInterface(Bridge(report), "SimpleTv")
                loadDataWithBaseURL(YouTubeEmbed.ORIGIN, html, "text/html", "utf-8", null)
                web = this
            }
        },
        onRelease = { it.stopLoading(); it.loadUrl("about:blank"); it.destroy() },
    )
    if (commands != null) {
        LaunchedEffect(web) {
            val w = web ?: return@LaunchedEffect
            commands.collect { c -> w.evaluateJavascript("stvCmd('$c')", null) }
        }
    }
}

private class Bridge(private val sink: (Int, String, String, Int, Int) -> Unit) {
    @android.webkit.JavascriptInterface
    fun report(index: Int, videoId: String?, title: String?, seconds: Int, state: Int) {
        sink(index, videoId.orEmpty(), title.orEmpty(), seconds, state)
    }
}
