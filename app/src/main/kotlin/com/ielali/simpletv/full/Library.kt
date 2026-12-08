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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.ielali.simpletv.R
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.TextClean
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.full.theme.TellyDimens
import com.ielali.simpletv.full.theme.TellyFocus
import com.ielali.simpletv.full.theme.TellyType
import com.ielali.simpletv.tv.LibraryArea
import com.ielali.simpletv.tv.EndedButton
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
    /** State-expired's buttons (M7b). */
    val ended: (EndedButton) -> Unit = {},
)

private val PosterWidth = 104.dp
private val PosterHeight = 150.dp
private val PosterGap = 12.dp
/** At the system's own font size: a title on two lines, the facts under it. It grows with the font scale. */
private val HeroHeight = 120.dp
/** Three chips this wide, their gaps and the "more" marks fit across the screen. */
private val ChipMaxWidth = 256.dp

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
        // Board State-expired, under the chips when there is a choice of subscription (plan Q8).
        LibraryStatus.ENDED -> Column(Modifier.fillMaxSize()) {
            if (state.chips) SourceChips(state, taps)
            state.ended?.let { source ->
                Ended(
                    source.name, source.problem, focus = state.endedFocus.takeIf { state.active && state.area == LibraryArea.ROWS },
                    retrying = state.endedRetrying, onTry = { taps.ended(EndedButton.TRY_AGAIN) }, onSubscriptions = { taps.ended(EndedButton.SUBSCRIPTIONS) },
                )
            }
        }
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
                if (state.hiddenNote) HiddenNote()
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

/**
 * One subscription at a time: with two or more, chips choose which (plan Q1). Only the few the
 * controller keeps in view are drawn, so the chip in focus is always on screen; a mark at either end
 * says there are more that way.
 */
@Composable
private fun SourceChips(state: LibraryState, taps: LibraryTaps) {
    val drawn = state.shownSources
    Row(
        Modifier.padding(bottom = 8.dp, end = TellyDimens.SafeSideH),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (drawn.first > 0) MoreChips()
        for (i in drawn) {
            val source = state.sources[i]
            val focused = state.active && state.area == LibraryArea.SOURCES && state.sourceFocus == i
            val chosen = state.source == i
            key(source.id) {
                TellySurface(
                    focused = focused, selected = chosen && !focused,
                    modifier = Modifier.heightIn(min = TellyDimens.MinTarget).widthIn(max = ChipMaxWidth)
                        .semantics { role = Role.Tab; selected = chosen; onClick { taps.source(i); true } },
                ) { ink ->
                    Text(
                        source.name, color = ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
                    )
                }
            }
        }
        if (drawn.last < state.sources.lastIndex) MoreChips()
    }
}

/** More subscriptions that way than are drawn. A mark, not a word: nothing to translate or to focus. */
@Composable
private fun MoreChips() {
    Text("…", color = TellyColors.Muted, fontSize = 18.sp, fontWeight = FontWeight.Bold)
}

/**
 * The title in focus: its name, then year, genre and length. The genre and the picture only when the
 * TV already holds the title's details; otherwise the ground stays flat (plan Q2).
 */
@Composable
private fun Hero(item: LibraryItem?) {
    // The same height for every title, so the rows do not jump as focus moves; taller at a larger
    // font scale, so the title still has its two lines (handover 5a).
    val height = HeroHeight * LocalDensity.current.fontScale.coerceAtLeast(1f)
    Row(
        Modifier.fillMaxWidth().height(height).padding(end = TellyDimens.SafeSideH, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // The title is the screen's main text: it wraps rather than being cut short.
            Text(
                item?.name.orEmpty(), color = TellyColors.Text, fontSize = TellyType.Title, lineHeight = 40.sp, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    item?.let { facts(it) }.orEmpty(), color = TellyColors.Muted, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                item?.resumeMs?.let { ResumePill(it, item.percent) }
            }
        }
        item?.backdrop?.let { address ->
            // Only a picture this TV already holds (its details screen showed it): resting on a poster
            // asks nobody for anything (plan Q2). Not held: nothing is drawn and the ground stays flat.
            val context = LocalContext.current
            val held = remember(address) { ImageRequest.Builder(context).data(address).networkCachePolicy(CachePolicy.DISABLED).build() }
            AsyncImage(
                model = held, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(width = 178.dp, height = 100.dp).clip(RoundedCornerShape(12.dp)),
            )
        }
    }
}

/**
 * Where the title in focus stopped (slice 3, board Films): a gold "Resume at 41:12" and how much was
 * watched. On the facts' line rather than one of its own, so the hero keeps its height.
 */
@Composable
private fun ResumePill(at: Long, percent: Int?) {
    Row(
        Modifier.height(28.dp).background(TellyColors.Gold, RoundedCornerShape(50)).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = TellyColors.Ground, modifier = Modifier.size(16.dp))
        Text(stringResource(R.string.film_resume_at, filmTime(at)), color = TellyColors.Ground, fontSize = captionSize(), fontWeight = FontWeight.Bold, maxLines = 1)
    }
    percent?.let { Text(stringResource(R.string.film_watched_percent, it.toString()), color = TellyColors.Muted, fontSize = captionSize(), maxLines = 1) }
}

/** "2024 · Drama · 1h 52m", each part only when it is known. Numbers stay in ASCII digits (handover section 6). */
@Composable
private fun facts(item: LibraryItem): String {
    val length = item.minutes?.let { m ->
        if (m >= 60) stringResource(R.string.library_hours_minutes, (m / 60).toString(), (m % 60).toString())
        else stringResource(R.string.library_minutes, m.toString())
    }
    return TextClean.facts(listOfNotNull(item.year?.toString(), item.genres.firstOrNull(), length))
}

@Composable
private fun rowName(row: LibraryRow): String = when {
    row.kind == LibraryRowKind.CONTINUE -> stringResource(R.string.library_continue)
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
 * focus the tile takes the one focus look (ADR-036): white fill, dark text, the 6% lift. A picture
 * sits 6 dp inside the white tile, as the board's focused poster does. Null while its page loads.
 */
@Composable
private fun Poster(item: LibraryItem?, focused: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val name = item?.name.orEmpty()
    Box(
        Modifier.requiredSize(PosterWidth, PosterHeight).scale(if (focused) TellyDimens.FocusScale else 1f)
            .background(if (focused) TellyFocus.FocusedContainer else Color.Transparent, shape).padding(if (focused) 6.dp else 0.dp)
            .then(
                if (item == null) Modifier
                else Modifier.semantics { role = Role.Button; contentDescription = name; selected = focused; onClick { onClick(); true } },
            ),
    ) {
        val inner = RoundedCornerShape(if (focused) 8.dp else 12.dp)
        val ground = when {
            focused -> Color.Transparent
            item == null -> TellyColors.Card
            else -> TellyColors.Line
        }
        Box(Modifier.fillMaxSize().clip(inner).background(ground), contentAlignment = Alignment.Center) {
            if (item != null) {
                Text(
                    name, color = if (focused) TellyFocus.FocusedContent else TellyColors.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(8.dp),
                )
                if (!item.poster.isNullOrBlank()) {
                    AsyncImage(model = item.poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                // How much was watched, along the poster's foot (board Films).
                item.percent?.let {
                    WatchedBar(it, Modifier.align(Alignment.BottomStart).fillMaxWidth().height(5.dp), track = Color(0x730B1220))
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
