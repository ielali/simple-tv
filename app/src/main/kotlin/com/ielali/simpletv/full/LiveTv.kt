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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.ielali.simpletv.R
import com.ielali.simpletv.data.NowNext
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.full.theme.TellyDimens
import com.ielali.simpletv.full.theme.TellyType
import com.ielali.simpletv.player.PlaybackState
import com.ielali.simpletv.tv.Browse
import com.ielali.simpletv.tv.CategoryKind
import com.ielali.simpletv.tv.ChannelOption
import com.ielali.simpletv.tv.LiveCategory
import com.ielali.simpletv.tv.LiveChannel
import com.ielali.simpletv.tv.LiveColumn
import com.ielali.simpletv.tv.LiveController
import com.ielali.simpletv.tv.LiveScreen
import com.ielali.simpletv.tv.LiveSource
import com.ielali.simpletv.tv.LiveState
import com.ielali.simpletv.tv.SourceKind
import com.ielali.simpletv.tv.EndedButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What a tap or TalkBack's activate does on Live TV; each also puts focus in Live TV's content. */
class LiveActions(
    val home: (Int) -> Unit = {},
    val source: (Int) -> Unit = {},
    val category: (Int) -> Unit = {},
    val channel: (Int) -> Unit = {},
    val editFilter: () -> Unit = {},
    val filter: (String) -> Unit = {},
    /** What the filter's field holds as it is typed; BACK applies it. */
    val typing: (String) -> Unit = {},
    /** The hero's button at this index (Watch, Add). */
    val hero: (Int) -> Unit = {},
    /** The offline bar's Try again (board Sources-offline). */
    val retry: () -> Unit = {},
    /** State-expired's buttons. */
    val ended: (EndedButton) -> Unit = {},
    /** State-empty's Back to categories. */
    val emptyBack: () -> Unit = {},
)

/**
 * Live TV (M3 slice 4, boards B-Hero, Empty-mine, Sources, Categories). Draws [LiveController]'s
 * state; [video] is the player's surface for the window on Home. [nowNext] reads the guide for a
 * My channels entry.
 */
@Composable
fun LiveTv(
    state: LiveState,
    playback: PlaybackState,
    nowNext: (LiveChannel?) -> NowNext?,
    actions: LiveActions,
    noSignal: Boolean = false,
    /** While the filter is typed: the QR code that lets a phone type it instead (F1, M7); null for none. */
    filterPhone: PhoneLink? = null,
    video: @Composable () -> Unit,
) {
    when (state.screen) {
        // With nothing in My channels but a channel playing from Browse, Home keeps its window.
        LiveScreen.HOME -> if (state.mine.isEmpty() && state.playing == null) EmptyMine(state, actions)
            else Home(state, if (noSignal) PlaybackState.ERROR else playback, nowNext, actions, video)
        LiveScreen.SOURCES -> Sources(state, actions)
        LiveScreen.CATEGORIES -> state.browse?.let { Categories(it, state, actions, filterPhone) }
        LiveScreen.ENDED -> state.ended?.let { EndedSource(state, it, actions) }
    }
}

// Home

@Composable
private fun Home(state: LiveState, playback: PlaybackState, nowNext: (LiveChannel?) -> NowNext?, actions: LiveActions, video: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f).padding(end = TellyDimens.GapL)) {
                Hero(state.hero, nowNext(state.hero), Modifier)
                HeroButtons(state, actions)
            }
            VideoWindow(state.playing, playback, video)
        }
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.my_channels), color = TellyColors.Text, fontSize = TellyType.Section, fontWeight = FontWeight.SemiBold)
            Text(pluralStringResource(R.plurals.live_channels, state.mine.size, state.mine.size), color = TellyColors.Muted, fontSize = 18.sp)
        }
        MineRow(state, actions)
        Hints(if (state.onBrowseCard) R.string.hint_open else R.string.hint_watch, menu = !state.onBrowseCard && state.heroFocus == null)
    }
}

@Composable
private fun Hero(ch: LiveChannel?, guide: NowNext?, modifier: Modifier) {
    Column(modifier) {
        if (ch == null) return@Column
        val now = guide?.now
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ch.number?.let { Pill(it.toString(), TellyColors.Gold, TellyColors.Ground, ltr = true) }
            if (ch.number == null) ProviderNumber(ch.providerNumber, small = false)
            if (now != null) Pill(stringResource(R.string.live_badge), TellyColors.Mint, TellyColors.MintInk)
            if (now != null) Text(ch.name, color = Color(0xFFD9DFEB), fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(
            now?.title ?: ch.name, color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp),
        )
        if (now != null) {
            val nowMs = System.currentTimeMillis()
            val span = (now.stop - now.start).coerceAtLeast(1)
            val through = ((nowMs - now.start) * 100 / span).toInt().coerceIn(0, 100)
            val parts = listOfNotNull(
                stringResource(R.string.live_times, clock(now.start), clock(now.stop)),
                now.category?.takeIf { it.isNotBlank() },
                stringResource(R.string.live_through, through),
            )
            Text(parts.joinToString(" · "), color = Color(0xFFC9D1E0), fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Box(Modifier.padding(top = 10.dp).width(360.dp).height(6.dp).background(TellyColors.Line, RoundedCornerShape(999.dp))) {
                Box(Modifier.fillMaxWidth(through / 100f).height(6.dp).background(TellyColors.Sky, RoundedCornerShape(999.dp)))
            }
        } else if (ch.chips.isNotEmpty()) {
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) { ch.chips.forEach { Chip(it, focused = false) } }
        }
        guide?.next?.let { next ->
            Text(
                stringResource(R.string.live_next, next.title, clock(next.start)), color = Color(0xFFC9D1E0), fontSize = 18.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/**
 * The hero's buttons (board B-Hero, M4): Watch, the main action in blue, and Add to My channels while
 * what plays is not in it. Focus reaches them with UP from My channels.
 */
@Composable
private fun HeroButtons(state: LiveState, actions: LiveActions) {
    val buttons = state.heroButtons
    if (buttons.isEmpty()) return
    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        buttons.forEachIndexed { i, b ->
            val focused = state.active && state.heroFocus == i
            val shape = RoundedCornerShape(999.dp)
            val main = b == ChannelOption.WATCH
            Box(
                Modifier.heightIn(min = 48.dp).scale(if (focused) TellyDimens.FocusScale else 1f)
                    .background(if (focused) TellyColors.Text else if (main) TellyColors.Primary else Color.Transparent, shape)
                    .then(if (focused || main) Modifier else Modifier.border(2.dp, TellyColors.LineDashed, shape))
                    .semantics { role = Role.Button; onClick { actions.hero(i); true } }
                    .padding(horizontal = if (main) 28.dp else 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(optionLabel(b)), fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold,
                    color = if (focused) TellyColors.TextOnFocus else if (main) TellyColors.OnPrimary else TellyColors.Text,
                )
            }
        }
    }
}

/**
 * The video window (ADR-036): video in its own 384×216 dp window, nothing drawn over it. While a
 * channel tunes or has no signal there is no picture, so the window says so on a solid fill (A2).
 */
@Composable
private fun VideoWindow(playing: LiveChannel?, playback: PlaybackState, video: @Composable () -> Unit) {
    val shape = RoundedCornerShape(TellyDimens.RadiusCard)
    Box(
        Modifier.size(384.dp, 216.dp).clip(shape).background(Color.Black).border(1.dp, TellyColors.Line, shape),
        contentAlignment = Alignment.Center,
    ) {
        when {
            playing == null -> Unit
            playing.youtube && playback != PlaybackState.ERROR -> LogoTile(playing, 96.dp)
            // A film or series channel plays full screen only (Q9): its tile, never the stream still in the engine.
            playing.queue -> LogoTile(playing, 96.dp)
            else -> {
                video()
                when (playback) {
                    PlaybackState.ERROR -> Box(Modifier.fillMaxSize().background(TellyColors.Dialog), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.no_signal), color = TellyColors.Text, fontSize = TellyType.Section, fontWeight = FontWeight.SemiBold)
                    }
                    PlaybackState.TUNING, PlaybackState.IDLE -> Box(Modifier.fillMaxSize().background(TellyColors.Dialog), contentAlignment = Alignment.Center) {
                        LogoTile(playing, 72.dp)
                    }
                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun MineRow(state: LiveState, actions: LiveActions) {
    val row = rememberLazyListState()
    val focus = state.homeFocus
    LaunchedEffect(focus, state.mine.size) {
        val visible = row.layoutInfo.visibleItemsInfo
        val firstFull = visible.firstOrNull { it.offset >= 0 }?.index ?: 0
        val lastFull = visible.lastOrNull { it.offset + it.size <= row.layoutInfo.viewportEndOffset }?.index ?: 0
        if (focus < firstFull || focus > lastFull) row.scrollToItem((focus - 2).coerceAtLeast(0))
    }
    LazyRow(
        state = row, horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
    ) {
        itemsIndexed(state.mine, key = { _, ch -> ch.key }) { i, ch ->
            MineCard(ch, focused = state.active && state.heroFocus == null && focus == i, playing = state.playing?.key == ch.key) { actions.home(i) }
        }
        item(key = "browse") {
            BrowseCard(focused = state.active && state.heroFocus == null && state.onBrowseCard) { actions.home(state.mine.size) }
        }
    }
}

@Composable
private fun MineCard(ch: LiveChannel, focused: Boolean, playing: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(TellyDimens.RadiusCard)
    Column(
        Modifier.padding(4.dp).width(128.dp).scale(if (focused) TellyDimens.FocusScale else 1f)
            .background(if (focused) TellyColors.Text else Color.Transparent, shape)
            .semantics { role = Role.Button; selected = playing; onClick { onClick(); true } }
            .padding(6.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(60.dp)) {
            LogoTile(ch, 60.dp, fill = true)
            ch.number?.let { Pill(it.toString(), TellyColors.Gold, TellyColors.Ground, ltr = true, small = true, modifier = Modifier.padding(6.dp)) }
        }
        Text(
            ch.name, color = if (focused) TellyColors.TextOnFocus else TellyColors.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** At the row's end: Sources, or a lone source's categories. */
@Composable
private fun BrowseCard(focused: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(TellyDimens.RadiusCard)
    Column(
        Modifier.padding(4.dp).width(128.dp).heightIn(min = 96.dp).scale(if (focused) TellyDimens.FocusScale else 1f)
            .background(if (focused) TellyColors.Text else Color.Transparent, shape)
            .then(if (focused) Modifier else Modifier.border(2.dp, TellyColors.LineDashed, shape))
            .semantics { role = Role.Button; onClick { onClick(); true } }
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val ink = if (focused) TellyColors.TextOnFocus else TellyColors.Text
        Icon(Icons.Filled.Search, contentDescription = null, tint = ink, modifier = Modifier.size(28.dp))
        Text(stringResource(R.string.browse_categories), color = ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Board Empty-mine: My channels has nothing yet, so Browse categories has the focus. */
@Composable
private fun EmptyMine(state: LiveState, actions: LiveActions) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.widthIn(max = 620.dp).padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.my_channels_empty), color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.my_channels_empty_hint), color = Color(0xFFD9DFEB), fontSize = TellyType.Body)
            // The slot the first channel added will fill, with the number it will get.
            Row(
                Modifier.width(360.dp).heightIn(min = 64.dp).border(2.dp, TellyColors.LineDashed, RoundedCornerShape(TellyDimens.RadiusCard))
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Pill("1", TellyColors.Gold, TellyColors.Ground, ltr = true)
                Text(stringResource(R.string.my_channels_add_slot), color = TellyColors.Text, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold)
            }
            TellySurface(
                focused = state.active, selected = !state.active,
                modifier = Modifier.padding(top = 8.dp).heightIn(min = 52.dp)
                    .semantics { role = Role.Button; onClick { actions.home(0); true } },
            ) { ink ->
                Text(stringResource(R.string.browse_categories), color = ink, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 28.dp))
            }
        }
        Spacer(Modifier.weight(1f))
        Hints(R.string.hint_open)
    }
}

// Sources

@Composable
private fun Sources(state: LiveState, actions: LiveActions) {
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 6.dp)) {
            Text(stringResource(R.string.tab_live), color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.choose_a_source), color = TellyColors.Muted, fontSize = TellyType.Body)
        }
        val row = rememberLazyListState()
        LaunchedEffect(state.sourceFocus) { if (state.sourceFocus > 2) row.scrollToItem(state.sourceFocus - 2) else row.scrollToItem(0) }
        LazyRow(state = row, horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 22.dp)) {
            itemsIndexed(state.sources, key = { _, s -> s.id }) { i, s ->
                SourceCard(s, state.mine, focused = state.active && state.focusedCard == i) { actions.source(i) }
            }
        }
        state.offlineBar?.let { s ->
            OfflineBar(
                sourceName(s), s.problem!!, focused = state.active && state.sourceRetry, retrying = s.id in state.retrying,
                onTry = actions.retry,
            )
        }
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Hints fill what is left, ending at the far side.
            if (state.sources.any { it.hidden }) HiddenNote()
            // On Try again, BACK returns to the card above it: only OK is hinted.
            if (state.sourceRetry && state.offlineBar != null) Hints(R.string.hint_choose) else Hints(R.string.hint_open, back = R.string.hint_home)
        }
    }
}

/** Board State-expired: a subscription its provider has ended, opened from Sources or the Browse card. */
@Composable
private fun EndedSource(state: LiveState, source: LiveSource, actions: LiveActions) {
    Column(Modifier.fillMaxSize()) {
        Ended(
            sourceName(source), source.problem, focus = state.endedFocus.takeIf { state.active }, retrying = source.id in state.retrying,
            onTry = { actions.ended(EndedButton.TRY_AGAIN) }, onSubscriptions = { actions.ended(EndedButton.SUBSCRIPTIONS) },
        )
        Spacer(Modifier.weight(1f))
        Hints(R.string.hint_choose, back = if (state.endedViaSources) R.string.hint_sources else R.string.hint_home)
    }
}

@Composable
private fun SourceCard(s: LiveSource, mine: List<LiveChannel>, focused: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val ink = if (focused) TellyColors.TextOnFocus else TellyColors.Text
    val muted = if (focused) TellyColors.TextOnFocusMuted else TellyColors.Muted
    Column(
        Modifier.padding(6.dp).width(204.dp).height(216.dp).scale(if (focused) TellyDimens.FocusScale else 1f)
            .background(if (focused) TellyColors.Text else TellyColors.Card, shape)
            .then(
                when {
                    focused -> Modifier
                    s.kind == SourceKind.MINE -> Modifier.border(2.dp, TellyColors.Gold, shape)
                    else -> Modifier.border(1.dp, TellyColors.Line, shape)
                },
            )
            .semantics { role = Role.Button; onClick { onClick(); true } }
            .padding(16.dp),
    ) {
        Box(Modifier.size(56.dp).background(sourceColour(s.kind), RoundedCornerShape(10.dp)))
        Spacer(Modifier.weight(1f).heightIn(min = 12.dp))
        Text(
            sourceName(s),
            color = ink, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        // A subscription in trouble says what and when it last updated, in place of its counts (board Sources-offline).
        s.problem?.let { p ->
            Text(problemLine(p), color = if (focused) TellyColors.TextOnFocusMuted else TellyColors.Alert, fontSize = 18.sp)
            Text(lastUpdate(p), color = muted, fontSize = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            return@Column
        }
        Text(pluralStringResource(R.plurals.live_channels, s.channels, s.channels), color = muted, fontSize = 18.sp)
        Text(
            when (s.kind) {
                SourceKind.MINE -> {
                    // My channels keep the numbers the household gave them, which need not start at 1.
                    val numbers = mine.mapNotNull { it.number }
                    if (numbers.isEmpty()) "" else stringResource(R.string.source_numbered, numbers.min(), numbers.max())
                }
                SourceKind.YOUTUBE -> stringResource(R.string.source_your_list)
                SourceKind.SUBSCRIPTION -> pluralStringResource(R.plurals.live_categories, s.categories, s.categories)
            },
            color = muted, fontSize = 18.sp,
        )
    }
}

private fun sourceColour(kind: SourceKind) = when (kind) {
    SourceKind.MINE -> TellyColors.Gold
    SourceKind.SUBSCRIPTION -> TellyColors.Sky
    SourceKind.YOUTUBE -> TellyColors.Violet
}

// Categories and channels

@Composable
private fun Categories(b: Browse, state: LiveState, actions: LiveActions, filterPhone: PhoneLink?) {
    // A subscription offline (as a lone one, opened from Home) has the offline bar under its lists, and
    // the lists draw fewer rows to make room for it. Focus on its Try again leaves the lists unfocused.
    val bar = state.categoriesBar
    val onBar = state.active && state.categoryRetry && bar != null
    val active = state.active && !onBar
    val fewer = if (bar != null) BAR_ROWS else 0
    val catVisible = LiveController.VISIBLE_CATEGORIES - fewer
    val catFirst = if (bar != null) LiveController.window(b.category, b.firstCategory, b.categories.size, catVisible) else b.firstCategory
    val chVisible = LiveController.VISIBLE_CHANNELS - fewer
    val chFirst = if (bar != null) LiveController.window(b.channel, b.firstChannel, b.total, chVisible) else b.firstChannel
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Pill(sourceName(b.source), sourceColour(b.source.kind), TellyColors.Ground)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = TellyColors.Muted)
            Text(
                b.open?.let { categoryName(it) }.orEmpty(), color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            FilterButton(b, focused = active && b.column == LiveColumn.FILTER, actions)
        }
        // While the filter is typed, its phone half sits under it at the end, above the keyboard.
        if (b.editingFilter) filterPhone?.let { phone ->
            Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Spacer(Modifier.weight(1f))
                PhonePanel(phone, qrSize = 110)
            }
        }
        Row(Modifier.padding(top = 12.dp).weight(1f), horizontalArrangement = Arrangement.spacedBy(TellyDimens.GapL)) {
            Column(Modifier.width(260.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val last = (catFirst + catVisible).coerceAtMost(b.categories.size)
                for (i in catFirst until last) {
                    CategoryRow(b.categories[i], focused = active && b.column == LiveColumn.CATEGORIES && b.category == i, selected = b.category == i) {
                        actions.category(i)
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (b.empty) {
                    EmptyCategory(b.open?.let { categoryName(it) }.orEmpty(), b.nextUpdate, focused = active && b.column == LiveColumn.CHANNELS, onBack = actions.emptyBack)
                } else if (b.listed && b.total == 0 && b.rows.isEmpty()) {
                    Text(stringResource(R.string.live_nothing), color = TellyColors.Muted, fontSize = TellyType.Body, modifier = Modifier.padding(14.dp))
                }
                b.rows.forEachIndexed { r, ch ->
                    val i = b.firstChannel + r
                    if (i >= chFirst && i < chFirst + chVisible) {
                        ChannelRow(ch, focused = active && b.column == LiveColumn.CHANNELS && b.channel == i) { actions.channel(i) }
                    }
                }
            }
        }
        bar?.problem?.let { p ->
            OfflineBar(
                sourceName(bar), p, focused = onBar, retrying = bar.id in state.retrying, onTry = actions.retry,
                modifier = Modifier.padding(top = 8.dp, bottom = 6.dp), withLastUpdate = true,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (b.source.hidden) HiddenNote()
            Spacer(Modifier.weight(1f))
            if (b.total > 0) {
                val from = b.firstChannel + 1
                val to = (b.firstChannel + b.rows.size).coerceAtLeast(from)
                Text(
                    stringResource(R.string.live_range, from, to, b.total), color = TellyColors.Muted, fontSize = captionSize(),
                    modifier = Modifier.padding(end = 20.dp),
                )
            }
            val onEmpty = b.empty && b.column == LiveColumn.CHANNELS
            KeyHint(
                stringResource(R.string.hint_ok),
                stringResource(if (onEmpty || onBar) R.string.hint_choose else if (b.column == LiveColumn.CHANNELS) R.string.hint_watch else R.string.hint_open),
            )
            if (onEmpty || onBar) {
                Spacer(Modifier.width(20.dp))
                KeyHint(stringResource(R.string.hint_back), stringResource(R.string.hint_categories))
            } else if (b.column == LiveColumn.CHANNELS) {
                Spacer(Modifier.width(20.dp))
                KeyHint(stringResource(R.string.hint_menu), stringResource(R.string.options_title))
            }
        }
    }
}

/** Rows each list gives up while the offline bar shows under them. */
private const val BAR_ROWS = 2

@Composable
private fun categoryName(c: LiveCategory): String = when {
    c.kind == CategoryKind.MINE -> stringResource(R.string.my_channels)
    c.kind == CategoryKind.YOUTUBE -> stringResource(R.string.channel_list_kind_youtube)
    c.kind == CategoryKind.GROUP && c.id.isEmpty() -> stringResource(R.string.no_category)
    else -> c.name
}

@Composable
private fun CategoryRow(c: LiveCategory, focused: Boolean, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val fill = when { focused -> TellyColors.Text; selected -> TellyColors.Selected; else -> TellyColors.Card }
    val ink = if (focused) TellyColors.TextOnFocus else TellyColors.Text
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).scale(if (focused) TellyDimens.FocusScale else 1f).background(fill, shape)
            .semantics(mergeDescendants = true) { role = Role.Button; this.selected = selected; onClick { onClick(); true } }
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(categoryName(c), color = ink, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(
            "%,d".format(Locale.ROOT, c.count), color = if (focused) TellyColors.TextOnFocusMuted else if (selected) Color(0xFFE6EEFF) else TellyColors.Muted,
            fontSize = 18.sp, style = TextStyle(textDirection = TextDirection.Ltr), modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun ChannelRow(ch: LiveChannel?, focused: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(TellyDimens.RadiusCard)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).scale(if (focused) TellyDimens.FocusScale else 1f)
            .background(if (focused) TellyColors.Text else TellyColors.Card, shape)
            .semantics(mergeDescendants = true) { role = Role.Button; onClick { onClick(); true } }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (ch == null) {
            Box(Modifier.size(36.dp).background(TellyColors.Line, RoundedCornerShape(10.dp)))
            return@Row
        }
        ch.number?.let { Pill(it.toString(), TellyColors.Gold, TellyColors.Ground, ltr = true, small = true) }
        if (ch.number == null) ProviderNumber(ch.providerNumber, focused)
        LogoTile(ch, 36.dp)
        Text(
            ch.name, color = if (focused) TellyColors.TextOnFocus else TellyColors.Text, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { ch.chips.forEach { Chip(it, focused) } }
    }
}

/**
 * The Filter button, or while typing the field the system keyboard fills (F1). Its QR code, under it,
 * lets a phone fill it (M7).
 */
@Composable
private fun FilterButton(b: Browse, focused: Boolean, actions: LiveActions) {
    if (b.editingFilter) {
        var text by remember { mutableStateOf(b.filter) }
        val focus = remember { FocusRequester() }
        val keyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(Unit) { focus.requestFocus(); keyboard?.show() }
        val label = stringResource(R.string.filter_field)
        BasicTextField(
            value = text, onValueChange = { text = it; actions.typing(it) }, singleLine = true,
            textStyle = TextStyle(color = TellyColors.TextOnFocus, fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
            cursorBrush = SolidColor(TellyColors.Ground),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { keyboard?.hide(); actions.filter(text) }),
            modifier = Modifier.width(260.dp).focusRequester(focus).semantics { contentDescription = label },
            decorationBox = { inner ->
                Box(
                    Modifier.fillMaxWidth().heightIn(min = TellyDimens.MinTarget).background(TellyColors.Text, RoundedCornerShape(999.dp))
                        .padding(horizontal = 18.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (text.isEmpty()) Text(label, color = TellyColors.TextOnFocusMuted, fontSize = 18.sp)
                    inner()
                }
            },
        )
        return
    }
    val shape = RoundedCornerShape(999.dp)
    Row(
        Modifier.heightIn(min = TellyDimens.MinTarget).scale(if (focused) TellyDimens.FocusScale else 1f)
            .background(if (focused) TellyColors.Text else if (b.filter.isNotEmpty()) TellyColors.Selected else Color.Transparent, shape)
            .then(if (focused || b.filter.isNotEmpty()) Modifier else Modifier.border(2.dp, TellyColors.LineDashed, shape))
            .semantics { role = Role.Button; onClick { actions.editFilter(); true } }
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val ink = if (focused) TellyColors.TextOnFocus else TellyColors.Text
        Icon(Icons.Filled.Search, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
        Text(
            if (b.filter.isEmpty()) stringResource(R.string.filter) else stringResource(R.string.filter_with, b.filter),
            color = ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 240.dp),
        )
    }
}

// Small parts

/** A channel's logo, or a plain coloured tile with its first letter when it has none (handover: performance). */
@Composable
internal fun LogoTile(ch: LiveChannel, size: Dp, fill: Boolean = false) {
    val shape = RoundedCornerShape(10.dp)
    Box((if (fill) Modifier.fillMaxWidth().height(size) else Modifier.size(size)).clip(shape).background(tileColour(ch), shape), contentAlignment = Alignment.Center) {
        Text(
            ch.name.firstOrNull { it.isLetterOrDigit() }?.uppercase().orEmpty(), color = TellyColors.Ground,
            fontSize = (size.value * 0.4f).coerceAtLeast(18f).sp, fontWeight = FontWeight.Bold,
        )
        if (!ch.logo.isNullOrBlank()) {
            AsyncImage(
                model = ch.logo, contentDescription = null, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().background(TellyColors.Card).padding(4.dp),
            )
        }
    }
}

@Composable
private fun sourceName(s: LiveSource) = when (s.kind) {
    SourceKind.MINE -> stringResource(R.string.my_channels)
    SourceKind.YOUTUBE -> stringResource(R.string.channel_list_kind_youtube)
    SourceKind.SUBSCRIPTION -> s.name
}

private val TILES = listOf(TellyColors.Sky, TellyColors.Gold, TellyColors.Violet, TellyColors.Mint)

private fun tileColour(ch: LiveChannel) = if (ch.youtube) TellyColors.Violet else TILES[(ch.key.hashCode() and 0x7fffffff) % TILES.size]

@Composable
internal fun Chip(text: String, focused: Boolean) {
    Text(
        text, color = if (focused) TellyColors.Ground else Color(0xFFD9DFEB), fontSize = captionSize(), fontWeight = FontWeight.SemiBold, maxLines = 1,
        style = TextStyle(textDirection = TextDirection.Ltr),
        modifier = Modifier.background(if (focused) Color(0xFFD3DAE8) else TellyColors.Line, RoundedCornerShape(999.dp)).padding(horizontal = 8.dp),
    )
}

/**
 * A subscription's own number for a channel (F3, M7b): shown, never tuned, so it is secondary text,
 * not a gold pill as My channels' numbers are. Nothing when the provider gives none. [focused]: on a
 * focused (white) row.
 */
@Composable
internal fun ProviderNumber(n: Int?, focused: Boolean = false, small: Boolean = true) {
    n?.let {
        Text(
            it.toString(), color = if (focused) TellyColors.TextOnFocusMuted else TellyColors.Muted,
            fontSize = if (small) captionSize() else 18.sp, fontWeight = FontWeight.Normal, maxLines = 1,
            style = TextStyle(textDirection = TextDirection.Ltr),
        )
    }
}

/** Numbers and tags read left to right in every language (handover section 6). */
@Composable
internal fun Pill(text: String, fill: Color, ink: Color, modifier: Modifier = Modifier, ltr: Boolean = false, small: Boolean = false) {
    Text(
        text, color = ink, fontSize = if (small) captionSize() else 18.sp, fontWeight = FontWeight.Bold, maxLines = 1,
        style = TextStyle(textDirection = if (ltr) TextDirection.Ltr else TextDirection.Content),
        modifier = modifier.background(fill, RoundedCornerShape(999.dp)).padding(horizontal = if (small) 8.dp else 12.dp),
    )
}

/** Some categories are hidden (F4): said once, in the footer, never which (handover section 2). */
@Composable
internal fun HiddenNote() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
        Icon(Icons.Filled.Lock, contentDescription = null, tint = TellyColors.Muted, modifier = Modifier.size(22.dp))
        Text(stringResource(R.string.live_hidden), color = TellyColors.Muted, fontSize = captionSize())
    }
}

@Composable
private fun Hints(ok: Int, back: Int? = null, menu: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            KeyHint(stringResource(R.string.hint_ok), stringResource(ok))
            if (menu) KeyHint(stringResource(R.string.hint_menu), stringResource(R.string.options_title))
            back?.let { KeyHint(stringResource(R.string.hint_back), stringResource(it)) }
        }
    }
}

/** HH:mm, ASCII digits (ADR-035). */
internal fun clock(ms: Long): String = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(ms))
