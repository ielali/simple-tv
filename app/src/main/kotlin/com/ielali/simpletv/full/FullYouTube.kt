package com.ielali.simpletv.full

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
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
import com.ielali.simpletv.tv.YouTubeWatch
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
 * page reports ([YouTubeWatch], pure and tested), and a playlist's moves. Its own WebView too, rather
 * than Simple mode's surface: Simple mode's player is left exactly as it was (S8).
 */
class FullYouTubeSession(
    private val scope: CoroutineScope,
    player: PlaybackController,
    private val progress: () -> YouTubeProgress,
) {
    /** The YouTube channel full screen plays here, with its link; null when there is none. */
    val channel = MutableStateFlow<Channel?>(null)
    private val _commands = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** A playlist's moves for its page (`stvCmd`). */
    val commands: SharedFlow<String> = _commands
    private val watch = YouTubeWatch(player) { SystemClock.elapsedRealtime() }

    /** Where the video playing is, for LEFT on a playlist: run on from the page's last report. */
    val positionMs: Long get() = watch.positionMs

    /** Full screen's YouTube channel is now [ch]: a new one starts afresh, the same carries on. */
    fun show(ch: Channel) {
        if (channel.value?.id != ch.id) watch.start(ch.id, YouTubeEmbed.isPlaylist(ch.url))
        channel.value = ch
    }

    /** No YouTube channel full screen. */
    fun clear() {
        channel.value = null
        watch.start(null, false)
    }

    /** Where a playlist channel stopped, in Simple mode or here: both carry on from it (ADR-023). */
    fun start(ch: Channel): YouTubeEmbed.Resume? =
        runCatching { progress().get(ch.id) }.getOrNull()?.let { YouTubeEmbed.Resume(it.index, it.videoId, it.seconds) }

    /** A playlist's move (RIGHT, LEFT, OK and the media keys), carried out by its page. */
    fun move(action: QueueKeys.Action) {
        _commands.tryEmit(watch.move(action))
    }

    /** A page built for [channelId] (first, a retry, or back from under a dialog): it has its own deadline. */
    fun page(channelId: String) {
        watch.page(channelId)
    }

    /** What the page reports (on the WebView's thread). */
    fun report(channelId: String, r: YouTubeReports.Report) {
        scope.launch(Dispatchers.Main) {
            val spot = watch.report(r, channelId) ?: return@launch
            runCatching { progress().save(channelId, YouTubeProgress.Spot(spot.index, spot.videoId, spot.seconds, System.currentTimeMillis())) }
        }
    }

    companion object {
        private const val TAG = "FullYouTube"

        /**
         * Opens [ch] in the official YouTube app, and only there (A4): never a browser. False when
         * neither YouTube app is on this TV ([YouTubeReports.launch]).
         */
        fun openInApp(context: Context, ch: Channel): Boolean =
            YouTubeEmbed.parse(ch.url)?.let { openInApp(context, it) } ?: false

        /** Opens [target] in the official YouTube app only (A4), as for a channel: a film's trailer too. */
        fun openInApp(context: Context, target: YouTubeEmbed.Target): Boolean {
            val uri = Uri.parse(YouTubeEmbed.watchUrl(target))
            val launch = YouTubeReports.launch { pkg ->
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                } catch (_: ActivityNotFoundException) {
                    false
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Could not open YouTube", e)
                    false
                }
            }
            return launch is YouTubeReports.Launch.Opened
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
        if (target == null) LaunchedEffect(Unit) { session.report(ch.id, YouTubeReports.Report.of(-1, null, null, 0, YouTubeReports.STUCK)) }
        else YouTubePage(ch, target, session, modifier)
    }
}

@Composable
private fun YouTubePage(ch: Channel, target: YouTubeEmbed.Target, session: FullYouTubeSession, modifier: Modifier) {
    val html = remember { YouTubeEmbed.watchHtml(target, session.start(ch)) }
    // Each page built has its own deadline for the picture, whatever full screen said before (A2).
    LaunchedEffect(Unit) { session.page(ch.id) }
    YouTubeWebPage(
        html, modifier,
        commands = session.commands.takeIf { target is YouTubeEmbed.Target.Playlist },
        report = { r -> session.report(ch.id, r) },
    )
}

/**
 * A page of YouTube's official player (YouTubeEmbed), for full screen's channel and a film's trailer.
 * What it reports comes to [report] on the WebView's thread; [commands] are a playlist's moves. Gone
 * from the screen, the page is destroyed and its sound stops.
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
internal fun YouTubeWebPage(
    html: String,
    modifier: Modifier,
    commands: SharedFlow<String>? = null,
    report: (YouTubeReports.Report) -> Unit,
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

private class Bridge(private val sink: (YouTubeReports.Report) -> Unit) {
    @android.webkit.JavascriptInterface
    fun report(index: Int, videoId: String?, title: String?, seconds: Int, state: Int) {
        sink(YouTubeReports.Report.of(index, videoId, title, seconds, state))
    }
}
