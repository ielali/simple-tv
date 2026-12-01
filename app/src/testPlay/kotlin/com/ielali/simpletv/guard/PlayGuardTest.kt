package com.ielali.simpletv.guard

import android.content.ContextWrapper
import com.ielali.simpletv.config.GuardViews
import com.ielali.simpletv.data.AppSettings
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The play build has no home guard (ADR-033, S7). */
class PlayGuardTest {

    private val guard = GuardFactory.create(ContextWrapper(null))

    @Test
    fun `the play build's guard is NoGuard`() {
        assertSame(NoGuard, guard)
        assertFalse(guard.available)
        assertFalse(guard.isServiceEnabled())
        assertFalse(guard.canSelfManage())
    }

    @Test
    fun `switching it on does nothing`() = runTest {
        guard.ensureEnabledIfWanted(true)
        assertFalse(guard.apply(true))
        assertFalse(guard.isServiceEnabled())
        assertEquals(RememberResult.NO_GUARD, guard.rememberPicker())
        assertNull(guard.youtubeScreen())
    }

    @Test
    fun `api guard says not available`() {
        val view = GuardViews.status(guard, AppSettings(), 0L) { "" }
        val text = Json { encodeDefaults = true }.encodeToString(GuardViews.GuardStatus.serializer(), view)
        assertTrue(text, text.contains("\"available\":false"))
    }
}
