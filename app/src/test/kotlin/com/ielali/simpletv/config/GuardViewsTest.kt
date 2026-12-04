package com.ielali.simpletv.config

import com.ielali.simpletv.data.AppSettings
import com.ielali.simpletv.guard.GuardKeys
import com.ielali.simpletv.guard.KeyLogEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardViewsTest {

    private val settings = AppSettings(guardBlockedKeys = listOf(GuardKeys.CHANNEL_UP + 1000))

    private val home = KeyLogEntry(1L, GuardKeys.HOME, "KEYCODE_HOME", "app", "SYSTEM")
    private val assist = KeyLogEntry(2L, GuardKeys.ASSIST, "KEYCODE_ASSIST", "app", "SYSTEM")

    @Test
    fun `with the guard HOME returns to Telly and the assistant is blocked`() {
        val (h, a) = GuardViews.keyRows(listOf(home, assist), settings, guarded = true)
        assertTrue(h.returnsHome)
        assertTrue(a.blockedByDefault)
    }

    @Test
    fun `without the guard no button is blocked or brings Telly back`() {
        val blocked = KeyLogEntry(3L, GuardKeys.CHANNEL_UP + 1000, "KEYCODE_X", "app", "SYSTEM")
        val rows = GuardViews.keyRows(listOf(home, assist, blocked), settings, guarded = false)
        assertTrue(rows.none { it.returnsHome || it.blockedByDefault || it.blocked || it.blockable })
    }

    @Test
    fun `a Menu button shows its job in both builds`() {
        val spare = KeyLogEntry(4L, 174, "KEYCODE_BOOKMARK", "app", "HANDLED")
        for (guarded in listOf(true, false)) {
            val row = GuardViews.keyRows(listOf(spare), AppSettings(menuButtons = listOf(174)), guarded).single()
            assertEquals("menu", row.role)
            assertTrue(row.assignable)
        }
    }
}
