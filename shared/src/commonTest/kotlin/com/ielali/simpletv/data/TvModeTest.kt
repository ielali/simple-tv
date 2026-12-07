package com.ielali.simpletv.data

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TvModeTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun `settings without a mode open in Simple mode`() {
        val s = json.decodeFromString(AppSettings.serializer(), """{"guardEnabled": true, "showClock": false}""")
        assertEquals(TvMode.SIMPLE, s.mode)
        assertFalse(s.showClock)
    }

    @Test
    fun `an unknown mode reads as Simple and keeps the other settings`() {
        val s = json.decodeFromString(AppSettings.serializer(), """{"mode": "KIOSK", "showClock": false, "previewMinutes": 30}""")
        assertEquals(TvMode.SIMPLE, s.mode)
        assertFalse(s.showClock)
        assertEquals(30, s.previewMinutes)
    }

    @Test
    fun `a mode that is not text reads as Simple and keeps the other settings`() {
        for (v in listOf("null", "3", "{}", "[\"FULL\"]")) {
            val s = json.decodeFromString(AppSettings.serializer(), """{"mode": $v, "showClock": false}""")
            assertEquals(TvMode.SIMPLE, s.mode, v)
            assertFalse(s.showClock, v)
        }
    }

    @Test
    fun `the mode is written and read back`() {
        val text = json.encodeToString(AppSettings.serializer(), AppSettings(mode = TvMode.FULL))
        assertTrue("\"mode\":\"FULL\"" in text.replace(" ", ""))
        assertEquals(TvMode.FULL, json.decodeFromString(AppSettings.serializer(), text).mode)
    }

    @Test
    fun `the settings route cannot switch the mode`() {
        val patch = Json.parseToJsonElement("""{"mode": "FULL", "showClock": false}""") as JsonObject
        val merged = SettingsMerge.merge(AppSettings(), patch)
        assertEquals(TvMode.SIMPLE, merged.mode)
        assertFalse(merged.showClock)
        val back = Json.parseToJsonElement("""{"mode": "SIMPLE"}""") as JsonObject
        assertEquals(TvMode.FULL, SettingsMerge.merge(AppSettings(mode = TvMode.FULL), back).mode)
        val odd = Json.parseToJsonElement("""{"mode": "KIOSK"}""") as JsonObject
        assertEquals(TvMode.FULL, SettingsMerge.merge(AppSettings(mode = TvMode.FULL), odd).mode)
    }

    @Test
    fun `the guard runs only in Simple mode and only when wanted`() {
        assertTrue(ModeRules.guardWanted(AppSettings(mode = TvMode.SIMPLE, guardEnabled = true)))
        assertFalse(ModeRules.guardWanted(AppSettings(mode = TvMode.SIMPLE, guardEnabled = false)))
        assertFalse(ModeRules.guardWanted(AppSettings(mode = TvMode.FULL, guardEnabled = true)))
    }

    @Test
    fun `only Simple mode offers itself as the home screen and starts at boot`() {
        assertTrue(ModeRules.offersHome(TvMode.SIMPLE))
        assertFalse(ModeRules.offersHome(TvMode.FULL))
        assertTrue(ModeRules.startsAtBoot(TvMode.SIMPLE))
        assertFalse(ModeRules.startsAtBoot(TvMode.FULL))
    }

    /** Records each step; [failing] steps report failure. */
    private class FakeEffects(
        var settings: AppSettings,
        val failing: Set<String> = emptySet(),
        val saveFails: Boolean = false,
    ) : ModeEffects {
        val steps = mutableListOf<String>()
        override fun current() = settings
        override suspend fun save(mode: TvMode): AppSettings {
            steps += "save $mode"
            if (saveFails) throw IllegalStateException("disk full")
            settings = ModeRules.withMode(settings, mode)
            return settings
        }
        override fun serverOn(): Boolean { steps += "server on"; return "server" !in failing }

        override fun offerHome(offered: Boolean): Boolean { steps += "home $offered"; return "home" !in failing }
        override fun applyGuard(wanted: Boolean): Boolean { steps += "guard $wanted"; return "guard" !in failing }
        override fun ensureGuard(wanted: Boolean) { steps += "ensure $wanted" }
        override fun bringForward() { steps += "forward" }
    }

    @Test
    fun `switching to Full saves first then comes forward before dropping the guard and the home screen`() = runTest {
        val fx = FakeEffects(AppSettings(guardEnabled = true))
        val r = ModeSwitcher(fx).switchTo(TvMode.FULL)
        // Forward first: a channel in the YouTube app must not stay in front once the guard is off.
        assertEquals(listOf("save FULL", "forward", "guard false", "home false"), fx.steps)
        assertEquals(ModeResult(TvMode.FULL, saved = true, homeOk = true, guardOk = true, serverOk = true), r)
    }

    @Test
    fun `switching to Simple turns the server on and the guard back on last before coming forward`() = runTest {
        val fx = FakeEffects(AppSettings(mode = TvMode.FULL, guardEnabled = true))
        val r = ModeSwitcher(fx).switchTo(TvMode.SIMPLE)
        assertEquals(listOf("save SIMPLE", "server on", "home true", "guard true", "forward"), fx.steps)
        assertTrue(r.saved && r.homeOk && r.guardOk && r.serverOk)
    }

    @Test
    fun `switching to Simple keeps the household's guard choice`() = runTest {
        val fx = FakeEffects(AppSettings(mode = TvMode.FULL, guardEnabled = false))
        ModeSwitcher(fx).switchTo(TvMode.SIMPLE)
        assertTrue("guard false" in fx.steps)
    }

    @Test
    fun `a failed save changes nothing else`() = runTest {
        val fx = FakeEffects(AppSettings(), saveFails = true)
        val r = ModeSwitcher(fx).switchTo(TvMode.FULL)
        assertEquals(listOf("save FULL"), fx.steps)
        assertFalse(r.saved)
        assertEquals(TvMode.SIMPLE, r.mode)
    }

    @Test
    fun `a step that fails is reported and the rest still run`() = runTest {
        val fx = FakeEffects(AppSettings(mode = TvMode.FULL), failing = setOf("home"))
        val r = ModeSwitcher(fx).switchTo(TvMode.SIMPLE)
        assertEquals(listOf("save SIMPLE", "server on", "home true", "guard true", "forward"), fx.steps)
        assertTrue(r.saved)
        assertFalse(r.homeOk)
        assertTrue(r.guardOk)
    }

    @Test
    fun `a page server that does not start is reported`() = runTest {
        val fx = FakeEffects(AppSettings(mode = TvMode.FULL), failing = setOf("server"))
        val r = ModeSwitcher(fx).switchTo(TvMode.SIMPLE)
        assertTrue(r.saved && r.homeOk && r.guardOk)
        assertFalse(r.serverOk)
    }

    @Test
    fun `the guard follows the page's choice only in Simple mode`() = runTest {
        val simple = FakeEffects(AppSettings(guardEnabled = true))
        ModeSwitcher(simple).syncGuard()
        val full = FakeEffects(AppSettings(mode = TvMode.FULL, guardEnabled = true))
        ModeSwitcher(full).syncGuard()
        assertEquals(listOf("guard true"), simple.steps)
        assertEquals(listOf("guard false"), full.steps)
    }

    @Test
    fun `switching to the mode the TV is in still puts every step right without coming forward`() = runTest {
        val fx = FakeEffects(AppSettings())
        ModeSwitcher(fx).switchTo(TvMode.SIMPLE)
        assertEquals(listOf("save SIMPLE", "server on", "home true", "guard true"), fx.steps)
    }

    @Test
    fun `entering Simple mode turns the setup page on in the same write`() {
        val off = AppSettings(mode = TvMode.FULL, pageServer = false)
        assertEquals(AppSettings(mode = TvMode.SIMPLE, pageServer = true), ModeRules.withMode(off, TvMode.SIMPLE))
        // Going to Full keeps the household's choice.
        assertEquals(AppSettings(mode = TvMode.FULL, pageServer = false), ModeRules.withMode(off, TvMode.FULL))
    }

    @Test
    fun `switching to Simple saves the page on`() = runTest {
        val fx = FakeEffects(AppSettings(mode = TvMode.FULL, pageServer = false))
        ModeSwitcher(fx).switchTo(TvMode.SIMPLE)
        assertTrue(fx.settings.pageServer)
    }

    @Test
    fun `the setup page runs in Simple mode whatever was saved`() {
        assertTrue(ModeRules.pageRuns(AppSettings(mode = TvMode.SIMPLE, pageServer = false)))
        assertTrue(ModeRules.pageRuns(AppSettings(mode = TvMode.FULL, pageServer = true)))
        assertFalse(ModeRules.pageRuns(AppSettings(mode = TvMode.FULL, pageServer = false)))
        assertEquals(null, ModeRules.pageSwitch(TvMode.FULL, on = false, restorePending = false))
        assertEquals(PageRefusal.SIMPLE, ModeRules.pageSwitch(TvMode.SIMPLE, on = false, restorePending = false))
        assertEquals(null, ModeRules.pageSwitch(TvMode.SIMPLE, on = true, restorePending = false))
        assertEquals(PageRefusal.RESTORING, ModeRules.pageSwitch(TvMode.FULL, on = false, restorePending = true))
        assertEquals(PageRefusal.RESTORING, ModeRules.pageSwitch(TvMode.FULL, on = true, restorePending = true))
    }

    @Test
    fun `at start the home screen and the guard follow the saved mode`() {
        val full = FakeEffects(AppSettings(mode = TvMode.FULL, guardEnabled = true))
        ModeSwitcher(full).reconcile(full.settings)
        assertEquals(listOf("home false", "guard false"), full.steps)

        val simple = FakeEffects(AppSettings(guardEnabled = true))
        ModeSwitcher(simple).reconcile(simple.settings)
        // Simple mode repairs a wanted guard as before, and never turns an unwanted one off (S8).
        assertEquals(listOf("home true", "ensure true"), simple.steps)
    }
}
