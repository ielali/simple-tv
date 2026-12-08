package com.ielali.simpletv.full

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Anything opaque over full screen stops YouTube's player rather than be drawn over it (ADR-024, ADR-036). */
class PlayerCoverTest {

    @Test
    fun `nothing over full screen leaves the player`() {
        assertFalse(PlayerCover().covered)
    }

    @Test
    fun `each screen over full screen covers the player`() {
        listOf(
            PlayerCover(options = true),
            PlayerCover(reorder = true),
            PlayerCover(signInCode = true),
            PlayerCover(pinPad = true),
            PlayerCover(modeDialog = true),
            PlayerCover(form = true),
        ).forEach { assertTrue(it.toString(), it.covered) }
    }
}
