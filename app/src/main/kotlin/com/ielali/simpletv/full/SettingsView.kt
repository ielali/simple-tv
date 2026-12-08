package com.ielali.simpletv.full

import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.ULocale
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.ielali.simpletv.R
import com.ielali.simpletv.data.PageRefusal
import com.ielali.simpletv.data.TvLanguage
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.full.theme.TellyDimens
import com.ielali.simpletv.full.theme.TellyType
import com.ielali.simpletv.tv.QrCodeView
import com.ielali.simpletv.tv.SettingsItem
import com.ielali.simpletv.tv.SettingsState
import com.ielali.simpletv.tv.ShellFocus
import com.ielali.simpletv.tv.ShellState

/** One subscription as Settings lists it: its channels and when it was last downloaded (0: not yet). */
data class SubscriptionRow(val name: String, val channels: Int?, val updatedAt: Long)

/**
 * What Settings shows beyond the controllers' state, read by the screen: the subscriptions, the TV's
 * language and the choices, whether the setup page runs, its address and QR code ([pageUrl] null with
 * no network address or the page off), the version, and whether hidden categories are shown.
 */
data class SettingsInfo(
    val subscriptions: List<SubscriptionRow> = emptyList(),
    val languages: List<String> = emptyList(),
    val language: String = TvLanguage.SYSTEM,
    val pageOn: Boolean = true,
    val address: String = "",
    val pageUrl: String? = null,
    /** The TV has a network address; without one there is no address or QR code to give. */
    val online: Boolean = true,
    val version: String = "",
    val hiddenShown: Boolean = false,
)

/** What a tap does in Settings: a section, an item of its list, or the confirmation's buttons. */
class SettingsTaps(
    val section: (SettingsItem) -> Unit = {},
    val list: (SettingsItem, Int) -> Unit = { _, _ -> },
    val confirm: (Int) -> Unit = {},
)

/**
 * Settings (board Settings, M7 slice 4): the sections on the start side, the chosen one on the end
 * side. Draws [ShellState] and [SettingsState]; keys go to ShellController and SettingsController.
 */
@Composable
fun SettingsView(state: ShellState, items: List<SettingsItem>, panel: SettingsState, info: SettingsInfo, taps: SettingsTaps) {
    val inContent = state.focus == ShellFocus.CONTENT && state.modeDialog == null
    Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
        Column(Modifier.width(260.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (item in items) {
                val chosen = state.settingsItem == item
                // Focus is on the section unless its list or the confirmation has it; then it shows as chosen.
                val focused = chosen && inContent && panel.list == null && !panel.confirmOff
                TellySurface(
                    focused = focused, selected = chosen && !focused, shape = RoundedCornerShape(TellyDimens.RadiusCard),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .semantics { role = Role.Button; onClick { taps.section(item); true } },
                ) { ink ->
                    Text(
                        sectionName(item), color = ink, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                    )
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(sectionName(state.settingsItem), color = TellyColors.Text, fontSize = TellyType.Section, fontWeight = FontWeight.SemiBold)
            val listFocus = if (inContent && panel.list == state.settingsItem) panel.index else -1
            when (state.settingsItem) {
                SettingsItem.SUBSCRIPTIONS -> Subscriptions(info, listFocus == 0, taps)
                SettingsItem.LANGUAGE -> Languages(info, listFocus, taps)
                SettingsItem.TV_MODE -> {
                    Line {
                        Text(stringResource(R.string.mode_full), color = TellyColors.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                        Pill(stringResource(R.string.mode_current))
                    }
                    Note(R.string.mode_full_desc)
                }
                SettingsItem.PIN -> {
                    Line {
                        Icon(Icons.Filled.Lock, contentDescription = null, tint = TellyColors.Muted, modifier = Modifier.size(24.dp))
                        Text(stringResource(R.string.settings_pin_change), color = TellyColors.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.hint_open))
                    }
                    Note(R.string.settings_pin_desc)
                }
                SettingsItem.SETUP_PAGE -> SetupPage(info, panel, taps)
                SettingsItem.HIDDEN_CATEGORIES -> {
                    Line {
                        Icon(Icons.Filled.Lock, contentDescription = null, tint = TellyColors.Muted, modifier = Modifier.size(24.dp))
                        Text(
                            stringResource(if (info.hiddenShown) R.string.hidden_state_shown else R.string.hidden_state_hidden),
                            color = TellyColors.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f),
                        )
                        KeyHint(stringResource(R.string.hint_ok), stringResource(if (info.hiddenShown) R.string.hidden_hide else R.string.hidden_show))
                    }
                    Note(if (info.hiddenShown) R.string.hidden_desc_shown else R.string.hidden_desc)
                }
                SettingsItem.ABOUT -> {
                    Fact(stringResource(R.string.settings_about_version), info.version)
                    Fact(stringResource(R.string.settings_about_address), pageAddress(info))
                }
            }
        }
    }
}

/**
 * The subscriptions, Add subscription (outlined, as the board's) and "Set up from your phone" beside
 * them, so the QR code stays on screen whatever the list holds. More than [MAX_ROWS] subscriptions:
 * the rest are counted, and listed on the page.
 */
@Composable
private fun Subscriptions(info: SettingsInfo, addFocused: Boolean, taps: SettingsTaps) {
    val locale = LocalConfiguration.current.locales[0]
    val now = System.currentTimeMillis()
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (info.subscriptions.isEmpty()) Text(stringResource(R.string.settings_no_subscriptions), color = TellyColors.Muted, fontSize = 18.sp)
            for (sub in info.subscriptions.take(MAX_ROWS)) {
                Column(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).background(TellyColors.Card, RoundedCornerShape(TellyDimens.RadiusCard))
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Text(sub.name, color = TellyColors.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val updated = if (sub.updatedAt > 0) stringResource(R.string.settings_updated, ago(sub.updatedAt, now, locale))
                    else stringResource(R.string.settings_not_downloaded)
                    val count = sub.channels?.let { pluralStringResource(R.plurals.live_channels, it, it) }
                    Text(listOfNotNull(count, updated).joinToString(" · "), color = TellyColors.Muted, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            val more = info.subscriptions.size - MAX_ROWS
            if (more > 0) Text(pluralStringResource(R.plurals.settings_more, more, more), color = TellyColors.Muted, fontSize = 18.sp)
            val shape = RoundedCornerShape(TellyDimens.RadiusCard)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).scale(if (addFocused) TellyDimens.FocusScale else 1f)
                    .background(if (addFocused) TellyColors.Text else Color.Transparent, shape)
                    .border(2.dp, if (addFocused) TellyColors.Text else TellyColors.LineDashed, shape)
                    .semantics { role = Role.Button; onClick { taps.list(SettingsItem.SUBSCRIPTIONS, 0); true } }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val ink = if (addFocused) TellyColors.TextOnFocus else TellyColors.Text
                Icon(Icons.Filled.Add, contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
                Text(stringResource(R.string.form_add_subscription), color = ink, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold)
            }
        }
        Column(
            Modifier.width(240.dp).background(TellyColors.Dialog, RoundedCornerShape(TellyDimens.RadiusCard))
                .border(1.dp, TellyColors.Line, RoundedCornerShape(TellyDimens.RadiusCard)).padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(stringResource(R.string.settings_phone_title), color = TellyColors.Text, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold)
            val off = pageOffNote(info)
            if (off != null) Text(stringResource(off), color = TellyColors.Muted, fontSize = 18.sp)
            else {
                info.pageUrl?.let { QrCodeView(text = it, size = 112.dp) }
                Text(stringResource(R.string.settings_phone_body), color = TellyColors.Muted, fontSize = 18.sp)
                Text(info.address, color = TellyColors.Sky, fontSize = 20.sp, fontWeight = FontWeight.Bold, style = TextStyle(textDirection = TextDirection.Ltr))
            }
        }
    }
}

/** Why there is no address to give: the TV has no network, or the page is off. Null when there is one. */
private fun pageOffNote(info: SettingsInfo): Int? = when {
    !info.online -> R.string.form_offline
    !info.pageOn -> R.string.settings_phone_off
    else -> null
}

/** The page's address, or why there is none. */
@Composable
private fun pageAddress(info: SettingsInfo): String = when {
    !info.online -> stringResource(R.string.settings_no_network)
    !info.pageOn -> stringResource(R.string.settings_page_off)
    else -> info.address
}

/** How long ago [at] was, in the TV's language (the process's default may be the system's, A3). */
internal fun ago(at: Long, now: Long, locale: java.util.Locale): String {
    val f = RelativeDateTimeFormatter.getInstance(ULocale.forLocale(locale))
    val minutes = (now - at).coerceAtLeast(0) / 60_000
    return when {
        minutes < 1 -> f.format(RelativeDateTimeFormatter.Direction.PLAIN, RelativeDateTimeFormatter.AbsoluteUnit.NOW)
        minutes < 60 -> f.format(minutes.toDouble(), RelativeDateTimeFormatter.Direction.LAST, RelativeDateTimeFormatter.RelativeUnit.MINUTES)
        minutes < 60 * 24 -> f.format((minutes / 60).toDouble(), RelativeDateTimeFormatter.Direction.LAST, RelativeDateTimeFormatter.RelativeUnit.HOURS)
        else -> f.format((minutes / (60 * 24)).toDouble(), RelativeDateTimeFormatter.Direction.LAST, RelativeDateTimeFormatter.RelativeUnit.DAYS)
    }
}

/** The languages, each in its own language; the TV's has a "Current" pill. */
@Composable
private fun Languages(info: SettingsInfo, focus: Int, taps: SettingsTaps) {
    info.languages.forEachIndexed { i, tag ->
        val focused = i == focus
        TellySurface(
            focused = focused, selected = false, shape = RoundedCornerShape(TellyDimens.RadiusCard),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).background(if (focused) Color.Transparent else TellyColors.Card, RoundedCornerShape(TellyDimens.RadiusCard))
                .semantics { role = Role.Button; onClick { taps.list(SettingsItem.LANGUAGE, i); true } },
        ) { ink ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (tag == TvLanguage.SYSTEM) stringResource(R.string.settings_language_system) else TvLanguage.SUPPORTED[tag] ?: tag,
                    color = ink, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f),
                )
                if (tag == TvLanguage.normalise(info.language)) Pill(stringResource(R.string.mode_current))
            }
        }
    }
}

/** The setup page: on or off, OK to change it; before off, the confirmation (Q6). */
@Composable
private fun SetupPage(info: SettingsInfo, panel: SettingsState, taps: SettingsTaps) {
    Line {
        Text(
            stringResource(if (info.pageOn) R.string.settings_page_on else R.string.settings_page_off),
            color = TellyColors.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f),
        )
        if (!panel.busy) KeyHint(stringResource(R.string.hint_ok), stringResource(if (info.pageOn) R.string.settings_page_turn_off else R.string.settings_page_turn_on))
    }
    panel.refused?.let {
        Text(
            stringResource(
                when (it) {
                    PageRefusal.RESTORING -> R.string.settings_page_restoring
                    PageRefusal.SIMPLE -> R.string.settings_page_simple
                    PageRefusal.FAILED -> R.string.settings_page_failed
                },
            ),
            color = TellyColors.Alert, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
        )
    }
    // The confirmation takes the address's and the note's place, so its buttons stay on screen.
    if (!panel.confirmOff) {
        if (info.pageOn) Fact(stringResource(R.string.settings_about_address), pageAddress(info))
        Note(if (info.pageOn) R.string.settings_page_desc_on else R.string.settings_page_desc_off)
    } else {
        Column(
            Modifier.fillMaxWidth().background(TellyColors.Dialog, RoundedCornerShape(TellyDimens.RadiusDialog))
                .border(1.dp, TellyColors.Line, RoundedCornerShape(TellyDimens.RadiusDialog)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(stringResource(R.string.settings_page_confirm_title), color = TellyColors.Text, fontSize = TellyType.Section, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.settings_page_confirm_body), color = TellyColors.Muted, fontSize = 18.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ConfirmButton(R.string.settings_page_keep, panel.confirmFocus == SettingsState.KEEP_ON) { taps.confirm(SettingsState.KEEP_ON) }
                ConfirmButton(R.string.settings_page_turn_off, panel.confirmFocus == SettingsState.TURN_OFF) { taps.confirm(SettingsState.TURN_OFF) }
            }
        }
    }
}

@Composable
private fun ConfirmButton(label: Int, focused: Boolean, onTap: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).scale(if (focused) TellyDimens.FocusScale else 1f)
            .background(if (focused) TellyColors.Text else TellyColors.Card, RoundedCornerShape(999.dp))
            .semantics { role = Role.Button; onClick { onTap(); true } }.padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(stringResource(label), color = if (focused) TellyColors.TextOnFocus else TellyColors.Text, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold)
    }
}

/** A card row, as Settings' sections draw their one line. */
@Composable
private fun Line(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(TellyColors.Card, RoundedCornerShape(TellyDimens.RadiusCard)).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), content = content,
    )
}

@Composable
private fun Note(text: Int) = Text(stringResource(text), color = TellyColors.Muted, fontSize = 18.sp)

/** A label and its value; the value reads left to right (a version, an address). */
@Composable
private fun Fact(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = TellyColors.Muted, fontSize = 18.sp)
        Text(value, color = TellyColors.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, style = TextStyle(textDirection = TextDirection.Ltr))
    }
}

@Composable
private fun Pill(text: String) {
    Text(
        text, color = TellyColors.MintInk, fontSize = captionSize(), fontWeight = FontWeight.Bold,
        modifier = Modifier.background(TellyColors.Mint, RoundedCornerShape(999.dp)).padding(horizontal = 10.dp, vertical = 2.dp),
    )
}

@Composable
internal fun sectionName(item: SettingsItem) = stringResource(
    when (item) {
        SettingsItem.SUBSCRIPTIONS -> R.string.settings_subscriptions
        SettingsItem.LANGUAGE -> R.string.settings_language
        SettingsItem.TV_MODE -> R.string.settings_tv_mode
        SettingsItem.PIN -> R.string.settings_pin
        SettingsItem.SETUP_PAGE -> R.string.settings_page
        SettingsItem.HIDDEN_CATEGORIES -> R.string.settings_hidden
        SettingsItem.ABOUT -> R.string.settings_about
    },
)

/** Subscriptions beyond this many are on the page: Settings is not where a long list is managed. */
private const val MAX_ROWS = 3
