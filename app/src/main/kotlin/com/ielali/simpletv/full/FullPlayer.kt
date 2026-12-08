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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.tv.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ielali.simpletv.R
import com.ielali.simpletv.data.NowNext
import com.ielali.simpletv.full.theme.TellyColors
import com.ielali.simpletv.full.theme.TellyDimens
import com.ielali.simpletv.full.theme.TellyType
import com.ielali.simpletv.tv.CategoryKind
import com.ielali.simpletv.tv.LiveChannel
import com.ielali.simpletv.tv.MiniList
import com.ielali.simpletv.tv.PlayOrigin
import com.ielali.simpletv.tv.Player
import com.ielali.simpletv.tv.PlayerStage

/**
 * Full mode's full-screen playback (M3 slice 5, boards Loading, Playing, No-signal): the picture
 * edge to edge and, over it, only solid panels (ADR-036: nothing see-through over playing video).
 * [digits] are number keys typed and not yet tuned. A YouTube channel plays in [youtube], YouTube's
 * own player, which nothing may cover (M7b slice 4): the banner, the digits and the channel list make
 * room beside it instead, and while [covered] (Options open over it) it is not shown at all.
 */
@Composable
fun FullPlayer(
    p: Player,
    digits: String,
    nowNext: NowNext?,
    list: MiniList? = null,
    tapList: (Int) -> Unit = {},
    youtube: (@Composable (Modifier) -> Unit)? = null,
    covered: Boolean = false,
    video: @Composable () -> Unit,
) {
    if (p.channel.youtube) {
        YouTubePlayer(p, digits, nowNext, list, tapList, youtube, covered)
        return
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        video()
        // With the channel list open, Loading, No signal and the rest are laid out beside it, toward the
        // end side, so their words are never under the panel (A2).
        Box(Modifier.fillMaxSize().padding(start = if (list != null) MiniListWidth else 0.dp)) {
            when (p.stage) {
                PlayerStage.LOADING -> Loading(p.channel)
                // The channel list takes the start side: no banner beside it.
                PlayerStage.PLAYING -> if (p.banner && list == null) Banner {
                    if (p.channel.queue) QueueBanner(p, backTo(p, digits)) else PlayingBanner(p.channel, nowNext, backTo(p, digits))
                }
                PlayerStage.NO_SIGNAL -> {
                    Box(Modifier.fillMaxSize().background(TellyColors.Scrim))
                    Banner { Notice(p.channel, R.string.player_no_signal, R.string.player_no_signal_body, spinner = true, backTo(p, digits)) }
                }
                PlayerStage.EMPTY -> {
                    // Nothing to play yet: the tile above the banner, and the TV looks again each minute (A2).
                    Box(Modifier.fillMaxSize().background(TellyColors.Ground).padding(bottom = 200.dp), contentAlignment = Alignment.Center) { LogoTile(p.channel, 160.dp) }
                    Banner {
                        Notice(p.channel, if (p.checking) R.string.checking_films else R.string.no_films, R.string.queue_empty_body, spinner = p.checking, backTo(p, digits))
                    }
                }
                // Only YouTube channels go to the YouTube app.
                PlayerStage.IN_APP, PlayerStage.NO_APP -> Unit
            }
        }
        // Board Mini-list: solid, on the start side, the picture playing on beside it.
        list?.let { MiniListView(it, tapList) }
        if (digits.isNotEmpty()) Digits(digits, Modifier.align(Alignment.TopEnd))
    }
}

/** The arrow toward the start side, which opens the channel list: LEFT, or RIGHT in Arabic. */
@Composable
private fun listKey(): String =
    stringResource(if (LocalLayoutDirection.current == LayoutDirection.Rtl) R.string.hint_right else R.string.hint_left)

/** Where BACK goes: Search for a channel played from its results, Live TV otherwise. */
/** What BACK does on the banner: cancels typed digits first (Q6), then returns where playback came from. */
private fun backTo(p: Player, digits: String): Int = when {
    digits.isNotEmpty() -> R.string.hint_cancel
    p.origin == PlayOrigin.GUIDE -> R.string.tab_guide
    p.place.category.kind == CategoryKind.SEARCH -> R.string.tab_search
    else -> R.string.tab_live
}

/** No picture yet (board Loading): one spinner, the channel's name, and what the keys do meanwhile. */
@Composable
private fun Loading(ch: LiveChannel) {
    Box(Modifier.fillMaxSize().background(TellyColors.Ground)) {
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Spinner(72)
            Text(stringResource(R.string.player_loading, ch.name), color = TellyColors.Text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text(
                ch.number?.let { stringResource(R.string.player_loading_number, it) } ?: stringResource(R.string.player_loading_plain),
                color = Color(0xFFD9DFEB), fontSize = TellyType.Body,
            )
        }
        Row(
            Modifier.align(Alignment.BottomStart).padding(start = TellyDimens.SafeSideH, bottom = TellyDimens.SafeSideV),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            KeyHint(stringResource(R.string.hint_back), stringResource(R.string.hint_cancel))
            KeyHint(stringResource(R.string.hint_up_down), stringResource(R.string.hint_channel))
        }
    }
}

/**
 * A YouTube channel full screen (M7b slice 4): YouTube's player with nothing over it. The banner (or
 * Loading, or No signal) is a band below it, typed digits a band above it, the channel list a panel
 * beside it; the player shrinks to the room they leave, as Simple mode's does (ADR-024). Handed to
 * the YouTube app, or with none on the TV, the channel's tile and what OK does.
 */
@Composable
private fun YouTubePlayer(
    p: Player,
    digits: String,
    nowNext: NowNext?,
    list: MiniList?,
    tapList: (Int) -> Unit,
    youtube: (@Composable (Modifier) -> Unit)?,
    covered: Boolean,
) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when (p.stage) {
            PlayerStage.IN_APP, PlayerStage.NO_APP -> {
                Box(Modifier.fillMaxSize().background(TellyColors.Ground).padding(bottom = 200.dp), contentAlignment = Alignment.Center) { LogoTile(p.channel, 160.dp) }
                val inApp = p.stage == PlayerStage.IN_APP
                Banner {
                    Notice(
                        p.channel, if (inApp) R.string.player_in_app else R.string.player_no_app,
                        if (inApp) R.string.player_in_app_body else R.string.player_no_app_body,
                        spinner = false, backTo(p, digits), ok = if (inApp) R.string.hint_open_again else R.string.hint_play_here,
                    )
                }
                if (digits.isNotEmpty()) Digits(digits, Modifier.align(Alignment.TopEnd))
            }
            else -> {
                val band = p.stage != PlayerStage.PLAYING || (p.banner && list == null)
                // A column, not layers: the digits' row and the band take their own room and the player
                // the rest, from the first frame on. Nothing is ever drawn over YouTube's player (ADR-024).
                Column(Modifier.fillMaxSize()) {
                    if (digits.isNotEmpty()) Box(Modifier.fillMaxWidth()) { Digits(digits, Modifier.align(Alignment.TopEnd)) }
                    Box(Modifier.weight(1f).fillMaxWidth().padding(start = if (list != null) MiniListWidth else 0.dp)) {
                        if (!covered && youtube != null) youtube(Modifier.fillMaxSize())
                    }
                    if (band) {
                        BannerPanel {
                            when (p.stage) {
                                PlayerStage.NO_SIGNAL -> Notice(p.channel, R.string.player_no_signal, R.string.player_no_signal_body, spinner = true, backTo(p, digits))
                                PlayerStage.PLAYING -> PlayingBanner(p, nowNext, backTo(p, digits))
                                else -> Notice(
                                    p.channel, stringResource(R.string.player_loading, p.channel.name), stringResource(R.string.player_loading_plain),
                                    spinner = true, backTo(p, digits),
                                )
                            }
                        }
                    }
                }
            }
        }
        list?.let { MiniListView(it, tapList) }
    }
}

/** A YouTube playlist's banner (ADR-023): the video playing, and its keys; else the channel's. */
@Composable
private fun PlayingBanner(p: Player, nowNext: NowNext?, back: Int) {
    if (p.channel.playlist) QueueBanner(p, back) else PlayingBanner(p.channel, nowNext, back)
}

/** The solid panel along the bottom that every banner uses. */
@Composable
internal fun Banner(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { BannerPanel(content) }
}

/** The banner's panel itself, for a layout that gives it its own room (YouTube's player). */
@Composable
private fun BannerPanel(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(min = 200.dp).background(TellyColors.Dialog)) {
        // The top edge runs the screen's full width, as the boards draw it.
        Box(Modifier.fillMaxWidth().height(1.dp).background(TellyColors.Line))
        Column(Modifier.padding(start = TellyDimens.SafeSideH, end = TellyDimens.SafeSideH, top = 28.dp, bottom = TellyDimens.SafeSideV)) {
            content()
        }
    }
}

/**
 * The channel's line: its tile, number, LIVE when the guide has a programme, chips and name. [name]
 * false leaves the name to the big title below, so it is not said twice.
 */
@Composable
private fun ChannelLine(ch: LiveChannel, live: Boolean, name: Boolean = true, end: @Composable () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        LogoTile(ch, 40.dp)
        ch.number?.let { Pill(it.toString(), TellyColors.Gold, TellyColors.Ground, ltr = true) }
        if (ch.number == null) ProviderNumber(ch.providerNumber, small = false)
        if (live) Pill(stringResource(R.string.live_badge), TellyColors.Mint, TellyColors.MintInk)
        ch.chips.forEach { Chip(it, focused = false) }
        if (name) {
            Text(
                ch.name, color = TellyColors.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        end()
    }
}

/**
 * A film or series channel's banner (M5 Q9): the channel, the film or episode playing, Paused while
 * OK holds it, and what Left, Right and OK do there (ADR-019).
 */
@Composable
private fun QueueBanner(p: Player, back: Int) {
    ChannelLine(p.channel, live = false, name = p.title != null) {
        if (p.paused) Pill(stringResource(R.string.film_paused), TellyColors.Gold, TellyColors.Ground)
        Text(
            clock(System.currentTimeMillis()), color = TellyColors.Text, fontSize = TellyType.Section, fontWeight = FontWeight.SemiBold,
            style = TextStyle(textDirection = TextDirection.Ltr),
        )
    }
    Text(
        p.title ?: p.channel.name, color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.Bold,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp),
    )
    Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        KeyHint(stringResource(R.string.hint_left_right), stringResource(R.string.hint_next_back))
        KeyHint(stringResource(R.string.hint_ok), stringResource(if (p.paused) R.string.hint_carry_on else R.string.hint_pause))
        KeyHint(stringResource(R.string.hint_up_down), stringResource(R.string.hint_channel))
        KeyHint(stringResource(R.string.hint_menu), stringResource(R.string.options_title))
        KeyHint(stringResource(R.string.hint_back), stringResource(back))
    }
}

/** Board Playing: what is on, how far through, what is next. */
@Composable
private fun PlayingBanner(ch: LiveChannel, guide: NowNext?, back: Int) {
    val now = guide?.now
    ChannelLine(ch, live = now != null, name = now != null) {
        Text(
            clock(System.currentTimeMillis()), color = TellyColors.Text, fontSize = TellyType.Section, fontWeight = FontWeight.SemiBold,
            style = TextStyle(textDirection = TextDirection.Ltr),
        )
    }
    Text(
        now?.title ?: ch.name, color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.Bold,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp),
    )
    if (now != null) {
        val nowMs = System.currentTimeMillis()
        val through = ((nowMs - now.start) * 100 / (now.stop - now.start).coerceAtLeast(1)).toInt().coerceIn(0, 100)
        Text(
            listOf(stringResource(R.string.live_times, clock(now.start), clock(now.stop)), stringResource(R.string.live_through, through)).joinToString(" · "),
            color = Color(0xFFD9DFEB), fontSize = 18.sp, maxLines = 1,
        )
        Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(6.dp).background(TellyColors.Line, RoundedCornerShape(999.dp))) {
            Box(Modifier.fillMaxWidth(through / 100f).height(6.dp).background(TellyColors.Sky, RoundedCornerShape(999.dp)))
        }
    }
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        // What is next takes the room the hints leave; with nothing next the hints still sit at the end.
        val next = guide?.next
        if (next != null) {
            Text(
                stringResource(R.string.live_next, next.title, clock(next.start)), color = Color(0xFFD9DFEB), fontSize = 18.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 20.dp),
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        // The board's "OK My channels" became the start-side arrow (M7b Q1): OK shows this banner.
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            KeyHint(stringResource(R.string.hint_up_down), stringResource(R.string.hint_channel))
            if (!ch.playlist) KeyHint(listKey(), stringResource(R.string.option_channel_list))
            KeyHint(stringResource(R.string.hint_menu), stringResource(R.string.options_title))
            KeyHint(stringResource(R.string.hint_back), stringResource(back))
        }
    }
}

/** Boards No-signal and its kin: the channel, what is wrong, and that changing channel still works. */
@Composable
private fun Notice(ch: LiveChannel, title: Int, body: Int, spinner: Boolean, back: Int, ok: Int? = null) =
    Notice(ch, stringResource(title), stringResource(body), spinner, back, ok)

/** [ok]: what OK does here, when it does something. */
@Composable
private fun Notice(ch: LiveChannel, title: String, body: String, spinner: Boolean, back: Int, ok: Int? = null) {
    ChannelLine(ch, live = false) { if (spinner) Spinner(40) }
    Text(title, color = TellyColors.Text, fontSize = TellyType.Title, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
    Text(body, color = Color(0xFFD9DFEB), fontSize = 18.sp)
    Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        ok?.let { KeyHint(stringResource(R.string.hint_ok), stringResource(it)) }
        KeyHint(stringResource(R.string.hint_up_down), stringResource(R.string.hint_channel))
        KeyHint(stringResource(R.string.hint_back), stringResource(back))
    }
}

/** Number keys being typed: Simple mode's tuner, drawn at Full mode's size (F3). */
@Composable
internal fun Digits(digits: String, modifier: Modifier = Modifier) {
    Row(
        modifier.padding(top = TellyDimens.SafeSideV, end = TellyDimens.SafeSideH).background(TellyColors.Dialog, RoundedCornerShape(TellyDimens.RadiusCard))
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(stringResource(R.string.hint_channel), color = TellyColors.Muted, fontSize = TellyType.Section, fontWeight = FontWeight.SemiBold)
        Text(
            digits + "_", color = TellyColors.Gold, fontSize = 48.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, style = TextStyle(textDirection = TextDirection.Ltr), modifier = Modifier.widthIn(min = 120.dp),
        )
    }
}

@Composable
internal fun Spinner(size: Int) {
    CircularProgressIndicator(color = TellyColors.Gold, trackColor = TellyColors.Line, strokeWidth = 5.dp, modifier = Modifier.size(size.dp))
}
