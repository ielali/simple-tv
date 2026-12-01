package com.ielali.simpletv.boot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootTakeoverTest {

    private val release = "com.ielali.simpletv"
    private val debug = "com.ielali.simpletv.debug"

    @Test
    fun `the release app always comes up after boot`() {
        assertTrue(BootTakeover.shouldStart(release) { true })
        assertTrue(BootTakeover.shouldStart(release) { false })
    }

    @Test
    fun `the debug app stays down while the release app is installed`() {
        assertFalse(BootTakeover.shouldStart(debug) { it == release })
    }

    @Test
    fun `the debug app comes up when it is the only Telly`() {
        assertTrue(BootTakeover.shouldStart(debug) { false })
        assertTrue(BootTakeover.shouldStart(debug) { it == "com.other.app" })
    }

    @Test
    fun `the release package is the debug one without its suffix`() {
        assertEquals(release, BootTakeover.releasePackageOf(debug))
        assertEquals(release, BootTakeover.releasePackageOf(release))
    }

    @Test
    fun `only a debug app beside the release app yields`() {
        assertTrue(BootTakeover.yieldsToRelease(debug) { it == release })
        assertFalse(BootTakeover.yieldsToRelease(debug) { false })
        assertFalse(BootTakeover.yieldsToRelease(release) { true })
    }
}
