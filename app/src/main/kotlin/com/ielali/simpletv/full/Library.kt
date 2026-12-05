package com.ielali.simpletv.full

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.ielali.simpletv.R
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.full.theme.TellyDimens
import com.ielali.simpletv.full.theme.TellyType
import com.ielali.simpletv.tv.LibraryArea
import com.ielali.simpletv.tv.LibraryItem
import com.ielali.simpletv.tv.LibraryRow
import com.ielali.simpletv.tv.LibraryRowKind
import com.ielali.simpletv.tv.LibraryState
import com.ielali.simpletv.tv.LibraryStatus
import com.ielali.simpletv.tv.ShownRow

/** What a touch, or TalkBack's activate, does in Films and Series (ADR-035). */
class LibraryTaps(
    /** A poster: its row counted from the row in focus, and its place along the row. */
    val poster: (row: Int, index: Int) -> Unit = { _, _ -> },
    val source: (Int) -> Unit = {},
    val retry: () -> Unit = {},
)

private val PosterWidth = 104.dp
private val PosterHeight = 150.dp
private val PosterGap = 12.dp
private val HeroHeight = 110.dp

/**
 * Films and Series (M5 slice 1, board Films): the hero for the title in focus, then rows of posters.
 * It only draws [LibraryState]; keys go to LibraryController through the shell. The rows run to the
 * screen's edge, where the next poster peeks in, and the row under the one in focus is cut by the
 * bottom of the screen, as the board's last row is.
 */
@Composable
fun Library(state: LibraryState, taps: LibraryTaps = LibraryTaps()) {
    val films = state.type == CatalogType.FILM
    when (state.status) {
        LibraryStatus.READY -> Rows(state, taps)
        LibraryStatus.LOADING -> Message(stringResource(if (films) R.string.library_loading_films else R.string.library_loading_series), spinner = true)
        LibraryStatus.WAITING -> Message(stringResource(R.string.library_waiting), stringResource(R.string.library_waiting_body), spinner = true)
        LibraryStatus.EMPTY -> Message(
            stringResource(if (films) R.string.library_empty_films else R.string.library_empty_series),
            stringResource(R.string.library_empty_body), hidden = state.hidden,
        )
        LibraryStatus.FAILED -> Message(stringResource(R.string.library_failed), retry = taps.retry, retryFocused = state.active)
    }
}

@Composable
private fun Rows(state: LibraryState, taps: LibraryTaps) {
    Column(Modifier.fillMaxSize()) {
        if (state.chips) SourceChips(state, taps)
        Hero(state.hero)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            // As tall as its rows need: what does not fit runs off the bottom of the screen.
            Column(Modifier.wrapContentHeight(align = Alignment.Top, unbounded = true)) {
                state.shown.forEachIndexed { r, row ->
                    key(row.row.key) {
                        PosterRow(row, focused = r == 0 && state.active && state.area == LibraryArea.ROWS, onTap = { i -> taps.poster(r, i) })
                    }
                }
                // After the last row, said once and never which (F4).
                if (state.hidden && state.row + state.shown.size >= state.rows.size) HiddenNote()
            }
            if (state.later) {
                // Solid, never see-through (ADR-036).
                Text(
                    stringResource(R.string.search_later), color = TellyColors.Text, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(end = TellyDimens.SafeSideH)
                        .background(TellyColors.Dialog, RoundedCornerShape(999.dp)).border(1.dp, TellyColors.Line, RoundedCornerShape(999.dp))
                        .padding(horizontal = 18.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/** One subscription at a time: with two or more, chips choose which (plan Q1). */
@Composable
private fun SourceChips(state: LibraryState, taps: LibraryTaps) {
    Row(Modifier.padding(bottom = 8.dp, end = TellyDimens.SafeSideH), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        state.sources.forEachIndexed { i, source ->
            val focused = state.active && state.area == LibraryArea.SOURCES && state.sourceFocus == i
            val chosen = state.source == i
            TellySurface(
                focused = focused, selected = chosen && !focused,
                modifier = Modifier.heightIn(min = TellyDimens.MinTarget).widthIn(max = 240.dp)
                    .semantics { role = Role.Tab; selected = chosen; onClick { taps.source(i); true } },
            ) { ink ->
                Text(
                    source.name, color = ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/**
 * The title in focus: its name, then year, genre and length. The genre and the picture only when the
 * TV already holds the title's details; otherwise the ground stays flat (plan Q2).
 */
@Composable
private fun Hero(item: LibraryItem?) {
    Row(
        Modifier.fillMaxWidth().height(HeroHeight).padding(end = TellyDimens.SafeSideH, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                item?.name.orEmpty(), color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(item?.let { facts(it) }.orEmpty(), color = TellyColors.Muted, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        item?.backdrop?.let {
            AsyncImage(
                model = it, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(width = 178.dp, height = 100.dp).clip(RoundedCornerShape(12.dp)).background(TellyColors.Card),
            )
        }
    }
}

/** "2024 · Drama · 1h 52m", each part only when it is known. Numbers stay in ASCII digits (handover section 6). */
@Composable
private fun facts(item: LibraryItem): String {
    val length = item.minutes?.let { m ->
        if (m >= 60) stringResource(R.string.library_hours_minutes, (m / 60).toString(), (m % 60).toString())
        else stringResource(R.string.library_minutes, m.toString())
    }
    return listOfNotNull(item.year?.toString(), item.genres.firstOrNull(), length).joinToString(" · ")
}

@Composable
private fun rowName(row: LibraryRow): String = when {
    row.kind == LibraryRowKind.RECENT -> stringResource(R.string.library_recent)
    row.id.isEmpty() -> stringResource(R.string.no_category)
    else -> row.id
}

@Composable
private fun PosterRow(row: ShownRow, focused: Boolean, onTap: (Int) -> Unit) {
    Column(Modifier.padding(bottom = 12.dp)) {
        Text(
            rowName(row.row), color = TellyColors.Text, fontSize = TellyType.Section, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = TellyDimens.SafeSideH),
        )
        // Wider than the screen on purpose: the last poster drawn is cut by the screen's edge.
        Row(
            Modifier.padding(top = 10.dp, bottom = 6.dp).wrapContentWidth(align = Alignment.Start, unbounded = true),
            horizontalArrangement = Arrangement.spacedBy(PosterGap),
        ) {
            row.items.forEachIndexed { i, item ->
                val index = row.first + i
                key(index) { Poster(item, focused = focused && index == row.focus, onClick = { onTap(index) }) }
            }
        }
    }
}

/**
 * A poster, or a plain tile with the title when the title has no picture or it has not come. In
 * focus it has the white frame and the 6% lift (ADR-036). Null while its page loads.
 */
@Composable
private fun Poster(item: LibraryItem?, focused: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val name = item?.name.orEmpty()
    Box(
        Modifier.requiredSize(PosterWidth, PosterHeight).scale(if (focused) TellyDimens.FocusScale else 1f)
            .background(if (focused) TellyColors.Text else Color.Transparent, shape).padding(if (focused) 4.dp else 0.dp)
            .then(
                if (item == null) Modifier
                else Modifier.semantics { role = Role.Button; contentDescription = name; selected = focused; onClick { onClick(); true } },
            ),
    ) {
        val inner = RoundedCornerShape(if (focused) 8.dp else 12.dp)
        Box(Modifier.fillMaxSize().clip(inner).background(if (item == null) TellyColors.Card else TellyColors.Line), contentAlignment = Alignment.Center) {
            if (item != null) {
                Text(
                    name, color = TellyColors.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                    maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(8.dp),
                )
                if (!item.poster.isNullOrBlank()) {
                    AsyncImage(model = item.poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
        }
    }
}

/** Loading, nothing to show, or not read (boards State-loading, State-empty): words, and one button at most. */
@Composable
private fun Message(
    title: String,
    body: String? = null,
    spinner: Boolean = false,
    hidden: Boolean = false,
    retry: (() -> Unit)? = null,
    retryFocused: Boolean = false,
) {
    Column(Modifier.widthIn(max = 620.dp).padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (spinner) {
                CircularProgressIndicator(color = TellyColors.Gold, trackColor = TellyColors.Line, strokeWidth = 4.dp, modifier = Modifier.size(32.dp))
            }
            Text(title, color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.Bold)
        }
        body?.let { Text(it, color = Color(0xFFD9DFEB), fontSize = TellyType.Body) }
        if (hidden) HiddenNote()
        retry?.let {
            TellySurface(
                focused = retryFocused, selected = !retryFocused,
                modifier = Modifier.padding(top = 8.dp).heightIn(min = 52.dp).semantics { role = Role.Button; onClick { it(); true } },
            ) { ink ->
                Text(stringResource(R.string.library_retry), color = ink, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 28.dp))
            }
        }
    }
}
