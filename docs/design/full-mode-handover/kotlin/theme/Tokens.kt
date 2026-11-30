package app.telly.tv.full.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Telly Full mode design tokens, taken from design/Tokens.dc.html.
 * Dark only. Navy, gold and the D2 mark are shared with the caregiver web page.
 * Verify the androidx.tv material3 API against the version in the project before use.
 */
object TellyColors {
    val Ground = Color(0xFF0B1220)      // screen background, same as the TV banner
    val Card = Color(0xFF1F2C4A)        // rows, cards (1.35:1 on Ground)
    val Selected = Color(0xFF3C557A)    // active tab, selected category or chip; also Guide cell outline (1 dp)
    val Dialog = Color(0xFF101A2E)      // dialogs and the now-playing banner (solid, never see-through)
    val Scrim = Color(0xFF070C16)       // behind dialogs
    val Line = Color(0xFF2B4162)        // borders, empty bars, logo face
    val LineDashed = Color(0xFF3C557A)  // dashed "add" slots, secondary button outline
    val Outline = Color(0xFFAAB4C6)     // empty PIN dots (8.3:1 on Dialog)
    val Text = Color(0xFFF2F4F8)        // text, and the focus fill
    val TextOnFocus = Ground            // dark text on a focused (white) item
    val TextOnFocusMuted = Color(0xFF47546B)
    val Muted = Color(0xFFAAB4C6)       // secondary text, 8:1 on Ground
    val Primary = Color(0xFF2464EC)     // main action only, white text. Never used for "selected"
    val OnPrimary = Color(0xFFFFFFFF)
    val Gold = Color(0xFFFFC857)        // channel numbers, Resume, next free number, the Guide now line
    val Sky = Color(0xFF8CBCFC)         // live source, progress
    val Violet = Color(0xFFAC8CFC)      // YouTube source
    val Mint = Color(0xFFDCFCEC)        // on now
    val MintInk = Color(0xFF0F7A43)
    val Alert = Color(0xFFFF9C9C)       // wrong PIN, offline
}

object TellyDimens {
    // Frames are designed at 960x540 dp (1920x1080 px at Android TV density).
    val SafeSideH = 48.dp
    val SafeSideV = 27.dp
    val GapS = 6.dp
    val GapM = 12.dp
    val GapL = 24.dp
    val RadiusCard = 16.dp
    val RadiusDialog = 24.dp
    const val FocusScale = 1.06f        // the one lift, on every focusable item. No rings
    val MinTarget = 44.dp
}

object TellyType {
    val Title = 32.sp        // line 40, weight 700
    val Section = 24.sp      // line 28, weight 600
    val Body = 20.sp         // line 28, weight 500
    val Caption = 16.sp      // line 20, weight 500, the floor: nothing smaller
    val CaptionArabic = 18.sp // line 22. Arabic reads smaller beside Latin capitals, so its floor is 18
}

/**
 * The focus rule used everywhere, blue buttons included: white fill, dark text, 6% lift.
 * Use sp for text and heightIn(min = ...) for rows, never a fixed height, so the system
 * font scale can grow them. Test at fontScale 1.3.
 */
object TellyFocus {
    val FocusedContainer = TellyColors.Text
    val FocusedContent = TellyColors.TextOnFocus
}
