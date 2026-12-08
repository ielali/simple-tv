package com.ielali.simpletv.full

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.ielali.simpletv.R
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.full.theme.TellyDimens
import com.ielali.simpletv.full.theme.TellyType
import com.ielali.simpletv.tv.GuideCell
import com.ielali.simpletv.tv.GuideController
import com.ielali.simpletv.tv.GuideGrid
import com.ielali.simpletv.tv.GuideRow
import com.ielali.simpletv.tv.GuideState
import com.ielali.simpletv.tv.GuideSwitcher
import com.ielali.simpletv.tv.CategoryKind
import com.ielali.simpletv.tv.LiveCategory
import com.ielali.simpletv.tv.LiveController
import com.ielali.simpletv.tv.SourceKind

/** Width of the channel column; the timeline takes the rest (board Guide: 656 of 864 dp for 2.5 h). */
private val ChannelColumn = 196.dp
private val CellGap = 4.dp
private val CellShape = RoundedCornerShape(12.dp)
/** The most a focused cell grows across, both sides together: a 30-minute cell's 6%. */
private val MaxLift = 16.dp

/**
 * The Guide (M6, board Guide / Guide-AR): half-hour columns across, five channels down, the gold now
 * line, the focused programme's details and what each key does now. It only draws [state]: keys go to
 * GuideController through the shell. The timeline mirrors in Arabic (offsets follow the layout
 * direction); times and numbers stay left to right (handover section 6).
 */
@Composable
fun GuideView(
    state: GuideState,
    onCell: (row: Int, cell: Int) -> Unit = { _, _ -> },
    onPill: () -> Unit = {},
    onCategory: (Int) -> Unit = {},
    onDismiss: () -> Unit = {},
) {
    val empty = state.category != null && state.total == 0
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val timeline = maxWidth - ChannelColumn
                Column(Modifier.fillMaxSize()) {
                    TimeRow(state, timeline, onPill)
                    if (empty) Empty(state) else Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (i in 0 until GuideController.VISIBLE_ROWS) {
                            val index = state.first + i
                            val row = state.rows.getOrNull(i)
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                if (index < state.total) GuideRowView(state, index, row, timeline, onCell)
                            }
                        }
                    }
                }
                if (!empty) GuideGrid.nowLine(state.from, state.now)?.let { at -> NowLine(ChannelColumn + timeline * at) }
            }
            if (!empty) Detail(state)
            Hints(state)
        }
        state.switcher?.let { SwitcherView(it, onCategory, onDismiss) }
    }
}

/** Focus is in the grid itself, not on the category pill or its list. */
private val GuideState.inGrid: Boolean get() = active && !pill && switcher == null

/** Nothing to show: My channels empty (how to fill it), or a category with no channels. */
@Composable
private fun Empty(state: GuideState) {
    Column(Modifier.fillMaxWidth().padding(top = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (state.category?.kind == CategoryKind.MINE) {
            Text(stringResource(R.string.my_channels_empty), color = TellyColors.Text, fontSize = TellyType.Section, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.my_channels_empty_hint), color = TellyColors.Muted, fontSize = TellyType.Body, modifier = Modifier.width(560.dp))
        } else {
            Text(stringResource(R.string.live_nothing), color = TellyColors.Text, fontSize = TellyType.Section, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** The list shown, as the pill and the category list name it. */
@Composable
private fun categoryName(c: LiveCategory?): String = when {
    c == null || c.kind == CategoryKind.MINE -> stringResource(R.string.my_channels)
    // The subscription's channels with no category, as Live TV names them.
    c.kind == CategoryKind.GROUP && c.id.isEmpty() -> stringResource(R.string.no_category)
    else -> c.name
}

/**
 * The category list (Q2): a solid dialog (ADR-036) of My channels and each subscription's live
 * categories, the subscription's name beside each; six rows and its keys, focus white and lifted.
 */
@Composable
private fun SwitcherView(sw: GuideSwitcher, onCategory: (Int) -> Unit, onDismiss: () -> Unit) {
    val title = stringResource(R.string.guide_categories)
    Box(
        Modifier.fillMaxSize().background(TellyColors.Scrim).semantics { onClick { onDismiss(); true } },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.width(520.dp).background(TellyColors.Dialog, RoundedCornerShape(TellyDimens.RadiusDialog))
                .border(1.dp, TellyColors.Line, RoundedCornerShape(TellyDimens.RadiusDialog))
                .semantics { paneTitle = title }
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(title, color = TellyColors.Text, fontSize = TellyType.Section, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 6.dp))
            val rows = GuideController.SWITCHER_ROWS
            val first = LiveController.window(sw.focus, 0, sw.items.size, rows)
            sw.items.drop(first).take(rows).forEachIndexed { i, item ->
                val focused = first + i == sw.focus
                val at = first + i
                TellySurface(
                    focused,
                    Modifier.fillMaxWidth().heightIn(min = 44.dp).semantics { role = Role.Button; selected = focused; onClick { onCategory(at); true } },
                    shape = RoundedCornerShape(12.dp),
                ) { ink ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(categoryName(item.category), color = ink, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (item.source.kind == SourceKind.SUBSCRIPTION) {
                            Text(item.source.name, color = if (focused) TellyColors.TextOnFocusMuted else TellyColors.Muted, fontSize = captionSize(), maxLines = 1)
                        }
                    }
                }
            }
            // Its own keys, inside the dialog: the backdrop covers the Guide's hint bar.
            Row(Modifier.align(Alignment.End).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.hint_choose))
                KeyHint(stringResource(R.string.hint_back), stringResource(R.string.hint_close))
            }
        }
    }
}

@Composable
private fun TimeRow(state: GuideState, timeline: Dp, onPill: () -> Unit) {
    val from = state.from
    val columns = (GuideGrid.LENGTH / GuideGrid.SLOT).toInt()
    Box(Modifier.fillMaxWidth().heightIn(min = 30.dp).padding(bottom = 6.dp)) {
        // The category pill (Q2) at the start of the time row: UP from the top row reaches it.
        Box(Modifier.width(ChannelColumn).padding(end = 12.dp)) {
            // Blank while a change to what may be shown is checked (F4): a category just hidden is not named.
            val name = if (state.checking) "" else categoryName(state.category)
            TellySurface(
                state.active && state.pill && state.switcher == null,
                Modifier.semantics { role = Role.Button; onClick { onPill(); true } },
            ) { ink ->
                Text(
                    name, color = ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                )
            }
        }
        for (c in 0 until columns) {
            Text(
                clock(from + c * GuideGrid.SLOT), color = TellyColors.Muted, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                style = TextStyle(textDirection = TextDirection.Ltr),
                modifier = Modifier.offset(x = ChannelColumn + timeline * c / columns).padding(start = 8.dp),
            )
        }
    }
}

/** The gold line where now falls, over the time row and the rows (ADR-036: the Guide's now line). */
@Composable
private fun NowLine(at: Dp) {
    Box(Modifier.fillMaxHeight().offset(x = at - 1.dp).width(2.dp).background(TellyColors.Gold))
}

@Composable
private fun GuideRowView(state: GuideState, index: Int, row: GuideRow?, timeline: Dp, onCell: (Int, Int) -> Unit) {
    val focusedRow = state.inGrid && index == state.row
    Row(Modifier.fillMaxSize().semantics { isTraversalGroup = true }, verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(ChannelColumn).padding(end = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            row?.channel?.number?.let { Pill(it.toString(), TellyColors.Gold, TellyColors.Ground, ltr = true, small = true) }
            if (row?.channel?.number == null) ProviderNumber(row?.channel?.providerNumber)
            row?.channel?.let { LogoTile(it, 32.dp) }
            Text(
                row?.channel?.name.orEmpty(), color = if (focusedRow) TellyColors.Text else Color(0xFFD9DFEB),
                fontSize = 18.sp, fontWeight = if (focusedRow) FontWeight.Bold else FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Box(Modifier.width(timeline).fillMaxHeight()) {
            val cells = row?.cells
            if (cells == null) {
                // Not read yet: an empty bar where the programmes will be, never a blank screen.
                Box(Modifier.fillMaxSize().padding(end = CellGap).background(TellyColors.Card.copy(alpha = 0.5f), CellShape))
            } else {
                val focusedCell = if (focusedRow) GuideGrid.cellAt(cells, state.time) else -1
                cells.forEachIndexed { c, cell ->
                    Cell(state, row.channel.name, cell, c == focusedCell, timeline, Modifier.semantics { onClick { onCell(index, c); true } })
                }
            }
        }
    }
}

@Composable
private fun Cell(state: GuideState, channel: String, cell: GuideCell, focused: Boolean, timeline: Dp, modifier: Modifier) {
    val x = timeline * ((cell.start - state.from).toFloat() / GuideGrid.LENGTH)
    val w = timeline * ((cell.stop - cell.start).toFloat() / GuideGrid.LENGTH) - CellGap
    val p = cell.programme
    val title = p?.title ?: stringResource(R.string.guide_no_data)
    val description = stringResource(R.string.guide_cell_description, channel, clock(cell.start), clock(cell.stop), title)
    val fill = if (focused) TellyColors.Text else if (p == null) Color.Transparent else TellyColors.Card
    val ink = when {
        focused -> TellyColors.TextOnFocus
        p == null -> TellyColors.Muted
        else -> TellyColors.Text
    }
    Box(
        modifier
            .offset(x = x)
            .width(w.coerceAtLeast(1.dp))
            .fillMaxHeight()
            // The one lift (ADR-036), but no more than a short cell's across: a cell the width of the
            // window would otherwise grow into the channel names.
            .graphicsLayer {
                if (focused) {
                    scaleY = TellyDimens.FocusScale
                    scaleX = minOf(TellyDimens.FocusScale, 1f + MaxLift.toPx() / size.width.coerceAtLeast(1f))
                }
            }
            .background(fill, CellShape)
            .then(
                when {
                    focused -> Modifier
                    p == null -> Modifier.drawBehind {
                        drawRoundRect(
                            TellyColors.LineDashed, cornerRadius = CornerRadius(12.dp.toPx()),
                            style = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))),
                        )
                    }
                    else -> Modifier.border(1.dp, TellyColors.Selected, CellShape)
                },
            )
            .semantics { contentDescription = description; role = Role.Button; selected = focused }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        // Laid out in the title's own direction: Android places a cut-short left-to-right line in a
        // right-to-left layout by its uncut width, so its start fell outside the cell in Arabic.
        OwnDirection(title) {
            Text(title, color = ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** The focused programme: title, NOW, its own times and channel, one line of description (board Guide). */
@Composable
private fun Detail(state: GuideState) {
    val row = state.focusedRow
    val cell = state.focusedCell
    val p = cell?.programme
    Column(
        Modifier.fillMaxWidth().padding(top = 12.dp).background(TellyColors.Card, RoundedCornerShape(TellyDimens.RadiusCard))
            .heightIn(min = 84.dp).padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        if (row == null) return@Column
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                p?.title ?: stringResource(R.string.guide_no_data), color = if (p == null) TellyColors.Muted else TellyColors.Text,
                fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
            )
            if (state.onNow) Pill(stringResource(R.string.guide_now_pill), TellyColors.Mint, TellyColors.MintInk, small = true)
        }
        val span = if (p != null) stringResource(R.string.guide_span, clock(p.start), clock(p.stop), row.channel.name) else row.channel.name
        Text(span, color = TellyColors.Muted, fontSize = captionSize(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        p?.desc?.takeIf { it.isNotBlank() }?.let {
            OwnDirection(it) { Text(it, color = Color(0xFFD9DFEB), fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth()) }
        }
    }
}

/**
 * What each key does now (Q6): in the grid, OK watches (the channel, on a later programme: Q3), OK
 * held opens options and BACK goes to the tab row; on the tab row, BACK goes to Live TV.
 */
@Composable
private fun Hints(state: GuideState) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
        // A guide kept for My channels only leaves a subscription's rows empty: said once, here.
        Box(Modifier.weight(1f)) {
            if (state.limited) Text(stringResource(R.string.guide_limited), color = TellyColors.Muted, fontSize = captionSize(), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            if (!state.active) {
                KeyHint(stringResource(R.string.hint_back), stringResource(R.string.tab_live))
                return@Row
            }
            if (state.switcher != null) {
                KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.hint_choose))
                KeyHint(stringResource(R.string.hint_back), stringResource(R.string.hint_close))
                return@Row
            }
            if (state.pill) {
                KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.hint_choose))
                KeyHint(stringResource(R.string.hint_back), stringResource(R.string.hint_tabs))
                return@Row
            }
            if (state.focusedRow != null) {
                val later = state.focusedCell?.let { it.start > state.now } == true
                KeyHint(stringResource(R.string.hint_ok), stringResource(if (later) R.string.hint_watch_channel else R.string.hint_watch))
                KeyHint(stringResource(R.string.hint_menu), stringResource(R.string.options_title))
            }
            KeyHint(stringResource(R.string.hint_back), stringResource(R.string.hint_tabs))
        }
    }
}

/** [content] laid out in [text]'s own direction (see Cell). */
@Composable
private fun OwnDirection(text: String, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalLayoutDirection provides if (ltr(text)) LayoutDirection.Ltr else LayoutDirection.Rtl, content = content)

/** Whether [text] reads left to right: by its first letter, Latin when it has none. */
private fun ltr(text: String): Boolean =
    text.firstOrNull { it.isLetter() }?.let { Character.getDirectionality(it) == Character.DIRECTIONALITY_LEFT_TO_RIGHT } ?: true
