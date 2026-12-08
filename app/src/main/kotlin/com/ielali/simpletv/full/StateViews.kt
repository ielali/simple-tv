package com.ielali.simpletv.full

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ielali.simpletv.R
import com.ielali.simpletv.data.RefreshFailure
import com.ielali.simpletv.data.SourceProblem
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.full.theme.TellyDimens
import com.ielali.simpletv.full.theme.TellyType
import com.ielali.simpletv.tv.EndedButton
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/*
 * The states M7b adds (boards Sources-offline, State-expired, State-empty), shared by Live TV, Films
 * and Series. They only draw; keys go to the controllers through the shell.
 */

/** The alert tags' size: F2's floor for body text, which Arabic needs as much as English. */
internal val AlertTagSize = 18.sp

/** The red tag of a source in trouble: "Offline" or "Ended". */
@Composable
internal fun AlertTag(text: String) {
    Text(
        text, color = TellyColors.Ground, fontSize = AlertTagSize, fontWeight = FontWeight.Bold, maxLines = 1,
        modifier = Modifier.background(TellyColors.Alert, RoundedCornerShape(999.dp)).padding(horizontal = 12.dp),
    )
}

/** A pill button with the one focus look; outlined when it is not focused (the boards' secondary button). */
@Composable
internal fun StateButton(text: String, focused: Boolean, onClick: () -> Unit, small: Boolean = false) {
    val shape = RoundedCornerShape(999.dp)
    TellySurface(
        focused = focused,
        modifier = Modifier.heightIn(min = if (small) TellyDimens.MinTarget else 48.dp)
            .then(if (focused) Modifier else Modifier.border(2.dp, TellyColors.LineDashed, shape))
            .semantics { role = Role.Button; onClick { onClick(); true } },
    ) { ink ->
        Text(
            text, color = ink, fontSize = if (small) 18.sp else TellyType.Body, fontWeight = FontWeight.SemiBold, maxLines = 1,
            modifier = Modifier.padding(horizontal = if (small) 22.dp else 24.dp),
        )
    }
}

/** What a card on Sources says of its trouble, in place of its counts. */
@Composable
internal fun problemLine(p: SourceProblem): String = stringResource(
    when (p.kind) {
        RefreshFailure.ENDED -> R.string.source_ended
        RefreshFailure.REFUSED -> R.string.source_refused
        RefreshFailure.UNREACHABLE -> R.string.source_offline
    },
)

/** When it last updated, in the TV's language: "Last updated 3 hours ago", or "Never updated". */
@Composable
internal fun lastUpdate(p: SourceProblem): String {
    val locale = LocalConfiguration.current.locales[0]
    return if (p.lastGood > 0) stringResource(R.string.source_last_update, ago(p.lastGood, System.currentTimeMillis(), locale))
    else stringResource(R.string.source_never_updated)
}

/**
 * Board Sources-offline: the bar under the focused card of a subscription that did not answer, or
 * would not let the TV in. Its channels stay in My channels; Try again asks it again.
 */
@Composable
internal fun OfflineBar(
    name: String,
    p: SourceProblem,
    focused: Boolean,
    retrying: Boolean,
    onTry: () -> Unit,
    modifier: Modifier = Modifier.padding(top = 18.dp, end = TellyDimens.SafeSideH),
    /** Where no card says when it last updated (Categories), the bar says it. */
    withLastUpdate: Boolean = false,
) {
    Row(
        modifier.fillMaxWidth()
            .background(TellyColors.Dialog, RoundedCornerShape(TellyDimens.RadiusCard))
            .border(1.dp, TellyColors.Line, RoundedCornerShape(TellyDimens.RadiusCard))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AlertTag(stringResource(R.string.offline_tag))
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(if (p.kind == RefreshFailure.REFUSED) R.string.offline_refused else R.string.offline_unreachable, name),
                color = TellyColors.Text, fontSize = 18.sp,
            )
            if (withLastUpdate) Text(lastUpdate(p), color = TellyColors.Muted, fontSize = 18.sp, maxLines = 1)
        }
        StateButton(stringResource(if (retrying) R.string.state_trying else R.string.state_try_again), focused, onTry, small = true)
    }
}

/**
 * Board State-expired: the provider has ended [name]. The day it ended when the provider gave one;
 * Try again and Subscriptions, start to end. Channels from other sources still play.
 */
@Composable
internal fun Ended(
    name: String,
    p: SourceProblem?,
    focus: EndedButton?,
    retrying: Boolean,
    onTry: () -> Unit,
    onSubscriptions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.widthIn(max = 680.dp).padding(top = 36.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AlertTag(stringResource(R.string.ended_tag))
        val title = p?.endedOn?.let { stringResource(R.string.ended_on, endDay(it)) } ?: stringResource(R.string.ended_title)
        Text(title, color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.ended_body, name), color = Color(0xFFD9DFEB), fontSize = TellyType.Body)
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StateButton(stringResource(if (retrying) R.string.state_trying else R.string.state_try_again), focus == EndedButton.TRY_AGAIN, onTry)
            StateButton(stringResource(R.string.ended_subscriptions), focus == EndedButton.SUBSCRIPTIONS, onSubscriptions)
        }
    }
}

/** "12 March", with the year when it is not this one; in the TV's language, ASCII digits (ADR-035). */
@Composable
private fun endDay(ms: Long): String {
    val tv = LocalConfiguration.current.locales[0]
    val locale = Locale.Builder().setLocale(tv).setUnicodeLocaleKeyword("nu", "latn").build()
    val year = Calendar.getInstance().apply { timeInMillis = ms }.get(Calendar.YEAR)
    val pattern = if (year == Calendar.getInstance().get(Calendar.YEAR)) "d MMMM" else "d MMMM yyyy"
    return SimpleDateFormat(pattern, locale).format(Date(ms))
}

/**
 * Board State-empty, in the channels' column: the provider lists [category] but it has no channels.
 * It says when the next update runs, when that is known; Back to categories is its one button.
 */
@Composable
internal fun EmptyCategory(category: String, nextUpdate: Long?, focused: Boolean, onBack: () -> Unit) {
    Column(Modifier.widthIn(max = 620.dp).padding(top = 8.dp, start = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.empty_title, category), color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.Bold)
        nextUpdate?.let { Text(stringResource(R.string.empty_body, clock(it)), color = Color(0xFFD9DFEB), fontSize = TellyType.Body) }
        StateButton(stringResource(R.string.empty_back), focused, onBack)
    }
}
