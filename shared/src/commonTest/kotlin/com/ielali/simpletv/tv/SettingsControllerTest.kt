package com.ielali.simpletv.tv

import com.ielali.simpletv.data.PageRefusal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Settings' lists and the setup page (M7 slice 4, Q6). */
class SettingsControllerTest {

    private class Rig(val c: SettingsController) {
        var language = ""
        var pageOn = true
        val pageSaves = mutableListOf<Boolean>()
        var answer: CompletableDeferred<PageRefusal?>? = null
    }

    private fun TestScope.rig(): Rig {
        lateinit var r: Rig
        val c = SettingsController(
            backgroundScope,
            language = { r.language },
            setLanguage = { r.language = it },
            pageOn = { r.pageOn },
            setPage = { on ->
                r.pageSaves += on
                val why = r.answer?.await()
                if (why == null) r.pageOn = on
                why
            },
        )
        r = Rig(c)
        return r
    }

    @Test fun `Language's list opens on the language the TV has and OK chooses another`() = runTest {
        val r = rig()
        r.language = "ar"
        assertTrue(r.c.enter(SettingsItem.LANGUAGE))
        assertEquals(r.c.languages.indexOf("ar"), r.c.state.value.index)
        r.c.onKey(RemoteKey.UP, rtl = false)
        r.c.onKey(RemoteKey.OK, rtl = false)
        assertEquals("en", r.language)
        // Down stops at the last language, up at the first (the system's).
        repeat(5) { r.c.onKey(RemoteKey.DOWN, rtl = false) }
        assertEquals(r.c.languages.lastIndex, r.c.state.value.index)
        repeat(5) { r.c.onKey(RemoteKey.UP, rtl = false) }
        assertEquals(0, r.c.state.value.index)
        r.c.onKey(RemoteKey.OK, rtl = false)
        assertEquals("", r.language)
    }

    @Test fun `OK on the language the TV already has changes nothing`() = runTest {
        val r = rig()
        var set = 0
        val c = SettingsController(backgroundScope, language = { "en" }, setLanguage = { set++ }, pageOn = { true }, setPage = { null })
        c.enter(SettingsItem.LANGUAGE)
        c.onKey(RemoteKey.OK, rtl = false)
        assertEquals(0, set)
        assertTrue(r.c.languages.first().isEmpty())
    }

    @Test fun `Subscriptions' list asks for Add subscription`() = runTest {
        val r = rig()
        assertTrue(r.c.enter(SettingsItem.SUBSCRIPTIONS))
        assertEquals(SettingsResult(true, SettingsAction.ADD_SUBSCRIPTION), r.c.onKey(RemoteKey.OK, rtl = false))
        // The list stays open, so BACK from the form comes back to it.
        assertEquals(SettingsItem.SUBSCRIPTIONS, r.c.state.value.list)
    }

    @Test fun `only Subscriptions and Language have lists`() = runTest {
        val r = rig()
        for (item in SettingsItem.entries - setOf(SettingsItem.SUBSCRIPTIONS, SettingsItem.LANGUAGE)) assertFalse(r.c.enter(item))
        assertFalse(r.c.isOpen)
    }

    @Test fun `BACK or the arrow toward the start side leaves the list - mirrored right to left`() = runTest {
        val r = rig()
        r.c.enter(SettingsItem.LANGUAGE)
        r.c.onKey(RemoteKey.BACK, rtl = false)
        assertFalse(r.c.isOpen)
        r.c.enter(SettingsItem.LANGUAGE)
        r.c.onKey(RemoteKey.LEFT, rtl = false)
        assertFalse(r.c.isOpen)
        r.c.enter(SettingsItem.LANGUAGE)
        r.c.onKey(RemoteKey.LEFT, rtl = true)
        assertTrue(r.c.isOpen)
        r.c.onKey(RemoteKey.RIGHT, rtl = true)
        assertFalse(r.c.isOpen)
    }

    @Test fun `numbers and keys Telly has no name for are not the list's`() = runTest {
        val r = rig()
        r.c.enter(SettingsItem.LANGUAGE)
        assertFalse(r.c.onKey(RemoteKey.DIGIT_2, rtl = false).handled)
        assertFalse(r.c.onKey(null, rtl = false).handled)
        assertTrue(r.c.onKey(RemoteKey.MENU, rtl = false).handled)
    }

    @Test fun `a held OK does not choose again`() = runTest {
        val r = rig()
        r.c.enter(SettingsItem.SUBSCRIPTIONS)
        assertNull(r.c.onKey(RemoteKey.OK, rtl = false, repeat = true).action)
    }

    @Test fun `turning the page off asks first with Keep on focused`() = runTest {
        val r = rig()
        r.c.page()
        assertTrue(r.c.state.value.confirmOff)
        assertEquals(SettingsState.KEEP_ON, r.c.state.value.confirmFocus)
        // A stray OK keeps it on.
        r.c.onKey(RemoteKey.OK, rtl = false)
        runCurrent()
        assertFalse(r.c.state.value.confirmOff)
        assertTrue(r.pageSaves.isEmpty())
        assertTrue(r.pageOn)
    }

    @Test fun `Turn off turns the page off and OK on it again turns it on at once`() = runTest {
        val r = rig()
        r.c.page()
        r.c.onKey(RemoteKey.RIGHT, rtl = false)
        assertEquals(SettingsState.TURN_OFF, r.c.state.value.confirmFocus)
        r.c.onKey(RemoteKey.OK, rtl = false)
        runCurrent()
        assertEquals(listOf(false), r.pageSaves)
        assertFalse(r.pageOn)
        assertFalse(r.c.isOpen)
        r.c.page()
        runCurrent()
        assertFalse(r.c.state.value.confirmOff)
        assertEquals(listOf(false, true), r.pageSaves)
        assertTrue(r.pageOn)
    }

    @Test fun `the confirmation's buttons mirror right to left and BACK keeps the page on`() = runTest {
        val r = rig()
        r.c.page()
        r.c.onKey(RemoteKey.RIGHT, rtl = true)
        assertEquals(SettingsState.KEEP_ON, r.c.state.value.confirmFocus)
        r.c.onKey(RemoteKey.LEFT, rtl = true)
        assertEquals(SettingsState.TURN_OFF, r.c.state.value.confirmFocus)
        r.c.onKey(RemoteKey.BACK, rtl = true)
        runCurrent()
        assertFalse(r.c.state.value.confirmOff)
        assertTrue(r.pageSaves.isEmpty())
    }

    @Test fun `refused while a restore waits - and it says so`() = runTest {
        val r = rig()
        r.answer = CompletableDeferred(PageRefusal.RESTORING)
        r.c.page()
        r.c.tapConfirm(SettingsState.TURN_OFF)
        runCurrent()
        assertTrue(r.pageOn)
        assertEquals(PageRefusal.RESTORING, r.c.state.value.refused)
        // Leaving the section clears the message.
        r.c.close()
        assertNull(r.c.state.value.refused)
    }

    @Test fun `nothing more is sent while a change is saving`() = runTest {
        val r = rig()
        r.pageOn = false
        r.answer = CompletableDeferred()
        r.c.page()
        runCurrent()
        assertTrue(r.c.state.value.busy)
        r.c.page()
        runCurrent()
        assertEquals(listOf(true), r.pageSaves)
        r.answer!!.complete(null)
        runCurrent()
        assertFalse(r.c.state.value.busy)
    }

    @Test fun `a tap on a language chooses it`() = runTest {
        val r = rig()
        r.c.tap(SettingsItem.LANGUAGE, r.c.languages.indexOf("ar"))
        assertEquals("ar", r.language)
        assertFalse(r.c.tap(SettingsItem.ABOUT, 0).handled)
    }

    @Test fun `a write that fails says so and the TV stays up`() = runTest {
        val c = SettingsController(
            backgroundScope, language = { "" }, setLanguage = {}, pageOn = { false },
            setPage = { throw IllegalStateException("disk full") },
        )
        c.page()
        runCurrent()
        assertEquals(PageRefusal.FAILED, c.state.value.refused)
        assertFalse(c.state.value.busy)
    }
}
