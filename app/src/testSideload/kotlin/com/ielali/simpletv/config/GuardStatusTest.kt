package com.ielali.simpletv.config

import com.ielali.simpletv.data.AppSettings
import com.ielali.simpletv.guard.PickerStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sideload build's /api/guard keeps every field the page reads, and says the guard is there. */
class GuardStatusTest {

    private val settings = AppSettings(guardPausedUntil = 99L, guardBlockedKeys = listOf(1234))
    private val status = GuardRoutes.status(settings, 42L, true, false, PickerStatus(10L, "Pressed OK", 5L, true)) { "KEY_$it" }

    @Test
    fun `every field is kept and the guard is available`() {
        val view = Json { encodeDefaults = true; explicitNulls = false }
            .encodeToJsonElement(GuardRoutes.GuardStatus.serializer(), status).jsonObject
        assertEquals(
            setOf(
                "guardEnabled", "serviceEnabled", "canSelfManage", "pausedUntil", "now", "blockedKeys",
                "youtubePickerAt", "youtubePickerAction", "youtubePickerLearnedAt", "youtubePickerSupported", "available",
            ),
            view.keys,
        )
        assertTrue(view.getValue("available").jsonPrimitive.boolean)
    }

    @Test
    fun `values come from the settings, the service and the picker`() {
        assertEquals(99L, status.pausedUntil)
        assertEquals(listOf(GuardRoutes.KeyName(1234, "KEY_1234")), status.blockedKeys)
        assertEquals("Pressed OK", status.youtubePickerAction)
        assertEquals(5L, status.youtubePickerLearnedAt)
    }
}
