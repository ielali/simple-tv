package com.ielali.simpletv.full

import android.view.ViewGroup
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.ielali.simpletv.tv.styleSubtitles

/**
 * The player's picture for Full mode: no controls, letterboxed on black. [subtitles]: full screen
 * shows them, at Simple mode's sofa size (ADR-017); Live TV's small window never does.
 */
@UnstableApi
@Composable
fun WindowVideo(player: Player, subtitles: Boolean = false) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            PlayerView(ctx).apply {
                this.player = player
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setShutterBackgroundColor(android.graphics.Color.BLACK)
                subtitleView?.let { if (subtitles) styleSubtitles(it, ctx) else it.visibility = android.view.View.GONE }
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
        },
        onRelease = { it.player = null },
    )
}
