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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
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
import androidx.tv.material3.Text
import com.ielali.simpletv.R
import com.ielali.simpletv.data.TvLanguage
import com.ielali.simpletv.data.TvMode
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.full.theme.TellyDimens
import com.ielali.simpletv.tv.FirstRunController
import com.ielali.simpletv.tv.FirstRunState
import com.ielali.simpletv.tv.PickColumn
import com.ielali.simpletv.tv.PickState
import com.ielali.simpletv.tv.RunStep

/** Taps and TalkBack's activate on first run's screens (ADR-035). */
class FirstRunTaps(
    val language: (Int) -> Unit = {},
    val subscription: () -> Unit = {},
    val who: (TvMode) -> Unit = {},
    val category: (Int) -> Unit = {},
    val channel: (Int) -> Unit = {},
    val button: () -> Unit = {},
)

/**
 * First run (M7 slice 5, boards Run-language to Run-who; the PIN step is [PinPadView]'s): one step at a
 * time on Full mode's ground, in Full mode's sizes (F2). [languages] are first run's, [subscriptions] how
 * many the TV has, [phone] the page's QR code or why there is none.
 */
@Composable
fun FirstRunView(state: FirstRunState, languages: List<String>, subscriptions: Int, phone: PhoneLink, taps: FirstRunTaps) {
    Box(
        Modifier.fillMaxSize().background(TellyColors.Ground)
            .padding(horizontal = TellyDimens.SafeSideH, vertical = TellyDimens.SafeSideV),
    ) {
        when (state.step) {
            RunStep.LANGUAGE -> Language(state.focus, languages, taps)
            RunStep.SUBSCRIPTION -> Subscription(subscriptions, phone, taps)
            RunStep.DOWNLOAD -> Download(state)
            RunStep.PICK -> state.pick?.let { Pick(it, taps) }
            RunStep.WHO -> Who(state.who, state.failed, taps)
            // The pad is drawn over this ground by the caller.
            RunStep.PIN -> Unit
        }
    }
}

@Composable
private fun Step(title: Int, body: Int? = null, content: @Composable () -> Unit) {
    val t = stringResource(title)
    Column(
        Modifier.fillMaxSize().semantics { paneTitle = t },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(TellyDimens.GapL, Alignment.CenterVertically),
    ) {
        Text(t, color = TellyColors.Text, fontSize = 32.sp, fontWeight = FontWeight.Bold)
        body?.let { Text(stringResource(it), color = TellyColors.Muted, fontSize = 20.sp, modifier = Modifier.widthIn(max = 640.dp)) }
        content()
    }
}

/** A card or button: white fill when focused, the one lift, no rings (Tokens). */
@Composable
private fun Choice(focused: Boolean, onTap: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = false, content: @Composable (Color, Color) -> Unit) {
    val fill = when { focused -> TellyColors.Text; primary -> TellyColors.Primary; else -> TellyColors.Card }
    val ink = when { focused -> TellyColors.TextOnFocus; primary -> TellyColors.OnPrimary; else -> TellyColors.Text }
    val muted = if (focused) TellyColors.TextOnFocusMuted else TellyColors.Muted
    Box(
        modifier.heightIn(min = TellyDimens.MinTarget).scale(if (focused) TellyDimens.FocusScale else 1f)
            .background(fill, RoundedCornerShape(TellyDimens.RadiusCard))
            .semantics { role = Role.Button; selected = focused; onClick { onTap(); true } }
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) { content(ink, muted) }
}

@Composable
private fun Language(focus: Int, languages: List<String>, taps: FirstRunTaps) {
    // Each language is named in itself, so either reader finds theirs.
    Step(R.string.run_language_title) {
        Column(Modifier.width(520.dp), verticalArrangement = Arrangement.spacedBy(TellyDimens.GapM)) {
            languages.forEachIndexed { i, tag ->
                Choice(focus == i, { taps.language(i) }, Modifier.fillMaxWidth()) { ink, muted ->
                    Column {
                        Text(TvLanguage.SUPPORTED[tag] ?: tag, color = ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        val desc = when (tag) { "ar" -> R.string.run_language_ar_desc; else -> R.string.run_language_en_desc }
                        Text(stringResource(desc), color = muted, fontSize = 18.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun Subscription(subscriptions: Int, phone: PhoneLink, taps: FirstRunTaps) {
    Step(R.string.run_sub_title, R.string.run_sub_body) {
        Row(horizontalArrangement = Arrangement.spacedBy(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.width(420.dp), verticalArrangement = Arrangement.spacedBy(TellyDimens.GapM)) {
                listOf(R.string.run_sub_step1, R.string.run_sub_step2, R.string.run_sub_step3).forEachIndexed { i, s ->
                    Row(horizontalArrangement = Arrangement.spacedBy(TellyDimens.GapM), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(32.dp).background(TellyColors.Card, CircleShape), contentAlignment = Alignment.Center) {
                            Text("${i + 1}", color = TellyColors.Gold, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(stringResource(s), color = TellyColors.Text, fontSize = 20.sp)
                    }
                }
                Spacer(Modifier.size(TellyDimens.GapM))
                // OK goes on with a subscription the phone added, else opens the TV's own form.
                Choice(true, taps.subscription, primary = true) { ink, _ ->
                    Text(
                        stringResource(if (subscriptions > 0) R.string.run_sub_added else R.string.run_sub_remote),
                        color = ink, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    )
                }
            }
            PhonePanel(phone, qrSize = 200)
        }
    }
}

@Composable
private fun Download(state: FirstRunState) {
    Step(R.string.run_download_title) {
        state.downloading?.let { Text(it, color = TellyColors.Sky, fontSize = 24.sp, fontWeight = FontWeight.Bold) }
        if (state.downloadFailed) {
            Text(
                stringResource(R.string.run_download_failed), color = TellyColors.Alert, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.widthIn(max = 640.dp),
            )
            KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.library_retry))
        } else {
            Spinner(64)
            Text(stringResource(R.string.run_download_body), color = TellyColors.Muted, fontSize = 20.sp)
        }
    }
}

@Composable
private fun Pick(p: PickState, taps: FirstRunTaps) {
    val t = stringResource(R.string.run_pick_title)
    Column(Modifier.fillMaxSize().semantics { paneTitle = t }, verticalArrangement = Arrangement.spacedBy(TellyDimens.GapM)) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(TellyDimens.GapL)) {
            Column(Modifier.weight(1f)) {
                Text(t, color = TellyColors.Text, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.run_pick_body), color = TellyColors.Muted, fontSize = 20.sp)
            }
            Text(pluralStringResource(R.plurals.run_picked, p.picked.size, p.picked.size), color = TellyColors.Gold, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        val noCategory = stringResource(R.string.no_category)
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(TellyDimens.GapL)) {
            if (p.categories.isEmpty() && !p.loading) {
                Text(stringResource(R.string.run_pick_none), color = TellyColors.Muted, fontSize = 20.sp, modifier = Modifier.weight(1f))
            } else {
                PickList(
                    p.categories.map { it.name.ifBlank { noCategory } }, p.category, focused = p.column == PickColumn.CATEGORIES,
                    modifier = Modifier.width(280.dp), tap = taps.category,
                )
                PickList(
                    p.channels.map { it.name }, p.channel, focused = p.column == PickColumn.CHANNELS,
                    modifier = Modifier.weight(1f), tap = taps.channel,
                    numbers = p.channels.map { p.picked[FirstRunController.pickKeyOf(it)] },
                )
            }
            // Done and Skip for now on the end side, one arrow away from any channel.
            Column(Modifier.width(200.dp), verticalArrangement = Arrangement.spacedBy(TellyDimens.GapM)) {
                val onButtons = p.column == PickColumn.BUTTONS
                Choice(onButtons && p.button == 0, taps.button, Modifier.fillMaxWidth(), primary = true) { ink, _ ->
                    Text(stringResource(R.string.run_pick_done), color = ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
                Choice(onButtons && p.button == 1, taps.button, Modifier.fillMaxWidth()) { ink, _ ->
                    Text(stringResource(R.string.run_pick_skip), color = ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(TellyDimens.GapL), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.hint_pick))
            KeyHint(stringResource(R.string.hint_back), stringResource(R.string.hint_previous))
        }
    }
}

/** A column of Run-pick: the focused row white when the column has focus, outlined when not. */
@Composable
private fun PickList(names: List<String>, focus: Int, focused: Boolean, modifier: Modifier, tap: (Int) -> Unit, numbers: List<Int?>? = null) {
    val list = rememberLazyListState()
    LaunchedEffect(focus, names.size) { if (focus in names.indices) list.animateScrollToItem((focus - 3).coerceAtLeast(0)) }
    LazyColumn(modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(TellyDimens.GapS)) {
        itemsIndexed(names) { i, name ->
            val here = i == focus
            val lit = here && focused
            val shape = RoundedCornerShape(12.dp)
            Row(
                Modifier.fillMaxWidth().heightIn(min = TellyDimens.MinTarget)
                    .background(if (lit) TellyColors.Text else if (here) TellyColors.Selected else TellyColors.Card, shape)
                    .then(if (here && !focused) Modifier.border(1.dp, TellyColors.Line, shape) else Modifier)
                    .semantics { role = Role.Button; selected = numbers?.getOrNull(i) != null; onClick { tap(i); true } }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TellyDimens.GapM),
            ) {
                val ink = if (lit) TellyColors.TextOnFocus else TellyColors.Text
                Text(name, color = ink, fontSize = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                numbers?.getOrNull(i)?.let { n ->
                    Text(
                        "$n", color = if (lit) TellyColors.TextOnFocus else TellyColors.Ground, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.background(TellyColors.Gold, RoundedCornerShape(999.dp)).padding(horizontal = 12.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun Who(who: TvMode, failed: Boolean, taps: FirstRunTaps) {
    Step(R.string.run_who_title) {
        if (failed) Text(stringResource(R.string.run_failed), color = TellyColors.Alert, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(TellyDimens.GapL)) {
            WhoCard(who == TvMode.FULL, R.string.run_who_me, R.string.run_who_me_desc) { taps.who(TvMode.FULL) }
            WhoCard(who == TvMode.SIMPLE, R.string.run_who_simple, R.string.run_who_simple_desc) { taps.who(TvMode.SIMPLE) }
        }
        Text(stringResource(R.string.run_who_later), color = TellyColors.Muted, fontSize = 18.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(TellyDimens.GapL)) {
            KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.hint_choose))
            KeyHint(stringResource(R.string.hint_back), stringResource(R.string.hint_previous))
        }
    }
}

@Composable
private fun WhoCard(focused: Boolean, title: Int, desc: Int, onTap: () -> Unit) {
    Choice(focused, onTap, Modifier.width(360.dp)) { ink, muted ->
        Column(verticalArrangement = Arrangement.spacedBy(TellyDimens.GapS)) {
            Text(stringResource(title), color = ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(stringResource(desc), color = muted, fontSize = 18.sp)
        }
    }
}
