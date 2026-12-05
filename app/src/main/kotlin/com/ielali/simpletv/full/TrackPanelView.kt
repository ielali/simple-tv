package com.ielali.simpletv.full

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalConfiguration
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
import com.ielali.simpletv.player.TrackPicker
import com.ielali.simpletv.tv.TrackKind
import com.ielali.simpletv.tv.TrackPanel
import com.ielali.simpletv.tv.TrackRow
import java.util.Locale

/**
 * The film player's subtitles and soundtrack panel (M5 slice 5b, plan Q6): solid, on the end side of
 * the picture, which keeps playing beside it (ADR-036: nothing see-through over video). It only draws
 * [TrackPanel]; keys go to FilmPlayerController, a touch on a line to [tap].
 */
@Composable
fun TrackPanelView(panel: TrackPanel, tap: (Int) -> Unit) {
    val title = stringResource(R.string.tracks_title)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
        Row(Modifier.fillMaxHeight().width(380.dp).background(TellyColors.Dialog).semantics { paneTitle = title }) {
            Box(Modifier.fillMaxHeight().width(1.dp).background(TellyColors.Line))
            Column(Modifier.weight(1f).fillMaxHeight().padding(start = 28.dp, end = TellyDimens.SafeSideH, top = TellyDimens.SafeSideV + 8.dp, bottom = TellyDimens.SafeSideV)) {
                Text(title, color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.Bold, maxLines = 2)
                // A file with many subtitles scrolls; the focused line is brought into view.
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    panel.rows.forEachIndexed { i, row ->
                        if (i == 0 || panel.rows[i - 1].kind != row.kind) {
                            Text(
                                stringResource(if (row.kind == TrackKind.SUBTITLES) R.string.tracks_subtitles else R.string.tracks_soundtrack),
                                color = TellyColors.Muted, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = if (i == 0) 10.dp else 14.dp),
                            )
                        }
                        TrackLine(row, focused = i == panel.focus) { tap(i) }
                    }
                    if (panel.rows.none { it.kind == TrackKind.SOUNDTRACK }) {
                        Text(stringResource(R.string.tracks_one_sound), color = TellyColors.Muted, fontSize = captionSize(), modifier = Modifier.padding(top = 10.dp))
                    }
                }
                Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.hint_choose))
                    KeyHint(stringResource(R.string.hint_back), stringResource(R.string.hint_close))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackLine(row: TrackRow, focused: Boolean, onClick: () -> Unit) {
    val ink = if (focused) TellyColors.TextOnFocus else TellyColors.Text
    val seen = remember { BringIntoViewRequester() }
    LaunchedEffect(focused) { if (focused) seen.bringIntoView() }
    Row(
        Modifier.fillMaxWidth().bringIntoViewRequester(seen).heightIn(min = 52.dp).scale(if (focused) TellyDimens.FocusScale else 1f)
            .background(if (focused) TellyColors.Text else TellyColors.Card, RoundedCornerShape(TellyDimens.RadiusCard))
            .semantics(mergeDescendants = true) { role = Role.RadioButton; selected = row.chosen; onClick { onClick(); true } }
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(trackName(row), color = ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (row.chosen) Icon(Icons.Filled.Check, contentDescription = null, tint = if (focused) TellyColors.TextOnFocus else TellyColors.Sky, modifier = Modifier.size(28.dp))
    }
}

/** "Off", "On", or the language in the TV's own language ("English", "العربية" in Arabic: "الإنجليزية"). */
@Composable
private fun trackName(row: TrackRow): String = when (val code = row.language) {
    null -> stringResource(R.string.tracks_off)
    TrackPicker.ANY -> stringResource(R.string.tracks_on)
    else -> languageName(code, LocalConfiguration.current.locales[0])
}

internal fun languageName(code: String, inLocale: Locale): String {
    val name = Locale.forLanguageTag(code).getDisplayLanguage(inLocale)
    if (name.isBlank() || name.equals(code, ignoreCase = true)) return code.uppercase(Locale.ROOT)
    return name.replaceFirstChar { if (it.isLowerCase()) it.titlecase(inLocale) else it.toString() }
}
