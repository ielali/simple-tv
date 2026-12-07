package com.ielali.simpletv.full

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.ielali.simpletv.R
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.full.theme.TellyDimens
import com.ielali.simpletv.full.theme.TellyType
import com.ielali.simpletv.tv.FormField
import com.ielali.simpletv.tv.FormKind
import com.ielali.simpletv.tv.FormProblem
import com.ielali.simpletv.tv.QrCodeView
import com.ielali.simpletv.tv.TvFormState

/** What a tap or TalkBack's activate does on the form: a field by its index, or Connect. */
class FormTaps(val field: (Int) -> Unit = {}, val connect: () -> Unit = {}, val type: (String) -> Unit = {}, val done: () -> Unit = {})

/**
 * The phone's way in to a form typed on the TV (F1): its QR code and the page's address, or, with the
 * setup page off (Q6), where to turn it on. [url] null means the page is off, or the TV has no network
 * address ([offline]).
 */
data class PhoneLink(val url: String?, val address: String, val offline: Boolean = false)

/**
 * Typing on the TV (M7, boards Typing, Typing-filled, Run-wrong): the fields on the start side, the
 * phone's QR code on the end side, the keys at the bottom. Draws [TvForm]'s state; the remote's keys
 * go to it, and while a field is typed the system keyboard and the field have them.
 */
@Composable
fun TypingForm(state: TvFormState, phone: PhoneLink, taps: FormTaps) {
    val title = stringResource(formTitle(state.kind))
    Column(
        Modifier.fillMaxSize().background(TellyColors.Ground)
            .padding(start = TellyDimens.SafeSideH, end = TellyDimens.SafeSideH, top = TellyDimens.SafeSideV, bottom = TellyDimens.SafeSideV)
            .semantics { paneTitle = title },
    ) {
        Row(Modifier.height(44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = TellyColors.Muted, modifier = Modifier.size(28.dp))
            Text(title, color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Clock()
        }
        Row(Modifier.padding(top = 14.dp).weight(1f), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
            Column(Modifier.width(440.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.kind.fields.forEachIndexed { i, f -> FormFieldRow(state, i, f, taps) }
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    // The main action: blue, white when focused (ADR-036's colour roles).
                    val onIt = state.onConnect && !state.editing
                    Box(
                        Modifier.heightIn(min = 48.dp).scale(if (onIt) TellyDimens.FocusScale else 1f)
                            .background(if (onIt) TellyColors.Text else TellyColors.Primary, RoundedCornerShape(999.dp))
                            .semantics { role = Role.Button; onClick { taps.connect(); true } },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(if (state.busy) R.string.form_connecting else R.string.form_connect),
                            color = if (onIt) TellyColors.TextOnFocus else TellyColors.OnPrimary, fontSize = TellyType.Body,
                            fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 24.dp),
                        )
                    }
                    if (state.fromPhone && !state.busy) {
                        Text(
                            stringResource(R.string.form_from_phone), color = TellyColors.MintInk, fontSize = captionSize(), fontWeight = FontWeight.Bold,
                            modifier = Modifier.background(TellyColors.Mint, RoundedCornerShape(999.dp)).padding(horizontal = 12.dp, vertical = 2.dp),
                        )
                    }
                }
                state.problem?.let {
                    Text(stringResource(problemText(it)), color = TellyColors.Alert, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            PhonePanel(phone, Modifier.weight(1f))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            when {
                state.editing -> KeyHint(stringResource(R.string.hint_back), stringResource(R.string.hint_done))
                state.onConnect -> KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.form_connect))
                else -> KeyHint(stringResource(R.string.hint_ok), stringResource(R.string.hint_type))
            }
            Spacer(Modifier.width(20.dp))
            if (!state.editing) KeyHint(stringResource(R.string.hint_back), stringResource(R.string.hint_cancel))
        }
    }
}

@Composable
private fun FormFieldRow(state: TvFormState, i: Int, f: FormField, taps: FormTaps) {
    val label = stringResource(fieldLabel(f))
    val focused = state.focus == i && !state.busy
    val editing = focused && state.editing
    Column {
        Text(label, color = TellyColors.Muted, fontSize = captionSize())
        val shape = RoundedCornerShape(12.dp)
        Box(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).scale(if (focused && !editing) TellyDimens.FocusScale else 1f)
                .background(if (focused) TellyColors.Text else TellyColors.Card, shape)
                .semantics { role = Role.Button; contentDescription = label; onClick { taps.field(i); true } }
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (editing) EditingField(state.value(f), f, taps)
            else {
                val v = state.value(f)
                Text(
                    if (f.secret) "•".repeat(v.length.coerceAtMost(16)) else v,
                    color = if (focused) TellyColors.TextOnFocus else TellyColors.Text, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    // Addresses, names and passwords read left to right in every language (handover section 6).
                    style = TextStyle(textDirection = TextDirection.Ltr),
                )
            }
        }
    }
}

/** The field the system keyboard fills (F1); Done or BACK ends the typing. */
@Composable
private fun EditingField(initial: String, f: FormField, taps: FormTaps) {
    var text by remember(f) { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(f) { focus.requestFocus(); keyboard?.show() }
    BasicTextField(
        value = text, onValueChange = { text = it; taps.type(it) }, singleLine = true,
        textStyle = TextStyle(color = TellyColors.TextOnFocus, fontSize = TellyType.Body, fontWeight = FontWeight.SemiBold, textDirection = TextDirection.Ltr),
        cursorBrush = SolidColor(TellyColors.Ground),
        visualTransformation = if (f.secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = when (f) {
                FormField.ADDRESS -> KeyboardType.Uri
                FormField.PASSWORD -> KeyboardType.Password
                else -> KeyboardType.Text
            },
            autoCorrectEnabled = false, imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { keyboard?.hide(); taps.done() }),
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
    )
}

/** The QR code and address that let a phone type instead, or where to turn the page on (Q6). */
@Composable
internal fun PhonePanel(phone: PhoneLink, modifier: Modifier = Modifier, qrSize: Int = 172) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (phone.url == null) {
            Text(
                stringResource(if (phone.offline) R.string.form_offline else R.string.form_page_off), color = TellyColors.Muted, fontSize = 18.sp,
                modifier = Modifier.widthIn(max = 300.dp).background(TellyColors.Card, RoundedCornerShape(TellyDimens.RadiusCard)).padding(16.dp),
            )
            return@Column
        }
        QrCodeView(text = phone.url, size = qrSize.dp)
        Text(stringResource(R.string.form_or_phone), color = TellyColors.Muted, fontSize = 18.sp)
        Text(phone.address, color = TellyColors.Sky, fontSize = 22.sp, fontWeight = FontWeight.Bold, style = TextStyle(textDirection = TextDirection.Ltr))
    }
}

private fun formTitle(kind: FormKind) = when (kind) {
    FormKind.ADD_SUBSCRIPTION -> R.string.form_add_subscription
    FormKind.FILTER -> R.string.filter
}

private fun fieldLabel(f: FormField) = when (f) {
    FormField.ADDRESS -> R.string.form_address
    FormField.USERNAME -> R.string.form_username
    FormField.PASSWORD -> R.string.form_password
    FormField.FILTER -> R.string.filter_field
}

private fun problemText(p: FormProblem) = when (p) {
    FormProblem.ADDRESS_MISSING -> R.string.form_problem_address_missing
    FormProblem.ADDRESS_BAD -> R.string.form_problem_address_bad
    FormProblem.LOGIN_MISSING -> R.string.form_problem_login_missing
    FormProblem.LOGIN -> R.string.form_problem_login
    FormProblem.ADDRESS -> R.string.form_problem_address
    FormProblem.UNREACHABLE -> R.string.form_problem_unreachable
    FormProblem.EXPIRED -> R.string.form_problem_expired
    FormProblem.ACCOUNT -> R.string.form_problem_account
    FormProblem.RESTORING -> R.string.form_problem_restoring
    FormProblem.OTHER -> R.string.form_problem_other
}
