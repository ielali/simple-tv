package com.ielali.simpletv.config

import com.ielali.simpletv.data.AppSettings
import com.ielali.simpletv.guard.Guard
import com.ielali.simpletv.guard.GuardKeys
import com.ielali.simpletv.guard.KeyLogEntry
import com.ielali.simpletv.guard.PickerStatus
import com.ielali.simpletv.guard.RememberResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardViewsTest {

    private class FakeGuard(override val available: Boolean) : Guard {
        override fun isServiceEnabled() = available
        override fun canSelfManage() = available
        override fun apply(enabled: Boolean) = true
        override fun ensureEnabledIfWanted(wanted: Boolean) = Unit
        override fun picker() = if (available) PickerStatus(10L, "Pressed OK", 5L, true) else PickerStatus()
        override suspend fun rememberPicker() = RememberResult.SAVED
        override suspend fun forgetPicker() = Unit
        override fun youtubeScreen(): JsonElement? = null
    }

    private val json = Json { encodeDefaults = true; explicitNulls = false }
    private val settings = AppSettings(guardBlockedKeys = listOf(GuardKeys.CHANNEL_UP + 1000))

    private fun statusJson(guard: Guard) =
        json.encodeToJsonElement(GuardViews.GuardStatus.serializer(), GuardViews.status(guard, settings, 42L) { "KEY_$it" }).jsonObject

    @Test
    fun `a build with the guard says it is available and keeps every field`() {
        val view = statusJson(FakeGuard(available = true))
        assertTrue(view.getValue("available").jsonPrimitive.boolean)
        assertEquals(
            setOf(
                "guardEnabled", "serviceEnabled", "canSelfManage", "pausedUntil", "now", "blockedKeys",
                "youtubePickerAt", "youtubePickerAction", "youtubePickerLearnedAt", "youtubePickerSupported", "available",
            ),
            view.keys,
        )
        assertEquals("Pressed OK", view.getValue("youtubePickerAction").jsonPrimitive.content)
        val keys = GuardViews.status(FakeGuard(available = true), settings, 42L) { "KEY_$it" }.blockedKeys
        assertEquals(listOf(GuardViews.KeyName(GuardKeys.CHANNEL_UP + 1000, "KEY_${GuardKeys.CHANNEL_UP + 1000}")), keys)
    }

    @Test
    fun `a build without the guard says it is not available`() {
        val view = statusJson(FakeGuard(available = false))
        assertFalse(view.getValue("available").jsonPrimitive.boolean)
        assertFalse(view.getValue("serviceEnabled").jsonPrimitive.boolean)
    }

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
}
