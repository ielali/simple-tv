package com.ielali.simpletv.tv

import kotlin.test.Test
import kotlin.test.assertFalse

class HiddenRevealTest {
    @Test fun `a PIN changed or removed on the page hides what the old one showed`() {
        val r = HiddenReveal()
        r.show()
        r.pinChanged()
        assertFalse(r.shown.value)
    }
}
