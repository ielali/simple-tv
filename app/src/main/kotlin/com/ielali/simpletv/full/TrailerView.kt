package com.ielali.simpletv.full

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.ielali.simpletv.R
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.full.theme.TellyDimens
import com.ielali.simpletv.full.theme.TellyType
import com.ielali.simpletv.tv.Trailer
import com.ielali.simpletv.tv.TrailerStage
import com.ielali.simpletv.youtube.YouTubeEmbed

/**
 * The trailer's pages, as TrailerController counts them: [shown] when one is built (its token), [gone]
 * when it is let go, and what it reports, on the WebView's thread, with its token.
 */
class TrailerPages(val shown: () -> Int, val gone: (Int) -> Unit, val report: (token: Int, state: Int) -> Unit)

/**
 * A film's trailer full screen (M7b slice 5): YouTube's official player edge to edge, with nothing
 * drawn over it (YouTube's rules, ADR-036). Refused, it gives way to a sentence and Watch on YouTube
 * (ADR-031). [show]: Telly is on screen and nothing covers it (PlayerCover); otherwise the player is
 * let go and its sound stops, and the page built when it shows again waits for its own picture (A2).
 */
@Composable
fun TrailerView(t: Trailer, show: Boolean, pages: TrailerPages, watch: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (t.stage == TrailerStage.REFUSED) {
            Refused(t, watch)
        } else if (show) {
            key(t.videoId, t.attempt) {
                val html = remember { YouTubeEmbed.watchHtml(YouTubeEmbed.Target.Video(t.videoId)) }
                // This page's token: its reports name it, so an earlier page's are not heard.
                val token = remember { mutableIntStateOf(0) }
                DisposableEffect(Unit) {
                    token.intValue = pages.shown()
                    onDispose { pages.gone(token.intValue) }
                }
                YouTubeWebPage(html, Modifier.fillMaxSize(), report = { r -> pages.report(token.intValue, r.state) })
            }
        }
    }
}

/** YouTube will not play the trailer here: why, Watch on YouTube, and BACK to the film's details. */
@Composable
private fun Refused(t: Trailer, watch: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(TellyColors.Ground).padding(horizontal = TellyDimens.SafeSideH, vertical = TellyDimens.SafeSideV),
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                t.film.name, color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Clock()
        }
        Spacer(Modifier.weight(1f))
        Column(Modifier.widthIn(max = 760.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                stringResource(if (t.noApp) R.string.player_no_app else R.string.trailer_refused),
                color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.Bold,
            )
            Text(
                stringResource(if (t.noApp) R.string.trailer_no_app_body else R.string.trailer_refused_body),
                color = Color(0xFFD9DFEB), fontSize = TellyType.Body, lineHeight = 28.sp,
            )
            if (!t.noApp) {
                val label = stringResource(R.string.trailer_watch_on_youtube)
                TellySurface(
                    focused = true,
                    modifier = Modifier.padding(top = 12.dp).heightIn(min = 48.dp)
                        .semantics { role = Role.Button; onClick(label) { watch(); true } },
                ) { ink ->
                    Text(label, color = ink, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 24.dp))
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            if (!t.noApp) KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.trailer_watch_on_youtube))
            KeyHint(stringResource(R.string.hint_back), stringResource(R.string.trailer_back))
        }
    }
}
