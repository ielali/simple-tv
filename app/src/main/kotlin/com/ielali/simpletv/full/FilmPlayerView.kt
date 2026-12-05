package com.ielali.simpletv.full

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.ielali.simpletv.R
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.full.theme.TellyDimens
import com.ielali.simpletv.full.theme.TellyType
import com.ielali.simpletv.tv.FilmPlayer
import com.ielali.simpletv.tv.FilmStage
import com.ielali.simpletv.tv.LibraryItem

/**
 * Full mode's film player (M5 slice 2): the picture edge to edge and, over it, only solid panels
 * (ADR-036: nothing see-through over playing video). It only draws [FilmPlayer]; keys go to
 * FilmPlayerController through the shell. [stalled]: the picture was playing and is waiting for more
 * of the film (after a skip, or a slow provider).
 */
@Composable
fun FilmPlayerView(p: FilmPlayer, stalled: Boolean, tapTrack: (Int) -> Unit = {}, video: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (p.stage != FilmStage.UNAVAILABLE) video()
        when (p.stage) {
            FilmStage.LOADING -> Loading(p)
            FilmStage.PLAYING, FilmStage.PAUSED -> {
                // Subtitles and soundtrack (plan Q6): the panel stands in for the banner.
                val panel = p.tracks
                if (panel != null) TrackPanelView(panel, tapTrack)
                else if (p.banner) Banner { Playing(p, stalled) }
                // A small spinner over the frozen frame, as Simple mode shows one, on a solid tile.
                else if (stalled) Box(
                    Modifier.align(Alignment.TopEnd).padding(top = TellyDimens.SafeSideV, end = TellyDimens.SafeSideH)
                        .background(TellyColors.Dialog, RoundedCornerShape(TellyDimens.RadiusCard)).padding(12.dp),
                ) { Spinner(40) }
            }
            FilmStage.NO_SIGNAL -> {
                Box(Modifier.fillMaxSize().background(TellyColors.Scrim))
                Banner { Notice(p, if (p.film.episode != null) R.string.episode_no_signal else R.string.film_no_signal, R.string.film_no_signal_body, spinner = true) }
            }
            FilmStage.UNAVAILABLE -> {
                Box(Modifier.fillMaxSize().background(TellyColors.Ground))
                Banner { Notice(p, if (p.film.episode != null) R.string.episode_unavailable else R.string.film_unavailable, R.string.film_unavailable_body, spinner = false) }
            }
            FilmStage.NEXT -> {
                Box(Modifier.fillMaxSize().background(TellyColors.Ground))
                Banner { Next(p) }
            }
        }
    }
}

/** An episode's name as the player shows it under the series': "S2 E3 · The Cedar Road". */
@Composable
internal fun episodeLine(p: LibraryItem): String? {
    val e = p.episode ?: return null
    val tag = stringResource(R.string.series_episode_tag, e.season.toString(), e.number.toString())
    return if (e.title.isBlank()) tag else "$tag · ${e.title}"
}

/** Where BACK goes from the player: an episode's series, a film's details. */
@Composable
private fun backTo(p: FilmPlayer) = stringResource(if (p.film.episode != null) R.string.tab_series else R.string.hint_details)

/** An episode ended (plan Q5): the next one, solid, with how soon it plays; OK plays it now, BACK returns to the series. */
@Composable
private fun Next(p: FilmPlayer) {
    val next = p.next ?: return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(next.name, color = Color(0xFFD9DFEB), fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Clock()
    }
    Text(
        stringResource(R.string.series_next, episodeLine(next).orEmpty()), color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.Bold,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp),
    )
    val soon = if (p.countdown > 0) pluralStringResource(R.plurals.series_next_in, p.countdown, p.countdown.toString()) else stringResource(R.string.series_next_waiting)
    Text(soon, color = Color(0xFFD9DFEB), fontSize = 18.sp)
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.End) {
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.hint_play_now))
            KeyHint(stringResource(R.string.hint_back), stringResource(R.string.tab_series))
        }
    }
}

/** No picture yet (board Loading): one spinner, the film's name, and what BACK does meanwhile. */
@Composable
private fun Loading(p: FilmPlayer) {
    Box(Modifier.fillMaxSize().background(TellyColors.Ground)) {
        Column(
            Modifier.align(Alignment.Center).padding(horizontal = TellyDimens.SafeSideH),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Spinner(72)
            Text(
                stringResource(R.string.player_loading, p.film.name), color = TellyColors.Text, fontSize = 28.sp, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            episodeLine(p.film)?.let { Text(it, color = TellyColors.Text, fontSize = TellyType.Body, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Text(stringResource(R.string.player_loading_plain), color = Color(0xFFD9DFEB), fontSize = TellyType.Body)
        }
        Row(Modifier.align(Alignment.BottomStart).padding(start = TellyDimens.SafeSideH, bottom = TellyDimens.SafeSideV)) {
            KeyHint(stringResource(R.string.hint_back), backTo(p))
        }
    }
}

/** The film, how far through it is, and what the keys do (board Playing, for a film). */
@Composable
private fun Playing(p: FilmPlayer, stalled: Boolean) {
    val paused = p.stage == FilmStage.PAUSED
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (paused) Pill(stringResource(R.string.film_paused), TellyColors.Gold, TellyColors.Ground)
        Spacer(Modifier.weight(1f))
        if (stalled) Spinner(32)
        Clock()
    }
    Text(
        p.film.name, color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.Bold,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp),
    )
    episodeLine(p.film)?.let { Text(it, color = Color(0xFFD9DFEB), fontSize = TellyType.Body, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    // A playback bar is not mirrored: it fills from the left and its times read left to right in
    // Arabic too, as RIGHT skips forward there (plan Q3).
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        val length = p.durationMs
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(filmTime(p.shownMs), color = Color(0xFFD9DFEB), fontSize = 18.sp, maxLines = 1, style = LeftToRight)
            Spacer(Modifier.weight(1f))
            if (length > 0) Text(filmTime(length), color = Color(0xFFD9DFEB), fontSize = 18.sp, maxLines = 1, style = LeftToRight)
        }
        val through = if (length > 0) (p.shownMs.toFloat() / length).coerceIn(0f, 1f) else 0f
        Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(6.dp).background(TellyColors.Line, RoundedCornerShape(999.dp))) {
            Box(Modifier.fillMaxWidth(through).height(6.dp).background(TellyColors.Sky, RoundedCornerShape(999.dp)))
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.End) {
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            KeyHint(stringResource(R.string.hint_ok), stringResource(if (paused) R.string.hint_carry_on else R.string.hint_pause))
            KeyHint(stringResource(R.string.hint_left_right), stringResource(R.string.hint_skip))
            KeyHint(stringResource(R.string.hint_menu), stringResource(R.string.hint_subtitles))
            KeyHint(stringResource(R.string.hint_back), backTo(p))
        }
    }
}

/** No signal, or nothing to play: the film, what is wrong, and that BACK returns to its details. */
@Composable
private fun Notice(p: FilmPlayer, title: Int, body: Int, spinner: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            listOfNotNull(p.film.name, episodeLine(p.film)).joinToString(" · "), color = TellyColors.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        if (spinner) Spinner(40)
    }
    Text(stringResource(title), color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
    Text(stringResource(body), color = Color(0xFFD9DFEB), fontSize = 18.sp)
    Row(Modifier.padding(top = 14.dp)) { KeyHint(stringResource(R.string.hint_back), backTo(p)) }
}
