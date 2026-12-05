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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.ielali.simpletv.R
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.full.theme.TellyDimens
import com.ielali.simpletv.full.theme.TellyType
import com.ielali.simpletv.tv.KeyKind
import com.ielali.simpletv.tv.KeyLayout
import com.ielali.simpletv.tv.LiveChannel
import com.ielali.simpletv.tv.SearchArea
import com.ielali.simpletv.tv.SearchController
import com.ielali.simpletv.tv.SearchHit
import com.ielali.simpletv.tv.SearchKey
import com.ielali.simpletv.tv.SearchKeys
import com.ielali.simpletv.tv.SearchPhase
import com.ielali.simpletv.tv.SearchState

/**
 * Search (M4, boards Search and Search-AR): what is typed, the key grid on the start side, the
 * filters and results on the end side. It only draws [SearchState]; keys go to SearchController.
 * [active]: focus is in Search, not on the tab row.
 */
/** What a touch (or TalkBack's activate) on Search does: a grid key by row and index, a filter, a result. */
class SearchTaps(
    val key: (Int, Int) -> Unit = { _, _ -> },
    val filter: (Int) -> Unit = {},
    val result: (Int) -> Unit = {},
)

@Composable
fun SearchView(state: SearchState, active: Boolean, taps: SearchTaps = SearchTaps()) {
    Column(Modifier.fillMaxSize()) {
        Field(state.query)
        Spacer(Modifier.height(14.dp))
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            KeyGrid(state, active && state.area == SearchArea.KEYS, taps.key)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Filters(state, active && state.area == SearchArea.FILTERS, taps.filter)
                Results(state, active && state.area == SearchArea.RESULTS, taps.result)
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            // OK plays a channel; a film opens its details. A series opens in a later update
            // (M5 slice 4): until then OK only says so, and no hint promises more.
            val ok = when {
                state.area != SearchArea.RESULTS -> R.string.hint_type
                else -> when (state.results.getOrNull(state.result)?.type) {
                    CatalogType.LIVE -> R.string.hint_watch
                    CatalogType.FILM -> R.string.hint_open
                    else -> null
                }
            }
            ok?.let { KeyHint(stringResource(R.string.hint_ok), stringResource(it)) }
            KeyHint(stringResource(R.string.hint_back), stringResource(R.string.hint_close))
            if (state.later) {
                Spacer(Modifier.weight(1f))
                Text(
                    stringResource(R.string.search_later), color = TellyColors.Text, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.background(TellyColors.Dialog, RoundedCornerShape(999.dp)).border(1.dp, TellyColors.Line, RoundedCornerShape(999.dp))
                        .padding(horizontal = 18.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun Field(query: String) {
    val hint = stringResource(R.string.search_field_hint)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).background(TellyColors.Card, RoundedCornerShape(TellyDimens.RadiusCard))
            .border(1.dp, TellyColors.Line, RoundedCornerShape(TellyDimens.RadiusCard)).padding(horizontal = 16.dp)
            .semantics { contentDescription = hint },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = TellyColors.Muted, modifier = Modifier.size(24.dp))
        if (query.isEmpty()) {
            Text(hint, color = TellyColors.Muted, fontSize = TellyType.Section, fontWeight = FontWeight.Medium, maxLines = 1)
        } else {
            Text(query, color = TellyColors.Text, fontSize = TellyType.Section, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        }
        // The caret.
        Box(Modifier.width(2.dp).height(26.dp).background(TellyColors.Text))
    }
}

@Composable
private fun KeyGrid(state: SearchState, active: Boolean, tap: (Int, Int) -> Unit) {
    // Digits keep their order in Arabic (HANDOVER: number pads do not mirror); letters follow the screen.
    val direction = if (state.layout == KeyLayout.DIGITS) LayoutDirection.Ltr else LocalLayoutDirection.current
    CompositionLocalProvider(LocalLayoutDirection provides direction) { KeyRows(state, active, tap) }
}

@Composable
private fun KeyRows(state: SearchState, active: Boolean, tap: (Int, Int) -> Unit) {
    Column(Modifier.width(372.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        state.rows.forEachIndexed { r, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEachIndexed { k, key ->
                    // Each key takes its span of the seven columns, gaps included.
                    val width = (372f - 6f * (SearchKeys.COLUMNS - 1)) / SearchKeys.COLUMNS * key.span + 6f * (key.span - 1)
                    GridKey(key, state.letters, focused = active && state.row == r && state.key == k, Modifier.width(width.dp)) { tap(r, k) }
                }
            }
        }
    }
}

@Composable
private fun GridKey(key: SearchKey, letters: KeyLayout, focused: Boolean, modifier: Modifier, onTap: () -> Unit) {
    val ink = if (focused) TellyColors.TextOnFocus else TellyColors.Text
    val desc = when (key.kind) {
        KeyKind.DELETE -> stringResource(R.string.pin_delete)
        KeyKind.ARABIC -> stringResource(R.string.search_to_arabic_desc)
        KeyKind.LATIN -> stringResource(R.string.search_to_latin_desc)
        KeyKind.DIGITS -> stringResource(R.string.search_to_digits_desc)
        KeyKind.LETTERS -> stringResource(if (letters == KeyLayout.ARABIC) R.string.search_to_arabic_desc else R.string.search_to_latin_desc)
        else -> null
    }
    Box(
        modifier.heightIn(min = 44.dp).scale(if (focused) TellyDimens.FocusScale else 1f)
            .background(if (focused) TellyColors.Text else TellyColors.Card, RoundedCornerShape(12.dp))
            .semantics { role = Role.Button; onClick { onTap(); true }; if (desc != null) contentDescription = desc },
        contentAlignment = Alignment.Center,
    ) {
        when (key.kind) {
            KeyKind.DELETE -> Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
            else -> Text(
                when (key.kind) {
                    KeyKind.CHAR -> key.text
                    KeyKind.SPACE -> stringResource(R.string.search_space)
                    KeyKind.DIGITS -> stringResource(R.string.search_to_digits)
                    KeyKind.ARABIC -> stringResource(R.string.search_to_arabic)
                    KeyKind.LATIN -> stringResource(R.string.search_to_latin)
                    KeyKind.LETTERS -> stringResource(if (letters == KeyLayout.ARABIC) R.string.search_letters_arabic else R.string.search_letters_latin)
                    KeyKind.DELETE -> ""
                },
                color = ink, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold, maxLines = 1,
            )
        }
    }
}

@Composable
private fun Filters(state: SearchState, active: Boolean, tap: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SearchController.FILTERS.forEachIndexed { i, type ->
            val focused = active && state.filterFocus == i
            val selected = state.filter == i
            val label = when (type) {
                null -> stringResource(R.string.search_all)
                CatalogType.LIVE -> stringResource(R.string.search_live)
                CatalogType.FILM -> stringResource(R.string.search_films)
                CatalogType.SERIES -> stringResource(R.string.search_series)
            }
            // Once a search is done every filter says how many it holds, All the total and none 0.
            val count = if (state.phase != SearchPhase.DONE) null else if (type == null) state.counts.values.sum() else state.counts[type] ?: 0
            Text(
                if (count != null) "$label $count" else label,
                color = if (focused) TellyColors.TextOnFocus else TellyColors.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                modifier = Modifier.scale(if (focused) TellyDimens.FocusScale else 1f)
                    .background(if (focused) TellyColors.Text else if (selected) TellyColors.Selected else TellyColors.Card, RoundedCornerShape(999.dp))
                    .semantics { role = Role.Tab; this.selected = selected; onClick { tap(i); true } }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun Results(state: SearchState, active: Boolean, tap: (Int) -> Unit) {
    val message = when {
        state.phase == SearchPhase.SHORT -> R.string.search_short
        state.phase == SearchPhase.FAILED -> R.string.search_failed
        state.results.isEmpty() && state.phase == SearchPhase.SEARCHING -> R.string.search_searching
        state.results.isEmpty() -> R.string.search_none
        else -> null
    }
    if (message != null) {
        Text(stringResource(message), color = TellyColors.Muted, fontSize = TellyType.Body, modifier = Modifier.padding(top = 12.dp))
        return
    }
    // The window shares the height left among VISIBLE equal slots, so every row the controller can
    // focus is on screen whatever the language's line heights.
    val shown = state.results.drop(state.firstResult).take(SearchController.VISIBLE)
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(SearchController.VISIBLE) { i ->
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                shown.getOrNull(i)?.let { ResultRow(it, focused = active && state.firstResult + i == state.result) { tap(state.firstResult + i) } }
            }
        }
    }
}

/** A result row's two lines without the fonts' own padding, so both fit a slot in Arabic too. */
private val Tight = TextStyle(
    lineHeight = 1.25.em,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
    platformStyle = PlatformTextStyle(includeFontPadding = false),
)

@Composable
private fun ResultRow(hit: SearchHit, focused: Boolean, onTap: () -> Unit) {
    val shape = RoundedCornerShape(TellyDimens.RadiusCard)
    val ink = if (focused) TellyColors.TextOnFocus else TellyColors.Text
    val muted = if (focused) TellyColors.TextOnFocusMuted else TellyColors.Muted
    Row(
        Modifier.fillMaxSize().scale(if (focused) TellyDimens.FocusScale else 1f)
            .background(if (focused) TellyColors.Text else TellyColors.Card, shape)
            .semantics(mergeDescendants = true) { role = Role.Button; onClick { onTap(); true } }
            .padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (hit.type) {
            CatalogType.LIVE -> LogoTile(LiveChannel(hit.key, hit.name, logo = hit.logo), 36.dp)
            // The boards' marks: a square on gold for a film, a diamond on violet for a series.
            else -> Box(Modifier.size(36.dp).background(if (hit.type == CatalogType.FILM) TellyColors.Gold else TellyColors.Violet, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(16.dp).rotate(if (hit.type == CatalogType.SERIES) 45f else 0f)
                        .background(TellyColors.Ground, RoundedCornerShape(if (hit.type == CatalogType.SERIES) 3.dp else 4.dp)),
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(hit.name, color = ink, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, style = Tight, modifier = Modifier.weight(1f, fill = false))
                hit.chips.forEach { Chip(it, focused) }
            }
            Text(
                when (hit.type) {
                    CatalogType.LIVE -> stringResource(R.string.search_kind_live)
                    CatalogType.FILM -> hit.year?.let { stringResource(R.string.search_kind_film_year, it) } ?: stringResource(R.string.search_kind_film)
                    CatalogType.SERIES -> hit.year?.let { stringResource(R.string.search_kind_series_year, it) } ?: stringResource(R.string.search_kind_series)
                },
                color = muted, fontSize = captionSize(), maxLines = 1, style = Tight,
            )
        }
        if (hit.type == CatalogType.LIVE) Pill(stringResource(R.string.live_badge), TellyColors.Mint, TellyColors.MintInk, small = true)
        // How much of a film was watched (slice 3, board Search).
        hit.percent?.let { Text(stringResource(R.string.film_watched_percent, it.toString()), color = muted, fontSize = captionSize(), maxLines = 1, style = Tight) }
    }
}
