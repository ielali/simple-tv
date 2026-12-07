package com.ielali.simpletv.full

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.ielali.simpletv.R
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.tv.PadPanel
import com.ielali.simpletv.tv.PinNote
import com.ielali.simpletv.tv.PinStep
import com.ielali.simpletv.tv.forgotShown
import com.ielali.simpletv.tv.PinPad
import com.ielali.simpletv.tv.PinPadState
import com.ielali.simpletv.tv.QrCodeView
import kotlinx.coroutines.delay

/**
 * The PIN pad (boards Pin, Pin-wrong, Pin-locked): six slots whatever the PIN's length, a 3×4 grid
 * that never mirrors, Forgot PIN? below it. Its other panels (Forgot PIN, no PIN yet) show the page's
 * address and QR code ([address] is read only for them, off the pad's every key). Keys go to PinPad;
 * [press] is a tap on a key, [back] a tap on a panel's BACK. [firstRun]: first run's PIN step (boards
 * Run-pin, Run-pin2), with its own titles, over first run's screen; once saved, first run is over.
 */
@Composable
fun PinPadView(state: PinPadState, address: () -> String, press: (Int) -> Unit, back: () -> Unit, offNote: Int? = null, firstRun: Boolean = false) {
    Box(Modifier.fillMaxSize().background(TellyColors.Scrim), contentAlignment = Alignment.Center) {
        when (state.panel) {
            PadPanel.PAD -> Pad(state, press, firstRun)
            PadPanel.FORGOT -> AddressPanel(R.string.pin_forgot_title, R.string.pin_forgot_body, address, back, offNote)
            PadPanel.NO_PIN -> AddressPanel(
                R.string.pin_none_title, if (state.step == PinStep.UNLOCK) R.string.pin_none_body else R.string.pin_change_none_body, address, back, offNote,
            )
            // First run ends as its PIN is saved: nothing to say here.
            PadPanel.CHANGED -> if (!firstRun) Changed(back)
        }
    }
}

@Composable
private fun Pad(state: PinPadState, press: (Int) -> Unit, firstRun: Boolean) {
    val now = ticking(state.lockedUntil)
    val locked = state.locked(now)
    val failed = locked || state.triesLeft != null
    val title = stringResource(
        when {
            firstRun -> if (state.step == PinStep.AGAIN) R.string.run_pin_again_title else R.string.run_pin_title
            state.step == PinStep.UNLOCK -> R.string.pin_title
            else -> R.string.pin_change_title
        },
    )
    val noted = state.note != null
    Column(
        Modifier.width(400.dp).background(TellyColors.Dialog, RoundedCornerShape(24.dp))
            .border(1.dp, TellyColors.Line, RoundedCornerShape(24.dp)).padding(horizontal = 28.dp, vertical = 14.dp)
            .semantics { paneTitle = title },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(44.dp).background(TellyColors.Violet, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Lock, contentDescription = null, tint = TellyColors.Ground, modifier = Modifier.size(24.dp))
        }
        Text(title, color = TellyColors.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        val tries = state.triesLeft
        Text(
            when {
                locked -> stringResource(R.string.pin_locked, minutesSeconds(state.lockedUntil!! - now))
                tries != null -> pluralStringResource(R.plurals.pin_wrong, tries, tries.toString())
                state.note == PinNote.TOO_SHORT -> stringResource(R.string.pin_note_too_short)
                state.note == PinNote.MISMATCH -> stringResource(R.string.pin_note_mismatch)
                state.note == PinNote.RESTORING -> stringResource(R.string.pin_note_restoring)
                state.note == PinNote.FAILED -> stringResource(R.string.pin_note_failed)
                firstRun -> stringResource(if (state.step == PinStep.AGAIN) R.string.run_pin_again_body else R.string.run_pin_body)
                else -> stringResource(
                    when (state.step) {
                        PinStep.UNLOCK -> R.string.pin_body
                        PinStep.CURRENT -> R.string.pin_change_current
                        PinStep.NEW -> R.string.pin_change_new
                        PinStep.AGAIN -> R.string.pin_change_again
                    },
                )
            },
            color = if (failed || noted) TellyColors.Alert else TellyColors.Muted, fontSize = 18.sp,
            fontWeight = if (failed || noted) FontWeight.SemiBold else FontWeight.Medium, textAlign = TextAlign.Center,
        )
        // Digits and the pad read left to right in every language (handover section 6).
        CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                repeat(PinPad.MAX_DIGITS) { i ->
                    val filled = i < state.digits
                    val dot = Modifier.size(20.dp)
                    Box(
                        if (filled) dot.background(TellyColors.Text, CircleShape)
                        else dot.border(2.dp, if (failed) TellyColors.Alert else TellyColors.Outline, CircleShape),
                    )
                }
            }
            Column(Modifier.fillMaxWidth().alpha(if (locked) 0.35f else 1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PinPad.KEYS.chunked(PinPad.COLUMNS).forEachIndexed { r, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEachIndexed { c, key ->
                            val i = r * PinPad.COLUMNS + c
                            PadKey(key, focused = state.focus == i, primary = i == PinPad.OK, Modifier.weight(1f)) { press(i) }
                        }
                    }
                }
            }
        }
        // Forgot PIN? is there while a PIN is checked, not while a new one is typed.
        if (!state.step.forgotShown) return@Column
        val forgot = stringResource(R.string.pin_forgot)
        val focused = state.focus == PinPad.FORGOT
        Text(
            forgot, color = if (focused) TellyColors.TextOnFocus else TellyColors.Sky, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.scale(if (focused) 1.06f else 1f)
                .background(if (focused) TellyColors.Text else Color.Transparent, RoundedCornerShape(999.dp))
                .semantics { role = Role.Button; onClick { press(PinPad.FORGOT); true } }
                .padding(horizontal = 18.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun PadKey(key: String, focused: Boolean, primary: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val fill = when { focused -> TellyColors.Text; primary -> TellyColors.Primary; else -> TellyColors.Card }
    val ink = when { focused -> TellyColors.TextOnFocus; primary -> TellyColors.OnPrimary; else -> TellyColors.Text }
    val delete = stringResource(R.string.pin_delete)
    val ok = stringResource(R.string.hint_ok)
    Box(
        modifier.heightIn(min = 50.dp).scale(if (focused) 1.06f else 1f).background(fill, RoundedCornerShape(16.dp))
            .semantics { role = Role.Button; onClick { onClick(); true }; if (key == "DEL") contentDescription = delete },
        contentAlignment = Alignment.Center,
    ) {
        when (key) {
            "DEL" -> Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
            "OK" -> Text(ok, color = ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            else -> Text(key, color = ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * Forgot PIN? and no PIN yet: the page's address and QR code, and what to do there. OK or BACK goes
 * back. With [offNote] (no network, or the page off, Q6) that note stands in for the address and code.
 */
@Composable
private fun AddressPanel(title: Int, body: Int, addressOf: () -> String, back: () -> Unit, offNote: Int?) {
    val t = stringResource(title)
    val address = remember { addressOf() }
    Row(
        Modifier.width(720.dp).background(TellyColors.Dialog, RoundedCornerShape(24.dp))
            .border(1.dp, TellyColors.Line, RoundedCornerShape(24.dp)).padding(28.dp)
            .semantics { paneTitle = t },
        horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(t, color = TellyColors.Text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text(stringResource(body), color = TellyColors.Muted, fontSize = 20.sp)
            if (offNote != null) Text(stringResource(offNote), color = TellyColors.Alert, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            else Text(address, color = TellyColors.Sky, fontSize = 24.sp, fontWeight = FontWeight.Bold, style = TextStyle(textDirection = TextDirection.Ltr))
            Text(
                stringResource(R.string.pin_never_shown), color = TellyColors.Muted,
                fontSize = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 18.sp else 16.sp,
            )
            Row(Modifier.semantics { role = Role.Button; onClick { back(); true } }, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                KeyHint(stringResource(R.string.hint_back), stringResource(R.string.hint_close))
            }
        }
        if (offNote == null) QrCodeView(text = address, size = 220.dp)
    }
}

/** The PIN was changed (M7 Q7). OK or BACK closes. */
@Composable
private fun Changed(back: () -> Unit) {
    val t = stringResource(R.string.pin_changed_title)
    Column(
        Modifier.width(480.dp).background(TellyColors.Dialog, RoundedCornerShape(24.dp))
            .border(1.dp, TellyColors.Line, RoundedCornerShape(24.dp)).padding(28.dp)
            .semantics { paneTitle = t },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(44.dp).background(TellyColors.Mint, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Lock, contentDescription = null, tint = TellyColors.MintInk, modifier = Modifier.size(24.dp))
        }
        Text(t, color = TellyColors.Text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.pin_changed_body), color = TellyColors.Muted, fontSize = 20.sp, textAlign = TextAlign.Center)
        Row(Modifier.semantics { role = Role.Button; onClick { back(); true } }) {
            KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.hint_close))
        }
    }
}

/** The clock, once a second, while a lock counts down to [until]; it stops once the lock is over. */
@Composable
private fun ticking(until: Long?): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(until) {
        now = System.currentTimeMillis()
        while (until != null && now < until) {
            delay(1_000)
            now = System.currentTimeMillis()
        }
    }
    return now
}

/** m:ss, in ASCII digits whatever the language (ADR-035). */
private fun minutesSeconds(ms: Long): String {
    val s = (ms.coerceAtLeast(0) + 999) / 1000
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}
