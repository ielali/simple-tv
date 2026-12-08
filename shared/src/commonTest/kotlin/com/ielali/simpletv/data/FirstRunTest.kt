package com.ielali.simpletv.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FirstRunTest {

    @Test
    fun `an install with any household file has finished first run`() {
        for (name in Backup.FILES) {
            assertTrue(FirstRun.householdFound { it == name }, name)
            assertEquals(true, FirstRun.decide(saved = null, householdFound = true), name)
        }
    }

    @Test
    fun `an empty data folder starts first run`() {
        assertFalse(FirstRun.householdFound { false })
        assertEquals(false, FirstRun.decide(saved = null, householdFound = false))
    }

    @Test
    fun `an install updated over an earlier build is existing even when empty`() {
        assertTrue(FirstRun.existingInstall(householdFound = false, updated = true))
        assertTrue(FirstRun.existingInstall(householdFound = true, updated = false))
        assertFalse(FirstRun.existingInstall(householdFound = false, updated = false))
    }

    @Test
    fun `files that are only caches do not count`() {
        assertFalse(FirstRun.householdFound { it == "preview_checks.json" || it == "logos/index.json" || it == "telly.db" })
    }

    @Test
    fun `a saved answer is never decided again`() {
        // A first run cut short resumes, though its subscription file now exists.
        assertNull(FirstRun.decide(saved = false, householdFound = true))
        assertNull(FirstRun.decide(saved = true, householdFound = false))
        assertFalse(FirstRun.isDone(saved = false, householdFound = true))
        assertTrue(FirstRun.isDone(saved = true, householdFound = false))
    }

    @Test
    fun `before the answer is saved the files decide`() {
        assertTrue(FirstRun.isDone(saved = null, householdFound = true))
        assertFalse(FirstRun.isDone(saved = null, householdFound = false))
    }

    @Test
    fun `the page cannot write the first run state`() {
        val merged = SettingsMerge.merge(AppSettings(firstRunDone = false), kotlinx.serialization.json.Json.parseToJsonElement("""{"firstRunDone": true}""") as kotlinx.serialization.json.JsonObject)
        assertEquals(false, merged.firstRunDone)
    }

    @Test
    fun `the page cannot move first run on or choose its mode`() {
        val before = AppSettings(firstRunDone = false, firstRunStep = "WHO")
        val patch = """{"firstRunStep": "PIN", "firstRunMode": "SIMPLE"}"""
        val merged = SettingsMerge.merge(before, kotlinx.serialization.json.Json.parseToJsonElement(patch) as kotlinx.serialization.json.JsonObject)
        assertEquals("WHO", merged.firstRunStep)
        assertNull(merged.firstRunMode)
    }

    @Test
    fun `the page cannot undo first run either`() {
        for (patch in listOf("""{"firstRunDone": false}""", """{"firstRunDone": null}""")) {
            val merged = SettingsMerge.merge(AppSettings(firstRunDone = true), kotlinx.serialization.json.Json.parseToJsonElement(patch) as kotlinx.serialization.json.JsonObject)
            assertEquals(true, merged.firstRunDone, patch)
        }
    }

    @Test
    fun `an erased TV starts first run again`() {
        val s = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(AppSettings.serializer(), FirstRun.ERASED_SETTINGS)
        assertEquals(AppSettings(firstRunDone = false), s)
        assertNull(FirstRun.decide(s.firstRunDone, householdFound = true))
        assertFalse(FirstRun.isDone(s.firstRunDone, householdFound = true))
    }

    @Test
    fun `settings written before M7 read as undecided`() {
        val s = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(AppSettings.serializer(), """{"mode":"SIMPLE"}""")
        assertNull(s.firstRunDone)
    }
}
