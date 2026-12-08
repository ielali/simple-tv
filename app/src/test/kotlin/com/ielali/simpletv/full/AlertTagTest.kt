package com.ielali.simpletv.full

import org.junit.Assert.assertTrue
import org.junit.Test

/** The red Offline and Ended tags (M7b review fix 11): F2's 18 sp floor, Arabic included. */
class AlertTagTest {
    @Test
    fun `alert tags are at least 18 sp`() {
        assertTrue(AlertTagSize.value >= 18f)
    }
}
