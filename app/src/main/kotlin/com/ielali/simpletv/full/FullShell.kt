package com.ielali.simpletv.full

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import com.ielali.simpletv.R
import com.ielali.simpletv.data.TvMode
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.full.theme.TellyDimens
import com.ielali.simpletv.full.theme.TellyType
import com.ielali.simpletv.tv.ModeDialog
import com.ielali.simpletv.tv.SettingsItem
import com.ielali.simpletv.tv.ShellFocus
import com.ielali.simpletv.tv.ShellState
import com.ielali.simpletv.tv.Tab
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full mode's shell (M3 slice 3, ADR-036 direction B): the tab row along the top with Settings as its
 * last item, and the open tab below. It only draws [ShellState]; keys go to ShellController.
 */
@Composable
fun FullShell(
    state: ShellState,
    onTab: (Tab) -> Unit = {},
    onSettingsItem: (SettingsItem) -> Unit = {},
    onMode: (TvMode) -> Unit = {},
    /** Settings' rows (ShellController.settingsItems), and whether hidden categories are shown for now. */
    settingsItems: List<SettingsItem> = listOf(SettingsItem.TV_MODE),
    hiddenShown: Boolean = false,
    /** Live TV's content (slice 4); null shows the "later" message as the other tabs do. */
    live: (@Composable () -> Unit)? = null,
    /** Search's content (M4); null shows the "later" message. */
    search: (@Composable () -> Unit)? = null,
    /** Films' and Series' content (M5); null shows the "later" message. */
    films: (@Composable () -> Unit)? = null,
    series: (@Composable () -> Unit)? = null,
    /** The Guide's content (M6); null shows the "later" message. */
    guide: (@Composable () -> Unit)? = null,
    /** Drawn over everything: My channels' options and reorder list (M4). */
    overlay: (@Composable () -> Unit)? = null,
) {
    MaterialTheme(colorScheme = darkColorScheme(background = TellyColors.Ground, surface = TellyColors.Card)) {
        Box(Modifier.fillMaxSize().background(TellyColors.Ground)) {
            Column(Modifier.fillMaxSize().padding(vertical = TellyDimens.SafeSideV).padding(start = TellyDimens.SafeSideH)) {
                TabRow(state, onTab)
                Spacer(Modifier.height(14.dp))
                // Films' and Series' rows run to the screen's edge; every other tab keeps the safe side.
                val library = when (state.tab) { Tab.FILMS -> films; Tab.SERIES -> series; else -> null }
                Box(Modifier.weight(1f).fillMaxWidth().padding(end = if (library != null) 0.dp else TellyDimens.SafeSideH)) {
                    when (state.tab) {
                        Tab.SETTINGS -> SettingsContent(state, settingsItems, hiddenShown, onSettingsItem)
                        Tab.LIVE -> live?.invoke() ?: Soon()
                        Tab.GUIDE -> guide?.invoke() ?: Soon()
                        Tab.SEARCH -> search?.invoke() ?: Soon()
                        Tab.FILMS, Tab.SERIES -> library?.invoke() ?: Soon()
                        else -> Soon()
                    }
                }
            }
            state.modeDialog?.let { ModeDialogView(it, onMode) }
            overlay?.invoke()
        }
    }
}

/**
 * The one focus look (ADR-036): the focused item turns white with dark text and lifts 6%; a selected
 * one is slate; nothing else is drawn. No rings.
 */
@Composable
internal fun TellySurface(
    focused: Boolean,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    shape: RoundedCornerShape = RoundedCornerShape(999.dp),
    content: @Composable (Color) -> Unit,
) {
    val fill = when {
        focused -> TellyColors.Text
        selected -> TellyColors.Selected
        else -> Color.Transparent
    }
    val ink = if (focused) TellyColors.TextOnFocus else if (selected) TellyColors.Text else Color(0xFFD9DFEB)
    Box(
        modifier.scale(if (focused) TellyDimens.FocusScale else 1f).background(fill, shape),
        contentAlignment = Alignment.Center,
    ) { content(ink) }
}

@Composable
private fun TabRow(state: ShellState, onTab: (Tab) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(end = TellyDimens.SafeSideH), verticalAlignment = Alignment.CenterVertically) {
        TellyMark(Modifier.padding(end = 16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tab.entries.forEach { tab ->
                val focused = state.focus == ShellFocus.TABS && state.tab == tab && state.modeDialog == null
                val selected = state.tab == tab
                val label = stringResource(tabLabel(tab))
                val icon = tabIcon(tab)
                TellySurface(
                    focused = focused, selected = selected,
                    modifier = Modifier.heightIn(min = TellyDimens.MinTarget)
                        .then(if (icon != null) Modifier.widthIn(min = TellyDimens.MinTarget) else Modifier)
                        .semantics {
                            role = Role.Tab; this.selected = selected
                            if (icon != null) contentDescription = label
                            onClick(label) { onTab(tab); true }
                        },
                ) { ink ->
                    if (icon != null) {
                        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
                    } else {
                        Text(label, color = ink, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp))
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Clock()
    }
}

private fun tabLabel(tab: Tab) = when (tab) {
    Tab.LIVE -> R.string.tab_live
    Tab.GUIDE -> R.string.tab_guide
    Tab.FILMS -> R.string.tab_films
    Tab.SERIES -> R.string.tab_series
    Tab.SEARCH -> R.string.tab_search
    Tab.SETTINGS -> R.string.tab_settings
}

private fun tabIcon(tab: Tab): ImageVector? = when (tab) {
    Tab.SEARCH -> Icons.Filled.Search
    Tab.SETTINGS -> Icons.Filled.Settings
    else -> null
}

/** HH:mm in ASCII digits, left to right in every language (ADR-035, handover section 6). */
@Composable
internal fun Clock() {
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) { while (true) { now = Date(); delay(15_000) } }
    Text(
        SimpleDateFormat("HH:mm", Locale.ROOT).format(now), color = TellyColors.Text, fontSize = TellyType.Section,
        fontWeight = FontWeight.SemiBold, style = TextStyle(textDirection = TextDirection.Ltr),
    )
}

/** Nothing under 16 sp, and 18 sp in Arabic, which reads smaller beside Latin capitals (ADR-036). */
@Composable
internal fun captionSize() = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TellyType.CaptionArabic else TellyType.Caption

/** Tabs whose screens come in later slices and milestones. */
@Composable
private fun Soon() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(stringResource(R.string.full_tab_soon), color = TellyColors.Muted, fontSize = TellyType.Body, textAlign = TextAlign.Center)
    }
}

/** Settings (board Settings): the list of sections and the chosen one: the TV mode, and hidden categories (M4). */
@Composable
private fun SettingsContent(state: ShellState, items: List<SettingsItem>, hiddenShown: Boolean, onSettingsItem: (SettingsItem) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
        Column(Modifier.width(260.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (item in items) {
                val chosen = state.settingsItem == item
                val focused = chosen && state.focus == ShellFocus.CONTENT && state.modeDialog == null
                TellySurface(
                    focused = focused, selected = chosen && !focused, shape = RoundedCornerShape(TellyDimens.RadiusCard),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .semantics { role = Role.Button; onClick { onSettingsItem(item); true } },
                ) { ink ->
                    Text(settingsName(item), color = ink, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp))
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(settingsName(state.settingsItem), color = TellyColors.Text, fontSize = TellyType.Section, fontWeight = FontWeight.SemiBold)
            Row(
                Modifier.fillMaxWidth().background(TellyColors.Card, RoundedCornerShape(TellyDimens.RadiusCard)).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (state.settingsItem) {
                    SettingsItem.TV_MODE -> {
                        Text(stringResource(R.string.mode_full), color = TellyColors.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                        Pill(stringResource(R.string.mode_current))
                    }
                    SettingsItem.HIDDEN_CATEGORIES -> {
                        Icon(Icons.Filled.Lock, contentDescription = null, tint = TellyColors.Muted, modifier = Modifier.size(24.dp))
                        Text(
                            stringResource(if (hiddenShown) R.string.hidden_state_shown else R.string.hidden_state_hidden),
                            color = TellyColors.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f),
                        )
                        KeyHint(stringResource(R.string.hint_ok), stringResource(if (hiddenShown) R.string.hidden_hide else R.string.hidden_show))
                    }
                    SettingsItem.ADD_SUBSCRIPTION -> {
                        Text(
                            stringResource(R.string.form_add_subscription), color = TellyColors.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.hint_open))
                    }
                }
            }
            Text(
                stringResource(
                    when (state.settingsItem) {
                        SettingsItem.TV_MODE -> R.string.mode_full_desc
                        SettingsItem.HIDDEN_CATEGORIES -> if (hiddenShown) R.string.hidden_desc_shown else R.string.hidden_desc
                        SettingsItem.ADD_SUBSCRIPTION -> R.string.form_add_subscription_desc
                    },
                ),
                color = TellyColors.Muted, fontSize = 18.sp,
            )
        }
    }
}

@Composable
private fun settingsName(item: SettingsItem) = stringResource(
    when (item) {
        SettingsItem.TV_MODE -> R.string.settings_tv_mode
        SettingsItem.HIDDEN_CATEGORIES -> R.string.settings_hidden
        SettingsItem.ADD_SUBSCRIPTION -> R.string.form_add_subscription
    },
)

@Composable
private fun Pill(text: String) {
    Text(
        text, color = TellyColors.MintInk, fontSize = captionSize(), fontWeight = FontWeight.Bold,
        modifier = Modifier.background(TellyColors.Mint, RoundedCornerShape(999.dp)).padding(horizontal = 10.dp, vertical = 2.dp),
    )
}

/** The TV mode dialog (board Mode): two cards, focus on the current mode, Simple confirmed with a second OK. */
@Composable
private fun ModeDialogView(d: ModeDialog, onMode: (TvMode) -> Unit) {
    Box(Modifier.fillMaxSize().background(TellyColors.Scrim), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(700.dp).background(TellyColors.Dialog, RoundedCornerShape(TellyDimens.RadiusDialog))
                .border(1.dp, TellyColors.Line, RoundedCornerShape(TellyDimens.RadiusDialog)).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.settings_tv_mode), color = TellyColors.Text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            // Both cards as tall as the taller one, as the board's row stretches them.
            Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                ModeCard(TvMode.FULL, d.focused == TvMode.FULL, current = true, Modifier.weight(1f).fillMaxHeight(), onMode)
                ModeCard(TvMode.SIMPLE, d.focused == TvMode.SIMPLE, current = false, Modifier.weight(1f).fillMaxHeight(), onMode)
            }
            Text(
                stringResource(when { d.failed -> R.string.mode_failed; d.confirming -> R.string.mode_confirm; else -> R.string.mode_note }),
                color = when { d.failed -> TellyColors.Alert; d.confirming -> TellyColors.Gold; else -> TellyColors.Muted }, fontSize = 18.sp,
            )
        }
        Row(
            Modifier.align(Alignment.BottomStart).padding(start = TellyDimens.SafeSideH, bottom = TellyDimens.SafeSideV),
            horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.hint_choose))
            KeyHint(stringResource(R.string.hint_back), stringResource(R.string.hint_close))
        }
    }
}

@Composable
private fun ModeCard(mode: TvMode, focused: Boolean, current: Boolean, modifier: Modifier, onMode: (TvMode) -> Unit) {
    val ink = if (focused) TellyColors.TextOnFocus else TellyColors.Text
    val muted = if (focused) TellyColors.TextOnFocusMuted else TellyColors.Muted
    Column(
        modifier.scale(if (focused) TellyDimens.FocusScale else 1f)
            .background(if (focused) TellyColors.Text else TellyColors.Card, RoundedCornerShape(20.dp))
            .then(if (focused) Modifier else Modifier.border(1.dp, TellyColors.Line, RoundedCornerShape(20.dp)))
            .semantics { role = Role.Button; this.selected = focused; onClick { onMode(mode); true } }
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ModePicture(mode)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(if (mode == TvMode.FULL) R.string.mode_full else R.string.mode_simple), color = ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            if (current) Pill(stringResource(R.string.mode_current))
        }
        Text(stringResource(if (mode == TvMode.FULL) R.string.mode_full_desc else R.string.mode_simple_desc), color = muted, fontSize = 18.sp)
    }
}

/** The cards' little pictures: tabs over three posters for Full, one big number for Simple. */
@Composable
private fun ModePicture(mode: TvMode) {
    Box(Modifier.fillMaxWidth().height(84.dp).background(TellyColors.Ground, RoundedCornerShape(12.dp)).padding(8.dp)) {
        if (mode == TvMode.SIMPLE) {
            Text("3", color = TellyColors.Text, fontSize = 44.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Bar(34.dp, TellyColors.Primary); Bar(22.dp, TellyColors.Line); Bar(22.dp, TellyColors.Line)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(TellyColors.Violet, TellyColors.Sky, TellyColors.Gold).forEach {
                        Box(Modifier.weight(1f).height(44.dp).background(it, RoundedCornerShape(6.dp)))
                    }
                }
            }
        }
    }
}

@Composable
private fun Bar(w: Dp, c: Color) = Box(Modifier.width(w).height(10.dp).background(c, RoundedCornerShape(999.dp)))

@Composable
internal fun KeyHint(key: String, what: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(key, color = TellyColors.Text, fontSize = captionSize(), fontWeight = FontWeight.Bold,
            modifier = Modifier.background(TellyColors.Line, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp))
        Text(what, color = TellyColors.Muted, fontSize = captionSize())
    }
}

/**
 * The D2 mark (handover assets/telly-mark.svg, the dark-panel version), drawn rather than shipped as a
 * picture so it stays sharp. It does not mirror in Arabic.
 */
@Composable
private fun TellyMark(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.telly_mark)
    Canvas(modifier.size(40.dp).semantics { contentDescription = label }) {
        val u = size.width / 64f
        fun o(x: Float, y: Float) = Offset(x * u, y * u)
        val panel = TellyColors.Line
        val gold = TellyColors.Gold
        drawLine(panel, o(24f, 16f), o(11f, 5.5f), strokeWidth = 3.8f * u, cap = StrokeCap.Round)
        drawLine(panel, o(41f, 16f), o(53f, 3.5f), strokeWidth = 3.8f * u, cap = StrokeCap.Round)
        drawCircle(gold, 3.4f * u, o(10.5f, 5f))
        drawCircle(gold, 3.4f * u, o(53.5f, 3f))
        drawRoundRect(panel, o(4f, 14f), Size(56f * u, 42f * u), CornerRadius(17f * u))
        drawCircle(gold, 3.8f * u, o(22.5f, 30f))
        drawCircle(gold, 3.8f * u, o(41.5f, 30f))
        val smile = Path().apply {
            moveTo(20.5f * u, 37.5f * u); lineTo(43.5f * u, 37.5f * u)
            quadraticTo(43.5f * u, 50.5f * u, 32f * u, 50.5f * u)
            quadraticTo(20.5f * u, 50.5f * u, 20.5f * u, 37.5f * u); close()
        }
        drawPath(smile, gold)
        drawRoundRect(panel, o(15f, 57f), Size(10f * u, 4.5f * u), CornerRadius(2.25f * u))
        drawRoundRect(panel, o(39f, 57f), Size(10f * u, 4.5f * u), CornerRadius(2.25f * u))
    }
}
