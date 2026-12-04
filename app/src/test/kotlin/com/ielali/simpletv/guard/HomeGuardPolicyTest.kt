package com.ielali.simpletv.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeGuardPolicyTest {

    private val on = GuardConfig()
    private val now = 1_000_000L

    @Test
    fun `a MENU hold is watched only over YouTube with the guard on`() {
        assertTrue(HomeGuardPolicy.watchesMenuHold(GuardKeys.MENU, on, externalFront = true, now = now))
        assertFalse(HomeGuardPolicy.watchesMenuHold(GuardKeys.MENU, on, externalFront = false, now = now))
        assertFalse(HomeGuardPolicy.watchesMenuHold(GuardKeys.MENU, on.copy(enabled = false), externalFront = true, now = now))
        assertFalse(HomeGuardPolicy.watchesMenuHold(GuardKeys.SETTINGS, on, externalFront = true, now = now))
        // Not while the guard is paused: MENU is YouTube's then.
        assertFalse(HomeGuardPolicy.watchesMenuHold(GuardKeys.MENU, on.copy(pausedUntil = now + 60_000), externalFront = true, now = now))
        // A short press still does nothing there.
        assertEquals(KeyAction.SWALLOW, HomeGuardPolicy.onKeyDuringExternal(GuardKeys.MENU, on, now, digitsPending = false))
    }

    @Test
    fun `over YouTube an OK hold or a Menu button's hold leaves Simple mode too - OK still reaches YouTube`() {
        val spare = 174
        val withMenu = on.copy(menuKeys = setOf(spare))
        for (code in listOf(GuardKeys.DPAD_CENTER, GuardKeys.ENTER, GuardKeys.NUMPAD_ENTER, spare)) {
            assertTrue("key $code", HomeGuardPolicy.watchesMenuHold(code, withMenu, externalFront = true, now = now))
        }
        assertFalse("not a Menu button", HomeGuardPolicy.watchesMenuHold(spare, on, externalFront = true, now = now))
        assertEquals(KeyAction.PASS, HomeGuardPolicy.onKeyDuringExternal(GuardKeys.DPAD_CENTER, withMenu, now, digitsPending = false))
        // A Menu button is MENU there: a short press does nothing over YouTube.
        assertEquals(KeyAction.SWALLOW, HomeGuardPolicy.onKeyDuringExternal(spare, withMenu, now, digitsPending = false))
    }

    @Test
    fun `a Menu button reaches Telly's screen even if the guard would block that button`() {
        val sponsored = GuardKeys.DEFAULT_BLOCKED.first()
        assertEquals(KeyAction.SWALLOW, HomeGuardPolicy.onKey(sponsored, on, now))
        assertEquals(KeyAction.PASS, HomeGuardPolicy.onKey(sponsored, on.copy(menuKeys = setOf(sponsored)), now))
    }

    @Test
    fun `home and tv keys return to simple tv`() {
        val noList = on.copy(listKeys = emptySet())
        assertEquals(KeyAction.GO_HOME, HomeGuardPolicy.onKey(GuardKeys.HOME, on, now))
        assertEquals(KeyAction.GO_HOME, HomeGuardPolicy.onKey(GuardKeys.TV, noList, now))
    }

    @Test
    fun `the live tv button opens the channel list from anywhere, over youtube too`() {
        assertEquals(KeyAction.CHANNEL_LIST, HomeGuardPolicy.onKey(GuardKeys.TV, on, now))
        assertEquals(KeyAction.CHANNEL_LIST, HomeGuardPolicy.onKey(GuardKeys.GUIDE, on, now))
        assertEquals(KeyAction.CHANNEL_LIST, HomeGuardPolicy.onKeyDuringExternal(GuardKeys.GUIDE, on, now, false))
        assertEquals(KeyAction.CHANNEL_LIST, HomeGuardPolicy.onKeyDuringExternal(GuardKeys.TV, on, now, true))
        // HOME keeps its job whatever the settings say
        assertEquals(KeyAction.GO_HOME, HomeGuardPolicy.onKey(GuardKeys.HOME, on, now))
    }

    @Test
    fun `a button given previous channel wins over blocking it`() {
        val cfg = on.copy(previousKeys = setOf(GuardKeys.BOOKMARK))
        assertEquals(KeyAction.SWALLOW, HomeGuardPolicy.onKey(GuardKeys.BOOKMARK, on, now))
        assertEquals(KeyAction.PREVIOUS_CHANNEL, HomeGuardPolicy.onKey(GuardKeys.BOOKMARK, cfg, now))
        assertEquals(KeyAction.PREVIOUS_CHANNEL, HomeGuardPolicy.onKeyDuringExternal(GuardKeys.BOOKMARK, cfg, now, false))
    }

    @Test
    fun `button jobs do nothing while the guard is paused`() {
        val paused = on.copy(pausedUntil = now + 1)
        assertEquals(KeyAction.PASS, HomeGuardPolicy.onKey(GuardKeys.GUIDE, paused, now))
    }

    @Test
    fun `assistant colour and app keys are swallowed`() {
        listOf(GuardKeys.ASSIST, GuardKeys.SEARCH, GuardKeys.PROG_RED, GuardKeys.BUTTON_3, GuardKeys.ALL_APPS,
            GuardKeys.FEATURED_APP_4, GuardKeys.VIDEO_APP_8).forEach {
            assertEquals("key $it", KeyAction.SWALLOW, HomeGuardPolicy.onKey(it, on, now))
        }
    }

    @Test
    fun `keys simple tv and the system need always pass`() {
        listOf(GuardKeys.DIGIT_0, GuardKeys.DIGIT_9, GuardKeys.CHANNEL_UP, GuardKeys.DPAD_CENTER, GuardKeys.BACK,
            GuardKeys.VOLUME_UP, GuardKeys.VOLUME_MUTE, GuardKeys.POWER, GuardKeys.MENU,
            GuardKeys.MEDIA_PLAY_PAUSE).forEach {
            assertEquals("key $it", KeyAction.PASS, HomeGuardPolicy.onKey(it, on, now))
        }
    }

    @Test
    fun `Settings opens Google TV's panel only when held 4 s - on Telly's screen and over YouTube`() {
        for (code in listOf(GuardKeys.SETTINGS, GuardKeys.NOTIFICATION)) { // the Kogan's gear sends NOTIFICATION
            assertEquals("key $code", KeyAction.SETTINGS_HOLD, HomeGuardPolicy.onKey(code, on, now))
            assertEquals("key $code", KeyAction.SETTINGS_HOLD, HomeGuardPolicy.onKeyDuringExternal(code, on, now, digitsPending = false))
        }
        assertFalse(HomeGuardPolicy.settingsReleasePasses(heldMs = 3_999, canceled = false))
        assertTrue(HomeGuardPolicy.settingsReleasePasses(heldMs = 4_000, canceled = false))
        assertFalse(HomeGuardPolicy.settingsReleasePasses(heldMs = 9_000, canceled = true))
        // Paused, or in Full mode, Settings is the household's as before.
        assertEquals(KeyAction.PASS, HomeGuardPolicy.onKey(GuardKeys.SETTINGS, on.copy(pausedUntil = now + 60_000), now))
        assertEquals(KeyAction.PASS, HomeGuardPolicy.onKey(GuardKeys.SETTINGS, on.copy(enabled = false), now))
        // A caregiver who gave Settings a job keeps it.
        assertEquals(KeyAction.CHANNEL_LIST, HomeGuardPolicy.onKey(GuardKeys.SETTINGS, on.copy(listKeys = setOf(GuardKeys.SETTINGS)), now))
    }

    @Test
    fun `after a Settings hold the panel stays up for a while - the home never`() {
        val panel = "com.google.android.apps.tv.launcherx.dashboard.DashboardHandler"
        val open = on.copy(panelOpen = true)
        val launcher = HomeGuardPolicy.STOCK_LAUNCHER
        assertEquals(WindowAction.NONE, HomeGuardPolicy.onWindow(launcher, open, now, panel))
        assertEquals(WindowAction.GO_HOME, HomeGuardPolicy.onWindow(launcher, open, now,
            "com.google.android.apps.tv.launcherx.home.HomeActivity"))
        // A check with no class (the screen-on check) can't tell the panel from the home: it leaves it.
        assertEquals(WindowAction.NONE, HomeGuardPolicy.onWindow(launcher, open, now, null))
        // Once the time is up, the panel is covered like the rest of the stock home.
        assertEquals(WindowAction.GO_HOME, HomeGuardPolicy.onWindow(launcher, on, now, panel))
        assertEquals(WindowAction.GO_HOME, HomeGuardPolicy.onWindow(launcher, on, now, null))
        // Meanwhile Settings is Google TV's: it closes the panel, or opens it if the release did not.
        assertEquals(KeyAction.PASS, HomeGuardPolicy.onKey(GuardKeys.SETTINGS, open, now))
        assertEquals(KeyAction.PASS, HomeGuardPolicy.onKeyDuringExternal(GuardKeys.SETTINGS, open, now, digitsPending = false))
        assertEquals(KeyAction.SETTINGS_HOLD, HomeGuardPolicy.onKey(GuardKeys.SETTINGS, on, now))
    }

    @Test
    fun `over the panel its keys are its own - HOME still brings Telly back`() {
        val open = on.copy(panelOpen = true)
        for (code in listOf(GuardKeys.DPAD_UP, GuardKeys.DPAD_DOWN, GuardKeys.DPAD_CENTER, GuardKeys.BACK, GuardKeys.CHANNEL_UP)) {
            assertEquals("key $code", KeyAction.PASS, HomeGuardPolicy.onKeyOverPanel(code, open, now))
        }
        assertEquals(KeyAction.GO_HOME, HomeGuardPolicy.onKeyOverPanel(GuardKeys.HOME, open, now))
        assertEquals(KeyAction.PASS, HomeGuardPolicy.onKeyOverPanel(GuardKeys.HOME, open.copy(enabled = false), now))
    }

    @Test
    fun `a gear button the caregiver blocked stays blocked`() {
        val blocked = on.copy(extraBlockedKeys = setOf(GuardKeys.NOTIFICATION))
        assertEquals(KeyAction.SWALLOW, HomeGuardPolicy.onKey(GuardKeys.NOTIFICATION, blocked, now))
        assertEquals(KeyAction.SWALLOW, HomeGuardPolicy.onKeyDuringExternal(GuardKeys.NOTIFICATION, blocked, now, digitsPending = false))
    }

    @Test
    fun `caregiver blocked keys are swallowed but protected ones never`() {
        val cfg = on.copy(extraBlockedKeys = setOf(1000, GuardKeys.VOLUME_UP))
        assertEquals(KeyAction.SWALLOW, HomeGuardPolicy.onKey(1000, cfg, now))
        assertEquals(KeyAction.PASS, HomeGuardPolicy.onKey(GuardKeys.VOLUME_UP, cfg, now))
    }

    @Test
    fun `paused or disabled guard passes everything`() {
        val paused = on.copy(pausedUntil = now + 1)
        val off = on.copy(enabled = false)
        listOf(paused, off).forEach { cfg ->
            assertEquals(KeyAction.PASS, HomeGuardPolicy.onKey(GuardKeys.HOME, cfg, now))
            assertEquals(KeyAction.PASS, HomeGuardPolicy.onKey(GuardKeys.ASSIST, cfg, now))
            assertEquals(WindowAction.NONE, HomeGuardPolicy.onWindow(HomeGuardPolicy.STOCK_LAUNCHER, cfg, now))
        }
        assertTrue(HomeGuardPolicy.isActive(paused, now + 1))
    }

    @Test
    fun `stock home and sponsored apps are covered`() {
        assertEquals(WindowAction.GO_HOME, HomeGuardPolicy.onWindow(HomeGuardPolicy.STOCK_LAUNCHER, on, now))
        assertEquals(WindowAction.GO_HOME, HomeGuardPolicy.onWindow("com.netflix.ninja", on, now))
        assertEquals(WindowAction.GO_HOME, HomeGuardPolicy.onWindow(HomeGuardPolicy.YOUTUBE_TV, on, now))
    }

    @Test
    fun `youtube opened by simple tv is left alone`() {
        val handoff = on.copy(allowedExternalPackages = setOf(HomeGuardPolicy.YOUTUBE_TV))
        assertEquals(WindowAction.NONE, HomeGuardPolicy.onWindow(HomeGuardPolicy.YOUTUBE_TV, handoff, now))
        assertEquals(WindowAction.GO_HOME, HomeGuardPolicy.onWindow("com.netflix.ninja", handoff, now))
    }

    @Test
    fun `settings and other apps are never bounced`() {
        listOf("com.android.tv.settings", "com.ielali.simpletv", "com.ielali.simpletv.debug", "com.android.systemui", null).forEach {
            assertEquals("pkg $it", WindowAction.NONE, HomeGuardPolicy.onWindow(it, on, now))
        }
    }

    @Test
    fun `stock home is watched but never in the blockable or protected key sets`() {
        assertTrue(HomeGuardPolicy.STOCK_LAUNCHER in HomeGuardPolicy.WATCHED_PACKAGES)
        assertTrue((GuardKeys.DEFAULT_BLOCKED intersect GuardKeys.PROTECTED).isEmpty())
        assertTrue((GuardKeys.GO_HOME intersect GuardKeys.PROTECTED).isEmpty())
    }

    @Test
    fun `sanitize keeps only blockable keys, sorted and unique`() {
        assertEquals(
            listOf(500, 1000),
            HomeGuardPolicy.sanitizeBlockedKeys(listOf(1000, GuardKeys.HOME, GuardKeys.DIGIT_0, 500, 1000, -1)),
        )
        assertFalse(HomeGuardPolicy.isBlockable(GuardKeys.VOLUME_DOWN))
        assertTrue(HomeGuardPolicy.isBlockable(1000))
    }

    @Test
    fun `debouncer lets one trigger through per window`() {
        val d = Debouncer(windowMs = 400)
        assertTrue(d.tryAcquire(10))
        assertFalse(d.tryAcquire(300))
        assertTrue(d.tryAcquire(410))
    }

    @Test
    fun `over youtube channel keys are routed and back and menu do nothing`() {
        listOf(GuardKeys.DIGIT_0, GuardKeys.CHANNEL_UP, GuardKeys.DPAD_DOWN, GuardKeys.INFO, GuardKeys.HOME,
            GuardKeys.BACK).forEach {
            assertEquals("key $it", KeyAction.ROUTE, HomeGuardPolicy.onKeyDuringExternal(it, on, now, digitsPending = false))
        }
        assertEquals(KeyAction.SWALLOW, HomeGuardPolicy.onKeyDuringExternal(GuardKeys.MENU, on, now, false))
        assertEquals(KeyAction.SWALLOW, HomeGuardPolicy.onKeyDuringExternal(GuardKeys.ASSIST, on, now, false))
    }

    @Test
    fun `over youtube ok controls the video unless digits are pending`() {
        assertEquals(KeyAction.PASS, HomeGuardPolicy.onKeyDuringExternal(GuardKeys.DPAD_CENTER, on, now, false))
        assertEquals(KeyAction.ROUTE, HomeGuardPolicy.onKeyDuringExternal(GuardKeys.DPAD_CENTER, on, now, true))
        listOf(GuardKeys.DPAD_LEFT, GuardKeys.MEDIA_PLAY_PAUSE, GuardKeys.VOLUME_UP).forEach {
            assertEquals("key $it", KeyAction.PASS, HomeGuardPolicy.onKeyDuringExternal(it, on, now, false))
        }
    }

    @Test
    fun `paused guard still changes channel over youtube with ch and digits, and leaves the rest to youtube`() {
        val paused = on.copy(pausedUntil = now + 1)
        listOf(GuardKeys.CHANNEL_UP, GuardKeys.CHANNEL_DOWN, GuardKeys.DIGIT_0, GuardKeys.DIGIT_9, GuardKeys.NUMPAD_9).forEach {
            assertEquals("key $it", KeyAction.ROUTE, HomeGuardPolicy.onKeyDuringExternal(it, paused, now, digitsPending = false))
        }
        listOf(
            GuardKeys.DPAD_UP, GuardKeys.DPAD_DOWN, GuardKeys.DPAD_LEFT, GuardKeys.DPAD_CENTER, GuardKeys.BACK,
            GuardKeys.HOME, GuardKeys.MENU, GuardKeys.GUIDE, GuardKeys.TV, GuardKeys.PAGE_UP, GuardKeys.VOLUME_UP,
        ).forEach {
            assertEquals("key $it", KeyAction.PASS, HomeGuardPolicy.onKeyDuringExternal(it, paused, now, digitsPending = true))
        }
    }

    @Test
    fun `a guard turned off leaves youtube alone, channel keys too`() {
        val off = on.copy(enabled = false)
        listOf(GuardKeys.CHANNEL_UP, GuardKeys.DIGIT_9, GuardKeys.DPAD_UP).forEach {
            assertEquals("key $it", KeyAction.PASS, HomeGuardPolicy.onKeyDuringExternal(it, off, now, digitsPending = false))
        }
    }
}
