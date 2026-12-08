package com.ielali.simpletv.full

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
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
import com.ielali.simpletv.tv.CategoryKind
import com.ielali.simpletv.tv.LiveCategory
import com.ielali.simpletv.tv.LiveChannel
import com.ielali.simpletv.tv.MiniList

/**
 * The panel's width: full screen's own text moves beside it while it is open (A2), and YouTube's
 * player shrinks by it rather than be covered (M7b slice 4).
 */
internal val MiniListWidth = 380.dp

/**
 * Board Mini-list (M7b slice 3): the list the channel plays from, a solid panel on the start side
 * over the video, which plays on beside it (ADR-036: nothing see-through over video). It mirrors in
 * Arabic with the layout. [tap]: a touch or TalkBack's activate on a row, by its place in the list.
 */
@Composable
fun MiniListView(l: MiniList, tap: (Int) -> Unit) {
    // While the list is checked (F4), no name: a category hidden meanwhile is never named.
    val title = if (l.checking) "" else listTitle(l.place.category)
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxHeight().width(MiniListWidth).align(Alignment.CenterStart).background(TellyColors.Ground)) {
            Column(
                Modifier.weight(1f).fillMaxHeight().semantics { paneTitle = title }
                    .padding(start = TellyDimens.SafeSideH, end = 20.dp, top = TellyDimens.SafeSideV, bottom = TellyDimens.SafeSideV),
            ) {
                Text(title, color = TellyColors.Text, fontSize = TellyType.Section, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    l.rows.forEachIndexed { i, ch ->
                        val at = l.first + i
                        ListRow(ch, focused = at == l.focus, playing = ch?.key == l.playing) { tap(at) }
                    }
                }
                Spacer(Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.hint_watch))
                    KeyHint(stringResource(R.string.hint_back), stringResource(R.string.hint_close))
                }
            }
            // The panel's edge toward the video.
            Box(Modifier.width(1.dp).fillMaxHeight().background(TellyColors.Line))
        }
    }
}

/** A row: the number (My channels' gold, or the provider's), the logo and the name. Null while read. */
@Composable
private fun ListRow(ch: LiveChannel?, focused: Boolean, playing: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(TellyDimens.RadiusCard)
    val ink = if (focused) TellyColors.TextOnFocus else TellyColors.Text
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).scale(if (focused) TellyDimens.FocusScale else 1f)
            .background(if (focused) TellyColors.Text else TellyColors.Card, shape)
            .semantics(mergeDescendants = true) { role = Role.Button; onClick { onClick(); true } }
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (ch == null) return@Row
        ch.number?.let { Pill(it.toString(), TellyColors.Gold, TellyColors.Ground, ltr = true, small = true) }
        if (ch.number == null) ProviderNumber(ch.providerNumber, focused = focused)
        LogoTile(ch, 32.dp)
        Text(
            ch.name, color = ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        // The channel on screen now, in mint as "on now" (handover section 4).
        if (playing && !focused) Box(Modifier.size(10.dp).background(TellyColors.Mint, RoundedCornerShape(999.dp)))
    }
}

@Composable
private fun listTitle(c: LiveCategory): String = when {
    c.kind == CategoryKind.MINE -> stringResource(R.string.my_channels)
    c.kind == CategoryKind.YOUTUBE -> stringResource(R.string.channel_list_kind_youtube)
    c.kind == CategoryKind.SEARCH -> stringResource(R.string.mini_list_search, c.name)
    c.kind == CategoryKind.GROUP && c.id.isEmpty() -> stringResource(R.string.no_category)
    else -> c.name
}
