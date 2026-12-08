package com.ielali.simpletv.full

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.ielali.simpletv.R
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.full.theme.TellyDimens
import com.ielali.simpletv.full.theme.TellyType
import com.ielali.simpletv.tv.ChannelOption
import com.ielali.simpletv.tv.MineEditState
import com.ielali.simpletv.tv.MineEditor
import com.ielali.simpletv.tv.OptionsDialog
import com.ielali.simpletv.tv.Reorder

/** My channels' editing over Full mode's screens (M4 slice 1): the options dialog or the reorder list. */
@Composable
fun MineEditView(state: MineEditState, choose: (Int) -> Unit) {
    state.options?.let { OptionsView(it, choose) }
    state.reorder?.let { ReorderView(it) }
}

/** Boards Options and Mine-options: a solid dialog over a solid ground (nothing see-through, ADR-036). */
@Composable
private fun OptionsView(o: OptionsDialog, choose: (Int) -> Unit) {
    val title = stringResource(R.string.options_title)
    Box(Modifier.fillMaxSize().background(TellyColors.Scrim), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(440.dp).background(TellyColors.Dialog, RoundedCornerShape(TellyDimens.RadiusDialog))
                .border(1.dp, TellyColors.Line, RoundedCornerShape(TellyDimens.RadiusDialog))
                .semantics { paneTitle = title }
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LogoTile(o.channel, 48.dp)
                Column {
                    Text(o.channel.name, color = TellyColors.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (o.channel.chips.isNotEmpty()) {
                        Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) { o.channel.chips.forEach { Chip(it, focused = false) } }
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                o.items.forEachIndexed { i, item -> OptionRow(o, item, focused = i == o.focus) { choose(i) } }
            }
        }
        Hints(Modifier.align(Alignment.BottomStart).padding(start = TellyDimens.SafeSideH, bottom = TellyDimens.SafeSideV), stringResource(R.string.hint_ok) to stringResource(R.string.hint_choose), stringResource(R.string.hint_back) to stringResource(R.string.hint_close))
    }
}

@Composable
private fun OptionRow(o: OptionsDialog, item: ChannelOption, focused: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(TellyDimens.RadiusCard)
    val ink = if (focused) TellyColors.TextOnFocus else TellyColors.Text
    val muted = if (focused) TellyColors.TextOnFocusMuted else TellyColors.Muted
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).scale(if (focused) TellyDimens.FocusScale else 1f)
            .background(if (focused) TellyColors.Text else TellyColors.Card, shape)
            .semantics(mergeDescendants = true) { role = Role.Button; onClick { onClick(); true } }
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Channel numbers stay in ASCII digits, as on the remote and the gold pills (handover section 6).
        Column(Modifier.weight(1f)) {
            Text(stringResource(optionLabel(item)), color = ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            when (item) {
                ChannelOption.ADD -> Text(stringResource(R.string.option_becomes, o.nextNumber.toString()), color = muted, fontSize = captionSize())
                ChannelOption.MOVE -> o.number?.let { Text(stringResource(R.string.option_now, it.toString()), color = muted, fontSize = captionSize()) }
                else -> Unit
            }
        }
        // Gold is "your place": the number the channel will have.
        if (item == ChannelOption.ADD) Pill(o.nextNumber.toString(), TellyColors.Gold, TellyColors.Ground, ltr = true)
    }
}

internal fun optionLabel(item: ChannelOption) = when (item) {
    ChannelOption.WATCH -> R.string.option_watch
    ChannelOption.ADD -> R.string.option_add
    ChannelOption.MOVE -> R.string.option_move
    ChannelOption.REMOVE -> R.string.option_remove
    ChannelOption.GUIDE -> R.string.option_guide
    ChannelOption.LIST -> R.string.option_channel_list
}

/** Board Mine-reorder: the whole screen, the moving row white and lifted with its arrows. */
@Composable
private fun ReorderView(r: Reorder) {
    Box(Modifier.fillMaxSize().background(TellyColors.Ground)) {
        Column(Modifier.fillMaxSize().padding(vertical = TellyDimens.SafeSideV).padding(start = TellyDimens.SafeSideH, end = TellyDimens.SafeSideH)) {
            Text(stringResource(R.string.my_channels), color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.SemiBold)
            Text(
                stringResource(R.string.reorder_moving, r.rows[r.moving].name), color = TellyColors.Muted, fontSize = 20.sp,
                modifier = Modifier.padding(top = 10.dp),
            )
            Column(Modifier.padding(top = 14.dp).width(560.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val last = (r.first + MineEditor.VISIBLE_ROWS).coerceAtMost(r.rows.size)
                for (i in r.first until last) ReorderRow(r, i)
            }
            Spacer(Modifier.weight(1f))
            Hints(
                Modifier,
                stringResource(R.string.hint_up_down) to stringResource(R.string.hint_move),
                stringResource(R.string.hint_ok) to stringResource(R.string.hint_done),
                stringResource(R.string.hint_back) to stringResource(R.string.hint_cancel),
            )
        }
    }
}

@Composable
private fun ReorderRow(r: Reorder, i: Int) {
    val ch = r.rows[i]
    val moving = i == r.moving
    val shape = RoundedCornerShape(TellyDimens.RadiusCard)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).scale(if (moving) TellyDimens.FocusScale else 1f)
            .background(if (moving) TellyColors.Text else TellyColors.Card, shape)
            .semantics(mergeDescendants = true) { selected = moving }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        r.numbers.getOrNull(i)?.let { Pill(it.toString(), TellyColors.Gold, TellyColors.Ground, ltr = true, small = true) }
        LogoTile(ch, 36.dp)
        Text(
            ch.name, color = if (moving) TellyColors.TextOnFocus else TellyColors.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        if (moving) {
            Column {
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null, tint = TellyColors.TextOnFocus, modifier = Modifier.size(18.dp))
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = TellyColors.TextOnFocus, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** The key hints along the bottom; [modifier] places them (a dialog's sit in the screen's safe corner). */
@Composable
private fun Hints(modifier: Modifier, vararg hints: Pair<String, String>) {
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        hints.forEach { (key, what) -> KeyHint(key, what) }
    }
}
