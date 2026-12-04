package com.ielali.simpletv.tv

import com.ielali.simpletv.data.AppSettings
import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.data.ChannelList
import com.ielali.simpletv.data.SourceType
import com.ielali.simpletv.data.YouTubePlayback
import com.ielali.simpletv.guard.ButtonRoles
import com.ielali.simpletv.guard.SavedKeyCodes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TvControllerTest {

    private class FakeLauncher(var opens: Boolean = true) : ExternalLauncher {
        val opened = mutableListOf<Int>()
        var broughtToFront = 0
        override fun open(channel: Channel): Boolean { opened += channel.number; return opens }
        override fun bringAppToFront() { broughtToFront++ }
    }

    private class FakeStore(var value: Int? = null) : LastChannelStore {
        override fun get() = value
        override fun put(number: Int) { value = number }
    }

    private fun yt(n: Int) = Channel(id = "y$n", number = n, name = "YT $n", type = SourceType.YOUTUBE, url = "dQw4w9WgXc$n")
    private fun stream(n: Int) = Channel(id = "s$n", number = n, name = "TV $n", url = "http://x/$n.m3u8")

    /** Android's KEYCODE_BOOKMARK, a spare button settings.json may hold. */
    private val BOOKMARK = 174

    private val list = ChannelList(channels = listOf(stream(1), yt(2), yt(3), stream(4)))
    private val appMode = AppSettings(youtubePlayback = YouTubePlayback.YOUTUBE_APP)

    private class FakeHandOff : HandOffState {
        override var allowedExternalPackages: Set<String> = emptySet()
        override var externalLaunchedAt: Long = 0L
    }

    private class Rig(
        val controller: TvController,
        val launcher: FakeLauncher,
        val store: FakeStore,
        val settings: MutableStateFlow<AppSettings>,
        val handOff: FakeHandOff,
    )

    private fun TestScope.rig(
        settings: AppSettings = appMode,
        last: Int? = null,
        launcher: FakeLauncher = FakeLauncher(),
    ): Rig {
        val s = MutableStateFlow(settings)
        val store = FakeStore(last)
        val handOff = FakeHandOff()
        val c = TvController(
            backgroundScope, MutableStateFlow(list), s, launcher, store, handOff,
            clock = { testScheduler.currentTime }, entryTimeoutMs = 1500, bannerMs = 3500, reopenGraceMs = 5000,
        )
        runCurrent()
        return Rig(c, launcher, store, s, handOff)
    }

    @Test
    fun `in Full mode a youtube-app channel never opens the YouTube app`() = runTest {
        val r = rig(settings = appMode.copy(mode = com.ielali.simpletv.data.TvMode.FULL), last = 2)
        assertFalse(r.controller.usesExternalPlayer(r.controller.current.value))
        assertFalse(r.controller.isExternalFront())
        r.controller.onAppVisible(true)
        r.controller.onAppVisible(false)
        assertTrue(r.launcher.opened.isEmpty())
        assertEquals(0, r.launcher.broughtToFront)
    }

    @Test
    fun `switching to Full mode closes Simple mode's channel list`() = runTest {
        val r = rig(last = 1)
        r.controller.onAppVisible(true)
        r.controller.openList()
        assertTrue(r.controller.isListOpen())
        r.settings.value = r.settings.value.copy(mode = com.ielali.simpletv.data.TvMode.FULL)
        runCurrent()
        assertFalse(r.controller.isListOpen())
    }

    @Test
    fun `a youtube-app channel waits while Telly's screen is held and goes back after`() = runTest {
        val r = rig(last = 2)
        var held = true
        r.controller.holdsScreen = { held }
        r.controller.onAppVisible(true)
        assertTrue(r.launcher.opened.isEmpty())
        held = false
        r.controller.resumeExternal()
        assertEquals(listOf(2), r.launcher.opened)
    }

    @Test
    fun `closing the list while Telly's screen is held does not open the YouTube app`() = runTest {
        val r = rig(last = 2)
        r.controller.onAppVisible(true)
        r.launcher.opened.clear()
        r.controller.openList()
        r.controller.holdsScreen = { true }
        r.controller.closeList()
        assertTrue(r.launcher.opened.isEmpty())
    }

    @Test
    fun `resuming does nothing for a channel that plays on Telly's screen`() = runTest {
        val r = rig(last = 1)
        r.controller.onAppVisible(true)
        r.controller.resumeExternal()
        assertTrue(r.launcher.opened.isEmpty())
    }

    @Test
    fun `restores the last channel silently`() = runTest {
        val r = rig(last = 3)
        assertEquals(3, r.controller.current.value?.number)
        assertTrue(r.launcher.opened.isEmpty())
        assertEquals(TvController.YOUTUBE_PACKAGES, r.handOff.allowedExternalPackages)
    }

    @Test
    fun `screen becoming visible opens a youtube-app channel once per grace period`() = runTest {
        val r = rig(last = 2)
        r.controller.onAppVisible(true)
        assertEquals(listOf(2), r.launcher.opened)
        r.controller.onAppVisible(false)
        r.controller.onAppVisible(true)
        assertEquals(listOf(2), r.launcher.opened)
        advanceTimeBy(5001)
        r.controller.onAppVisible(true)
        assertEquals(listOf(2, 2), r.launcher.opened)
    }

    @Test
    fun `waking with the YouTube app in front reopens its channel when nothing else did`() = runTest {
        val r = rig(last = 2)
        r.controller.onAppVisible(true); r.controller.onAppVisible(false) // YouTube in front, then the TV sleeps
        advanceTimeBy(60_000)
        r.controller.onWake()
        advanceTimeBy(2999)
        assertEquals(listOf(2), r.launcher.opened, "waits for the guard to bring Telly forward first")
        advanceTimeBy(2)
        assertEquals(listOf(2, 2), r.launcher.opened)
    }

    @Test
    fun `waking does not reopen a channel Telly already reopened`() = runTest {
        val r = rig(last = 2)
        r.controller.onAppVisible(true); r.controller.onAppVisible(false)
        advanceTimeBy(60_000)
        r.controller.onWake()
        advanceTimeBy(500)
        r.controller.onAppVisible(true) // the guard brought Telly forward; it opens YouTube
        r.controller.onAppVisible(false)
        advanceTimeBy(5000)
        assertEquals(listOf(2, 2), r.launcher.opened)
    }

    @Test
    fun `a guard reopen before the wake is heard counts as reopened`() = runTest {
        val r = rig(last = 2)
        r.controller.onAppVisible(true); r.controller.onAppVisible(false)
        advanceTimeBy(10_000)
        r.controller.onSleep()
        advanceTimeBy(60_000)
        r.controller.onAppVisible(true) // the guard brought Telly forward before SCREEN_ON arrived
        r.controller.onAppVisible(false)
        r.controller.onWake()
        advanceTimeBy(5000)
        assertEquals(listOf(2, 2), r.launcher.opened)
    }

    @Test
    fun `a late guard return after the wake reopen still reopens the channel`() = runTest {
        val r = rig(last = 2)
        r.controller.onAppVisible(true); r.controller.onAppVisible(false)
        advanceTimeBy(10_000)
        r.controller.onSleep()
        advanceTimeBy(60_000)
        r.controller.onWake()
        advanceTimeBy(3001)
        assertEquals(listOf(2, 2), r.launcher.opened)
        advanceTimeBy(1500)
        r.controller.onAppVisible(true) // the stock home showed late and the guard brought Telly forward
        assertEquals(listOf(2, 2, 2), r.launcher.opened, "Telly is not left waiting for YouTube")
    }

    @Test
    fun `waking leaves the TV alone while the guard is paused`() = runTest {
        val r = rig(last = 2)
        r.controller.reopensOnWake = { false }
        r.controller.onAppVisible(true); r.controller.onAppVisible(false)
        advanceTimeBy(10_000)
        r.controller.onSleep()
        advanceTimeBy(60_000)
        r.controller.onWake()
        advanceTimeBy(5000)
        assertEquals(listOf(2), r.launcher.opened)
    }

    @Test
    fun `what changes while the wake settles is honoured`() = runTest {
        val r = rig(last = 2)
        r.controller.onAppVisible(true); r.controller.onAppVisible(false)
        advanceTimeBy(10_000)
        r.controller.onSleep()
        advanceTimeBy(60_000)
        r.controller.onWake()
        advanceTimeBy(1000)
        r.settings.value = r.settings.value.copy(mode = com.ielali.simpletv.data.TvMode.FULL)
        runCurrent()
        advanceTimeBy(5000)
        assertEquals(listOf(2), r.launcher.opened, "switched to Full mode before it fired")

        r.settings.value = r.settings.value.copy(mode = com.ielali.simpletv.data.TvMode.SIMPLE)
        runCurrent()
        r.controller.onSleep()
        advanceTimeBy(60_000)
        r.controller.onWake()
        advanceTimeBy(1000)
        r.controller.onSleep() // the TV went back off before the wake settled
        advanceTimeBy(5000)
        assertEquals(listOf(2), r.launcher.opened)
        r.controller.onWake() // and a wake that does settle still reopens
        advanceTimeBy(3001)
        assertEquals(listOf(2, 2), r.launcher.opened)
    }

    @Test
    fun `waking leaves Telly's own screen and other channels alone`() = runTest {
        val r = rig(last = 1)
        r.controller.onAppVisible(true); r.controller.onAppVisible(false)
        r.controller.onWake()
        advanceTimeBy(5000)
        assertTrue(r.launcher.opened.isEmpty(), "a stream channel never opens YouTube")
        r.controller.onRemoteKey(RemoteKey.digit(2))
        advanceTimeBy(1501)
        r.controller.onAppVisible(true) // Telly in front over a YouTube channel
        r.launcher.opened.clear()
        advanceTimeBy(60_000)
        r.controller.onWake()
        advanceTimeBy(5000)
        assertTrue(r.launcher.opened.isEmpty(), "Telly's screen reopens YouTube itself when it shows")
    }

    @Test
    fun `waking in Full mode never opens the YouTube app`() = runTest {
        val r = rig(settings = appMode.copy(mode = com.ielali.simpletv.data.TvMode.FULL), last = 2)
        r.controller.onWake()
        advanceTimeBy(5000)
        assertTrue(r.launcher.opened.isEmpty())
    }

    @Test
    fun `digits over youtube switch straight to the next youtube channel`() = runTest {
        val r = rig(last = 2)
        r.controller.onAppVisible(true); r.controller.onAppVisible(false) // YouTube now in front
        assertTrue(r.controller.isExternalFront())
        r.controller.onRemoteKey(RemoteKey.digit(3))
        advanceTimeBy(1501)
        assertEquals(3, r.controller.current.value?.number)
        assertEquals(listOf(2, 3), r.launcher.opened)
        assertEquals(0, r.launcher.broughtToFront)
    }

    @Test
    fun `channel up from youtube to a stream brings simple tv forward`() = runTest {
        val r = rig(last = 3)
        r.controller.onAppVisible(true); r.controller.onAppVisible(false)
        r.controller.onRemoteKey(RemoteKey.CHANNEL_UP)
        assertEquals(4, r.controller.current.value?.number)
        assertEquals(1, r.launcher.broughtToFront)
        assertTrue(r.handOff.allowedExternalPackages.isEmpty())
        assertFalse(r.controller.isExternalFront())
    }

    @Test
    fun `stream to youtube while on screen opens youtube without bouncing`() = runTest {
        val r = rig(last = 1)
        r.controller.onAppVisible(true)
        r.controller.onRemoteKey(RemoteKey.UP)
        assertEquals(listOf(2), r.launcher.opened)
        assertEquals(0, r.launcher.broughtToFront)
        assertEquals(TvController.YOUTUBE_PACKAGES, r.handOff.allowedExternalPackages)
    }

    @Test
    fun `failed youtube open falls back to the embed`() = runTest {
        val r = rig(last = 1, launcher = FakeLauncher(opens = false))
        r.controller.onAppVisible(true)
        r.controller.onRemoteKey(RemoteKey.CHANNEL_UP)
        assertTrue(r.controller.externalUnavailable.value)
        assertFalse(r.controller.usesExternalPlayer(r.controller.current.value))
        assertTrue(r.handOff.allowedExternalPackages.isEmpty())
    }

    @Test
    fun `embedded mode never opens the youtube app`() = runTest {
        val r = rig(settings = AppSettings(), last = 1)
        r.controller.onAppVisible(true)
        r.controller.onRemoteKey(RemoteKey.CHANNEL_UP)
        assertEquals(2, r.controller.current.value?.number)
        assertTrue(r.launcher.opened.isEmpty())
    }

    @Test
    fun `switching to app mode while watching a youtube channel opens it`() = runTest {
        val r = rig(settings = AppSettings(), last = 2)
        r.controller.onAppVisible(true)
        r.settings.value = appMode
        runCurrent()
        assertEquals(listOf(2), r.launcher.opened)
    }

    @Test
    fun `home over youtube shows the banner and back cancels digits`() = runTest {
        val r = rig(last = 2)
        r.controller.onRemoteKey(RemoteKey.HOME)
        runCurrent()
        assertTrue(r.controller.bannerVisible.value)
        advanceTimeBy(3501); runCurrent()
        assertFalse(r.controller.bannerVisible.value)

        r.controller.onRemoteKey(RemoteKey.digit(4))
        r.controller.onRemoteKey(RemoteKey.BACK)
        advanceTimeBy(2000)
        assertEquals(2, r.controller.current.value?.number)
    }

    @Test
    fun `switching remembers the channel`() = runTest {
        val r = rig(last = 1)
        r.controller.onAppVisible(true)
        r.controller.onRemoteKey(RemoteKey.CHANNEL_DOWN)
        assertEquals(4, r.store.value)
    }

    @Test
    fun `play from the app records when and how the channel started`() = runTest {
        val r = rig(settings = AppSettings(), last = 1)
        advanceTimeBy(10_000)
        r.controller.playFromApp(stream(4))
        assertEquals(4, r.controller.current.value?.number)
        assertTrue(r.controller.startedFromApp)
        assertEquals(testScheduler.currentTime, r.controller.since)
        assertEquals(4, r.store.value)
        r.controller.channelUp() // the viewer takes over
        assertFalse(r.controller.startedFromApp)
    }

    @Test
    fun `a preview plays without becoming the last channel and survives lineup changes`() = runTest {
        val r = rig(settings = AppSettings(), last = 1)
        val preview = Channel(id = "preview", number = 0, name = "Sky News", url = "http://x/p.m3u8")
        r.controller.playFromApp(preview)
        assertEquals("preview", r.controller.current.value?.id)
        assertEquals(1, r.store.value)
        r.controller.channelUp() // from a preview, up goes to the first channel
        assertEquals(1, r.controller.current.value?.number)
    }

    @Test
    fun `channel list opens on the channel being watched and ok watches the highlighted one`() = runTest {
        val r = rig(last = 1)
        r.controller.onAppVisible(true)
        r.controller.toggleList()
        assertEquals(0, r.controller.listIndex.value)
        r.controller.onListKey(RemoteKey.UP) // wraps to the last channel
        assertEquals(3, r.controller.listIndex.value)
        assertTrue(r.controller.onListKey(RemoteKey.OK))
        assertEquals(null, r.controller.listIndex.value)
        assertEquals(4, r.controller.current.value?.number)
        // Volume has no RemoteKey at all (RemoteKeysEquivalenceTest); MENU is a named key the list passes on.
        assertFalse(r.controller.onListKey(RemoteKey.MENU), "menu is not the list's")
    }

    @Test
    fun `channel list closes by itself and sends a youtube-app channel back to youtube`() = runTest {
        val r = rig(last = 2)
        r.controller.onAppVisible(true)
        assertEquals(listOf(2), r.launcher.opened)
        r.controller.openList()
        advanceTimeBy(59_000)
        assertTrue(r.controller.isListOpen())
        r.controller.onListKey(RemoteKey.DOWN) // any key keeps it open longer
        advanceTimeBy(59_000)
        assertTrue(r.controller.isListOpen())
        advanceTimeBy(1_001)
        assertFalse(r.controller.isListOpen())
        assertEquals(listOf(2, 2), r.launcher.opened)
        assertEquals(2, r.controller.current.value?.number)
    }

    @Test
    fun `the list button over youtube brings simple tv forward and youtube waits`() = runTest {
        val r = rig(last = 2)
        r.controller.toggleList()
        assertEquals(1, r.launcher.broughtToFront)
        r.controller.onAppVisible(true)
        assertTrue(r.launcher.opened.isEmpty(), "youtube stays closed while the list is up")
        r.controller.onRemoteKey(RemoteKey.BACK)
        assertFalse(r.controller.isListOpen())
        assertEquals(listOf(2), r.launcher.opened)
    }

    @Test
    fun `a digit in the list closes it and types a number`() = runTest {
        val r = rig(last = 1)
        r.controller.onAppVisible(true)
        r.controller.openList()
        r.controller.onRemoteKey(RemoteKey.digit(4))
        assertFalse(r.controller.isListOpen())
        assertEquals("4", r.controller.tuner.pendingDigits.value)
        advanceTimeBy(1501)
        assertEquals(4, r.controller.current.value?.number)
    }

    @Test
    fun `a lone zero goes back to the previous channel and back again`() = runTest {
        val r = rig(last = 1)
        r.controller.onAppVisible(true)
        r.controller.onRemoteKey(RemoteKey.digit(4)); advanceTimeBy(1501)
        assertEquals(4, r.controller.current.value?.number)
        r.controller.onRemoteKey(RemoteKey.DIGIT_0); advanceTimeBy(1501)
        assertEquals(1, r.controller.current.value?.number)
        r.controller.onRemoteKey(RemoteKey.DIGIT_0); advanceTimeBy(1501)
        assertEquals(4, r.controller.current.value?.number)
        assertTrue(r.controller.previousChannel())
        assertEquals(1, r.controller.current.value?.number)
    }

    @Test
    fun `with no previous channel a lone zero lands on the first channel`() = runTest {
        val r = rig(last = 4)
        r.controller.onAppVisible(true)
        assertFalse(r.controller.previousChannel())
        r.controller.onRemoteKey(RemoteKey.DIGIT_0); advanceTimeBy(1501)
        assertEquals(1, r.controller.current.value?.number)
    }

    @Test
    fun `buttons get their jobs from the settings`() = runTest {
        val r = rig()
        assertEquals(ButtonRoles.Role.CHANNEL_LIST, r.controller.roleOf(SavedKeyCodes.GUIDE))
        r.settings.value = r.settings.value.copy(listButtons = emptyList(), previousButtons = listOf(BOOKMARK))
        assertEquals(null, r.controller.roleOf(SavedKeyCodes.GUIDE))
        assertEquals(ButtonRoles.Role.PREVIOUS_CHANNEL, r.controller.roleOf(BOOKMARK))
    }

    @Test
    fun `ok while watching shows the banner and ends typed digits and never opens the list`() = runTest {
        val r = rig(last = 1)
        r.controller.onAppVisible(true)
        r.controller.onRemoteKey(RemoteKey.OK)
        runCurrent()
        assertFalse(r.controller.isListOpen())
        assertTrue(r.controller.bannerVisible.value)
        r.controller.onRemoteKey(RemoteKey.digit(4))
        r.controller.onRemoteKey(RemoteKey.OK)
        runCurrent()
        assertFalse(r.controller.isListOpen())
        assertEquals(4, r.controller.current.value?.number)
    }

    @Test
    fun `left alone the list closes and the channel that was on stays on`() = runTest {
        val r = rig(last = 1)
        r.controller.onAppVisible(true)
        r.controller.openList()
        r.controller.onListKey(RemoteKey.UP) // channel 4, a stream, in the preview window
        advanceTimeBy(60_001)
        assertFalse(r.controller.isListOpen())
        assertEquals(1, r.controller.current.value?.number, "only OK changes channel")
    }

    @Test
    fun `channel up steps over channels that just failed`() = runTest {
        val r = rig(last = 1)
        r.controller.onAppVisible(true)
        r.controller.skipWhenZapping = { it.number == 2 || it.number == 3 }
        r.controller.channelUp()
        assertEquals(4, r.controller.current.value?.number)
        r.controller.channelDown()
        assertEquals(1, r.controller.current.value?.number)
    }

    @Test
    fun `playlist channels play inside simple tv even when youtube channels open in the app`() {
        runTest {
            val r = rig()
            val pl = Channel(id = "p9", number = 9, name = "Songs", type = SourceType.YOUTUBE,
                url = "https://www.youtube.com/playlist?list=PLVVfonyXVJI3lLAOb1_wDrgBonbhI6gEK")
            assertFalse(r.controller.usesExternalPlayer(pl))
            assertTrue(r.controller.usesExternalPlayer(yt(2)))
        }
    }
}
