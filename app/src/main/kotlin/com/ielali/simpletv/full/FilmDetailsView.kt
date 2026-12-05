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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import com.ielali.simpletv.R
import com.ielali.simpletv.data.TextClean
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.full.theme.TellyDimens
import com.ielali.simpletv.full.theme.TellyType
import com.ielali.simpletv.tv.FilmDetails
import java.util.Locale

/**
 * A film's details (M5 slice 2, board Film-details): where BACK goes and the clock, the poster, then
 * the title, its facts, the plot and Play. It only draws [FilmDetails]; keys go to
 * FilmDetailsController through the shell. [back]: the name of the screen BACK returns to (Films, or
 * Search). Resume, Start over and the watched bar come with slice 3; the board's Trailer is left out
 * of M5 (plan Q7).
 */
@Composable
fun FilmDetailsView(d: FilmDetails, back: Int, play: () -> Unit = {}) {
    // The row's hero shows a title's wide picture only once this TV holds it (plan Q2): opening the
    // details is what fetches it. The board draws none here.
    val context = LocalContext.current
    LaunchedEffect(d.backdrop) {
        d.backdrop?.let { context.imageLoader.enqueue(ImageRequest.Builder(context).data(it).build()) }
    }
    Box(Modifier.fillMaxSize().background(TellyColors.Ground)) {
        Column(Modifier.fillMaxSize().padding(horizontal = TellyDimens.SafeSideH, vertical = TellyDimens.SafeSideV)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = Color(0xFFD9DFEB), modifier = Modifier.size(28.dp))
                Text(stringResource(back), color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Spacer(Modifier.weight(1f))
                Clock()
            }
            Row(Modifier.weight(1f).padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                PosterTile(d)
                Column(Modifier.weight(1f)) {
                    // The title is the screen's main text: it wraps rather than being cut short.
                    Text(
                        d.film.name, color = TellyColors.Text, fontSize = TellyType.Title, lineHeight = 42.sp, fontWeight = FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Facts(d)
                    Plot(d)
                    People(d)
                    if (d.locked) Locked() else PlayButton(play)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                if (!d.locked) KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.film_play))
                KeyHint(stringResource(R.string.hint_back), stringResource(back))
            }
        }
    }
}

/** The poster, or a plain tile with the title when the film has no picture or it has not come. */
@Composable
private fun PosterTile(d: FilmDetails) {
    Box(
        Modifier.size(width = 190.dp, height = 270.dp).clip(RoundedCornerShape(TellyDimens.RadiusCard)).background(TellyColors.Line),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            d.film.name, color = TellyColors.Text, fontSize = TellyType.Body, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            maxLines = 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(12.dp),
        )
        if (!d.poster.isNullOrBlank()) {
            AsyncImage(model = d.poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

/** "2024 · Drama · 1h 52m · Rated 7.4", then the official rating as a tag; each part only when it is known. */
@Composable
private fun Facts(d: FilmDetails) {
    val length = d.minutes?.let { m ->
        if (m >= 60) stringResource(R.string.library_hours_minutes, (m / 60).toString(), (m % 60).toString())
        else stringResource(R.string.library_minutes, m.toString())
    }
    // Numbers stay in ASCII digits in every language (handover section 6).
    val score = d.score?.takeIf { it > 0 }?.let { stringResource(R.string.film_score, String.format(Locale.ROOT, "%.1f", it)) }
    val line = TextClean.facts(listOfNotNull(d.year?.toString(), d.genres.firstOrNull(), length, score))
    Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (line.isNotEmpty()) {
            Text(line, color = Color(0xFFD9DFEB), fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        }
        d.rating?.let { Chip(it, focused = false) }
    }
}

/** The plot when it has come; while the details are on their way, that they are. */
@Composable
private fun Plot(d: FilmDetails) {
    val plot = d.plot
    // Fewer lines at a large font scale, so Play stays on the screen (ADR-036: checked at 1.3).
    val lines = if (LocalDensity.current.fontScale > 1.15f) 3 else 5
    when {
        plot != null -> Text(
            plot, color = Color(0xFFD9DFEB), fontSize = TellyType.Body, lineHeight = 28.sp, maxLines = lines, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp),
        )
        d.loading -> Text(stringResource(R.string.film_details_loading), color = TellyColors.Muted, fontSize = TellyType.Body, modifier = Modifier.padding(top = 10.dp))
    }
}

/** Who is in it and who made it, on one line. */
@Composable
private fun People(d: FilmDetails) {
    val cast = d.cast.take(4).takeIf { it.isNotEmpty() }?.let { stringResource(R.string.film_cast, it.joinToString(stringResource(R.string.list_comma))) }
    val director = d.director?.let { stringResource(R.string.film_director, it) }
    val line = TextClean.facts(listOfNotNull(cast, director))
    if (line.isNotEmpty()) {
        Text(line, color = TellyColors.Muted, fontSize = captionSize(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
    }
}

/** The one button until resume comes: always in focus (ADR-036: white fill, dark text, the lift). */
@Composable
private fun PlayButton(play: () -> Unit) {
    val label = stringResource(R.string.film_play)
    TellySurface(
        focused = true,
        modifier = Modifier.padding(top = 18.dp, start = 4.dp).heightIn(min = 48.dp).semantics { role = Role.Button; onClick(label) { play(); true } },
    ) { ink ->
        Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
            Text(label, color = ink, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Marked adult while such titles are not played (plan Q8): why there is no Play, and what brings it. */
@Composable
private fun Locked() {
    Row(Modifier.padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Filled.Lock, contentDescription = null, tint = TellyColors.Muted, modifier = Modifier.size(24.dp))
        Text(stringResource(R.string.film_locked), color = Color(0xFFD9DFEB), fontSize = TellyType.Body, lineHeight = 28.sp)
    }
}

/** A time in a film, "41:12" or "1:52:00": ASCII digits, read left to right in every language. */
internal fun filmTime(ms: Long): String {
    val s = (ms.coerceAtLeast(0L) / 1000)
    return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60)
    else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
}

internal val LeftToRight = TextStyle(textDirection = TextDirection.Ltr)
