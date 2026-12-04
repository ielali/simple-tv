package com.ielali.simpletv.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ielali.simpletv.R
import com.ielali.simpletv.config.PinAuth
import kotlinx.coroutines.delay

/** Simple mode's bands (ADR-036, boards Simple-pin and Simple-code) at Simple's sizes; 95% near-black, not the board's 80%, so a channel card behind does not show through. */
private val BandBg = Color(0xF20B1220)
private val BandFg = Color(0xFFF2F4F8)
private val BandDim = Color(0xFFD9DFEB)
private val BarTrack = Color(0xFF2B4162)
private val Alert = Color(0xFFFF9C9C)

// Full mode's dialog (board Forgot-PIN): a solid card on a solid backdrop, Full mode's sizes (F2).
private val DialogBackdrop = Color(0xFF070C16)
private val DialogCard = Color(0xFF101A2E)
private val Sky = Color(0xFF8CBCFC)
private val Muted = Color(0xFFAAB4C6)
private val Ink = Color(0xFF0B1220)

/** The clock, ticking once a second while [running]. */
@Composable
private fun ticking(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    return now
}

/** m:ss, in ASCII digits whatever the locale (ADR-035). */
private fun minutesSeconds(ms: Long): String {
    val s = ((ms.coerceAtLeast(0) + 999) / 1000)
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

/**
 * The leave-PIN band along the bottom (S6): number keys, or the pad's keys with the arrows (ADR-039),
 * then OK. It shows how many digits are typed, never which, and never says what the PIN unlocks.
 */
@Composable
fun LeaveBandView(band: com.ielali.simpletv.tv.LeaveBand) {
    val now = ticking()
    val locked = band.lockedUntil?.takeIf { it > now }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Row(
            Modifier.fillMaxWidth().background(BandBg).padding(horizontal = 48.dp, vertical = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(32.dp),
        ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val title = when {
                    locked != null -> R.string.simple_pin_locked
                    band.triesLeft != null -> R.string.simple_pin_wrong
                    else -> R.string.simple_pin_enter
                }
                // Wrong and Locked in alert red, as the boards draw them (ADR-036).
                Text(stringResource(title), color = if (title == R.string.simple_pin_enter) BandFg else Alert, fontSize = 48.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    repeat(band.digits) { Box(Modifier.size(28.dp).background(BandFg, CircleShape)) }
                }
            }
            val tries = band.triesLeft
            val hint = when {
                locked != null -> stringResource(R.string.simple_pin_retry, minutesSeconds(locked - now))
                tries != null -> pluralStringResource(R.plurals.simple_pin_tries, tries, tries)
                else -> stringResource(R.string.simple_pin_hint)
            }
            Text(hint, color = BandDim, fontSize = 32.sp)
        }
        LeavePad(band.focus, dimmed = locked != null)
        }
    }
}

/** The band's number pad: 1–9, Delete, 0, OK, left to right in every language (handover section 6). */
@Composable
private fun LeavePad(focus: Int, dimmed: Boolean) {
    val labels = com.ielali.simpletv.tv.PinPad.KEYS.mapIndexed { i, k ->
        when (i) {
            com.ielali.simpletv.tv.PinPad.DELETE -> stringResource(R.string.pin_delete)
            com.ielali.simpletv.tv.PinPad.OK -> stringResource(R.string.hint_ok)
            else -> k
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            labels.chunked(com.ielali.simpletv.tv.PinPad.COLUMNS).forEachIndexed { r, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEachIndexed { c, label ->
                        val on = !dimmed && r * com.ielali.simpletv.tv.PinPad.COLUMNS + c == focus
                        Box(
                            Modifier.width(132.dp).height(60.dp)
                                .background(if (on) BandFg else BarTrack, RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(label, color = if (on) Ink else if (dimmed) BandDim.copy(alpha = 0.5f) else BandFg,
                                fontSize = 32.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/**
 * The one-time sign-in code (ADR-033), asked for by the page's "Forgot PIN?": the code, where to type
 * it, and a bar that drains over its 2 minutes. Hidden once it runs out.
 */
@Composable
fun CodeBand(code: PinAuth.OneTimeCode) {
    val now = ticking()
    val left = code.expiresAt - now
    if (left <= 0) return
    // Shown as "482 913", left to right in every language.
    val spaced = code.code.chunked(3).joinToString(" ")
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.fillMaxWidth().heightIn(min = 368.dp).background(BandBg).padding(horizontal = 48.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.Center) {
            Text(stringResource(R.string.code_title), color = BandFg, fontSize = 48.sp, fontWeight = FontWeight.Bold)
            Text(
                spaced, color = BandFg, fontSize = 96.sp, fontWeight = FontWeight.Bold,
                style = TextStyle(textDirection = TextDirection.Ltr, letterSpacing = 6.sp),
                modifier = Modifier.semantics { contentDescription = code.code.toList().joinToString(" ") },
            )
            Text(stringResource(R.string.code_hint), color = BandDim, fontSize = 32.sp)
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val fraction = (left.toFloat() / PinAuth.CODE_MS).coerceIn(0f, 1f)
                Box(Modifier.weight(1f).height(10.dp).background(BarTrack, RoundedCornerShape(999.dp))) {
                    Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(BandFg, RoundedCornerShape(999.dp)))
                }
                Spacer(Modifier.width(20.dp))
                Text(stringResource(R.string.code_left, minutesSeconds(left)), color = BandFg, fontSize = 32.sp)
            }
        }
    }
}

/**
 * Full mode's one-time code (board Forgot-PIN): a dialog over a solid backdrop, Done focused. OK or
 * BACK closes it (MainActivity), and the code then stops working.
 */
@Composable
fun ForgotPinDialog(code: PinAuth.OneTimeCode) {
    val now = ticking()
    val left = code.expiresAt - now
    if (left <= 0) return
    Box(Modifier.fillMaxSize().background(DialogBackdrop), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(460.dp).background(DialogCard, RoundedCornerShape(24.dp))
                .border(1.dp, BarTrack, RoundedCornerShape(24.dp)).padding(horizontal = 32.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.full_code_title), color = BandFg, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.full_code_body), color = Muted, fontSize = 18.sp, textAlign = TextAlign.Center)
            Text(
                code.code.chunked(3).joinToString(" "), color = BandFg, fontSize = 64.sp, fontWeight = FontWeight.Bold,
                style = TextStyle(textDirection = TextDirection.Ltr, letterSpacing = 6.sp),
                modifier = Modifier.semantics { contentDescription = code.code.toList().joinToString(" ") },
            )
            Box(Modifier.fillMaxWidth().height(8.dp).background(BarTrack, RoundedCornerShape(999.dp))) {
                val fraction = (left.toFloat() / PinAuth.CODE_MS).coerceIn(0f, 1f)
                Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Sky, RoundedCornerShape(999.dp)))
            }
            Text(stringResource(R.string.full_code_expires, minutesSeconds(left)), color = BandDim, fontSize = 18.sp)
            // Done, in the one focus look (white, dark text, lifted 6%).
            Text(
                stringResource(R.string.code_done), color = Ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.scale(1.06f).background(BandFg, RoundedCornerShape(999.dp)).padding(horizontal = 36.dp, vertical = 14.dp),
            )
            Text(stringResource(R.string.full_code_never), color = Muted,
                // 16 sp, 18 sp in Arabic (ADR-036).
                fontSize = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 18.sp else 16.sp, textAlign = TextAlign.Center)
        }
    }
}
