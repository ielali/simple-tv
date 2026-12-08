package com.ielali.simpletv.full

/**
 * What is over full screen (ADR-036): channel Options or Move, the sign-in code ("Forgot PIN?"), the
 * PIN pad, the TV mode dialog, a form typed on the TV. Any of them [covered]s the player: YouTube's
 * is then let go rather than drawn over (ADR-024), and built again, with its own deadline, after.
 */
data class PlayerCover(
    val options: Boolean = false,
    val reorder: Boolean = false,
    val signInCode: Boolean = false,
    val pinPad: Boolean = false,
    val modeDialog: Boolean = false,
    val form: Boolean = false,
) {
    val covered: Boolean get() = options || reorder || signInCode || pinPad || modeDialog || form
}
