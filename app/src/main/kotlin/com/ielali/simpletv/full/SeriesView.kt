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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.ielali.simpletv.R
import com.ielali.simpletv.data.Episode
import com.ielali.simpletv.data.TextClean
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.full.theme.TellyDimens
import com.ielali.simpletv.full.theme.TellyType
import com.ielali.simpletv.tv.EpisodeMark
import com.ielali.simpletv.tv.FilmDetails
import com.ielali.simpletv.tv.SeriesFocus
import com.ielali.simpletv.tv.SeriesState
import com.ielali.simpletv.tv.SeriesStatus
import com.ielali.simpletv.tv.SeriesTarget

/** Touches on the series screen: its button, an episode of the chosen season, a season chip. */
class SeriesTaps(val button: () -> Unit, val episode: (Int) -> Unit, val season: (Int) -> Unit)

/**
 * A series (M5 slice 4, board Series): where BACK goes and the clock; on the start side the poster,
 * title, facts, season chips and the button (Resume S2 E3, Play S2 E4, Play, or Try again); on the end
 * side the chosen season's episodes, each Watched, "Stopped at 12:14" with a bar, or its length. It
 * only draws [d] and [s]; keys go to SeriesController through the shell.
 */
@Composable
fun SeriesView(d: FilmDetails, s: SeriesState, back: Int, taps: SeriesTaps) {
    Box(Modifier.fillMaxSize().background(TellyColors.Ground)) {
        Column(Modifier.fillMaxSize().padding(horizontal = TellyDimens.SafeSideH, vertical = TellyDimens.SafeSideV)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = Color(0xFFD9DFEB), modifier = Modifier.size(28.dp))
                Text(stringResource(back), color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Spacer(Modifier.weight(1f))
                Clock()
            }
            Row(Modifier.weight(1f).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Column(Modifier.width(300.dp)) {
                    Poster(d)
                    Text(
                        d.film.name, color = TellyColors.Text, fontSize = TellyType.Title, lineHeight = 40.sp, fontWeight = FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp),
                    )
                    Facts(d, s)
                    if (s.status == SeriesStatus.READY && !d.locked) Seasons(s, taps)
                    when {
                        d.locked -> Locked()
                        s.status != SeriesStatus.LOADING -> MainButton(s, taps)
                    }
                }
                Column(Modifier.weight(1f)) { Episodes(s, locked = d.locked, taps) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                val ok = when {
                    d.locked || s.status == SeriesStatus.LOADING -> null
                    s.status != SeriesStatus.READY -> R.string.library_retry
                    s.focus == SeriesFocus.SEASONS -> R.string.hint_open
                    else -> R.string.film_play
                }
                ok?.let { KeyHint(stringResource(R.string.hint_ok), stringResource(it)) }
                KeyHint(stringResource(R.string.hint_back), stringResource(back))
            }
        }
    }
}

/** The poster, or a plain tile with the name when there is none or it has not come. */
@Composable
private fun Poster(d: FilmDetails) {
    Box(
        Modifier.size(width = 150.dp, height = 210.dp).clip(RoundedCornerShape(12.dp)).background(TellyColors.Line),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            d.film.name, color = TellyColors.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            maxLines = 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(10.dp),
        )
        if (!d.poster.isNullOrBlank()) {
            AsyncImage(model = d.poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

/** "2023 · Drama · 3 seasons"; each part only when it is known. */
@Composable
private fun Facts(d: FilmDetails, s: SeriesState) {
    val seasons = s.seasons.size.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.series_seasons, it, it.toString()) }
    val line = TextClean.facts(listOfNotNull(d.year?.toString(), d.genres.firstOrNull(), seasons))
    if (line.isNotEmpty()) Text(line, color = TellyColors.Muted, fontSize = 18.sp, lineHeight = 28.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun seasonName(n: Int) = if (n == 0) stringResource(R.string.series_specials) else stringResource(R.string.series_season, n.toString())

/** The season chips: the chosen one slate, the focused one white (ADR-036). */
@Composable
private fun Seasons(s: SeriesState, taps: SeriesTaps) {
    val list = rememberLazyListState()
    LaunchedEffect(s.season) { list.animateScrollToItem(s.season.coerceAtLeast(0)) }
    // A lazy row clips its items: room around them keeps the focused chip's scale whole, the offset keeps them in line.
    LazyRow(
        state = list, modifier = Modifier.padding(top = 8.dp).offset(x = (-8).dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(s.seasons) { i, n ->
            val name = seasonName(n)
            TellySurface(
                focused = s.focus == SeriesFocus.SEASONS && s.season == i,
                selected = s.season == i,
                modifier = Modifier.heightIn(min = 36.dp)
                    .background(if (s.season == i) Color.Transparent else TellyColors.Card, RoundedCornerShape(999.dp))
                    .semantics { role = Role.Tab; selected = s.season == i; onClick(name) { taps.season(i); true } },
            ) { ink ->
                Text(name, color = ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.padding(horizontal = 12.dp))
            }
        }
    }
}

/** Resume S2 E3, Play S2 E4 or Play; Try again when the episodes could not be read or there are none. */
@Composable
private fun MainButton(s: SeriesState, taps: SeriesTaps) {
    val ready = s.status == SeriesStatus.READY
    val label = if (!ready) stringResource(R.string.library_retry) else when (val t = s.target) {
        null -> stringResource(R.string.film_play)
        else -> when (t.kind) {
            SeriesTarget.Kind.RESUME -> stringResource(R.string.series_resume, t.episode.season.toString(), t.episode.episode.toString())
            SeriesTarget.Kind.NEXT -> stringResource(R.string.series_play_episode, t.episode.season.toString(), t.episode.episode.toString())
            SeriesTarget.Kind.FIRST -> stringResource(R.string.film_play)
        }
    }
    TellySurface(
        focused = s.focus == SeriesFocus.BUTTON,
        modifier = Modifier.padding(top = 14.dp, start = 4.dp).heightIn(min = 52.dp)
            .background(if (s.focus == SeriesFocus.BUTTON) Color.Transparent else TellyColors.Card, RoundedCornerShape(999.dp))
            .semantics { role = Role.Button; onClick(label) { taps.button(); true } },
    ) { ink ->
        Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(if (ready) Icons.Filled.PlayArrow else Icons.Filled.Refresh, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
            Text(label, color = ink, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/** Marked adult while such titles are not played (plan Q8): why nothing plays, and what brings it. */
@Composable
private fun Locked() {
    Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Filled.Lock, contentDescription = null, tint = TellyColors.Muted, modifier = Modifier.size(22.dp))
        Text(stringResource(R.string.film_locked), color = Color(0xFFD9DFEB), fontSize = captionSize(), lineHeight = 24.sp)
    }
}

/** The chosen season's heading and episodes; while loading, or when there are none, what is going on. */
@Composable
private fun Episodes(s: SeriesState, locked: Boolean, taps: SeriesTaps) {
    when (s.status) {
        SeriesStatus.LOADING -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Spinner(40)
            Text(stringResource(R.string.series_loading), color = Color(0xFFD9DFEB), fontSize = TellyType.Body)
        }
        SeriesStatus.FAILED, SeriesStatus.EMPTY -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val failed = s.status == SeriesStatus.FAILED
            Text(stringResource(if (failed) R.string.series_failed else R.string.series_none), color = TellyColors.Text, fontSize = TellyType.Section, fontWeight = FontWeight.SemiBold)
            Text(stringResource(if (failed) R.string.series_failed_body else R.string.series_none_body), color = Color(0xFFD9DFEB), fontSize = TellyType.Body)
        }
        SeriesStatus.READY -> {
            val shown = s.shown
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                s.seasons.getOrNull(s.season)?.let { Text(seasonName(it), color = TellyColors.Text, fontSize = TellyType.Section, fontWeight = FontWeight.SemiBold) }
                Text(pluralStringResource(R.plurals.series_episodes, shown.size, shown.size.toString()), color = TellyColors.Muted, fontSize = 18.sp)
            }
            val list = rememberLazyListState()
            // The list keeps the episode in focus, or the one it rests on, in sight.
            LaunchedEffect(s.season, s.episode) { if (shown.isNotEmpty()) list.animateScrollToItem((s.episode - 1).coerceAtLeast(0)) }
            LazyColumn(state = list, modifier = Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(shown, key = { _, e -> e.id }) { i, e ->
                    EpisodeRow(s, e, focused = s.focus == SeriesFocus.EPISODES && s.episode == i, locked = locked) { taps.episode(i) }
                }
            }
        }
    }
}

/** An episode: its number, title, and Watched, "Stopped at 12:14" or its length; a bar along the bottom when begun. */
@Composable
private fun EpisodeRow(s: SeriesState, e: Episode, focused: Boolean, locked: Boolean, tap: () -> Unit) {
    val mark = s.mark(e)
    val title = e.title.trim().ifEmpty { stringResource(R.string.series_episode_tag, e.season.toString(), e.episode.toString()) }
    val muted = if (focused) TellyColors.TextOnFocusMuted else TellyColors.Muted
    TellySurface(
        focused = focused,
        shape = RoundedCornerShape(TellyDimens.RadiusCard),
        // No clip here: it would cut the focused row at its unscaled edges. The row clips inside the scale.
        modifier = Modifier.fillMaxWidth().heightIn(min = 62.dp)
            .background(if (focused) Color.Transparent else TellyColors.Card, RoundedCornerShape(TellyDimens.RadiusCard))
            .semantics { if (!locked) onClick(title) { tap(); true } },
    ) { ink ->
        Box(Modifier.fillMaxWidth().heightIn(min = 62.dp).clip(RoundedCornerShape(TellyDimens.RadiusCard))) {
            Row(Modifier.align(Alignment.CenterStart).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(e.episode.toString(), color = muted, fontSize = TellyType.Section, fontWeight = FontWeight.Bold, modifier = Modifier.widthIn(min = 28.dp), style = LeftToRight)
                Text(title, color = ink, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                when (mark) {
                    EpisodeMark.Watched -> Text(stringResource(R.string.series_watched), color = muted, fontSize = 18.sp, maxLines = 1)
                    is EpisodeMark.Stopped -> Pill(stringResource(R.string.series_stopped_at, filmTime(mark.atMs)), TellyColors.Gold, TellyColors.Ground, small = true)
                    EpisodeMark.None -> e.minutes?.takeIf { it > 0 }?.let {
                        Text(stringResource(R.string.library_minutes, it.toString()), color = muted, fontSize = 18.sp, maxLines = 1)
                    }
                }
            }
            val percent = when (mark) {
                EpisodeMark.Watched -> 100
                is EpisodeMark.Stopped -> mark.percent
                EpisodeMark.None -> null
            }
            percent?.let { WatchedBar(it, Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp), track = TellyColors.Line) }
        }
    }
}
