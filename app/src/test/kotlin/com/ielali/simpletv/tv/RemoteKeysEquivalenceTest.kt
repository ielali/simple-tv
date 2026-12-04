package com.ielali.simpletv.tv

import android.view.KeyEvent
import com.ielali.simpletv.data.AppSettings
import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.data.ChannelList
import com.ielali.simpletv.data.SourceType
import com.ielali.simpletv.data.YouTubePlayback
import com.ielali.simpletv.guard.ButtonRoles
import com.ielali.simpletv.guard.GuardConfig
import com.ielali.simpletv.guard.GuardKeys
import com.ielali.simpletv.guard.HomeGuardPolicy
import com.ielali.simpletv.guard.KeyAction
import com.ielali.simpletv.player.QueueKeys
import com.ielali.simpletv.tv.ChannelListNav.Step
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Remote keys now reach shared code as [RemoteKey]s (ADR-035). For every Android key code 0..320 this
 * checks that the new path (code -> RemoteKeys.of -> shared logic) does what the old code-based logic
 * did. The old decision code is copied below, verbatim but for names, as the reference.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteKeysEquivalenceTest {

    private val codes = 0..320

    // ---- The reference: the code-based logic as it was on full-mode before RemoteKey ----

    /** Old ChannelListNav.onKey. */
    private fun oldListKey(keyCode: Int, index: Int, size: Int, page: Int): Step {
        if (size <= 0) return Step.Close
        return when (keyCode) {
            GuardKeys.DPAD_UP -> Step.Highlight(ChannelListNav.step(index, size, -1))
            GuardKeys.DPAD_DOWN -> Step.Highlight(ChannelListNav.step(index, size, 1))
            GuardKeys.CHANNEL_UP, GuardKeys.PAGE_UP, GuardKeys.DPAD_LEFT -> Step.Highlight(ChannelListNav.page(index, size, -page))
            GuardKeys.CHANNEL_DOWN, GuardKeys.PAGE_DOWN, GuardKeys.DPAD_RIGHT -> Step.Highlight(ChannelListNav.page(index, size, page))
            GuardKeys.DPAD_CENTER, GuardKeys.ENTER, GuardKeys.NUMPAD_ENTER -> Step.Watch(index.coerceIn(0, size - 1))
            GuardKeys.BACK, GuardKeys.ESCAPE -> Step.Close
            in GuardKeys.DIGIT_0..GuardKeys.DIGIT_9 -> Step.Digit(keyCode - GuardKeys.DIGIT_0)
            in GuardKeys.NUMPAD_0..GuardKeys.NUMPAD_9 -> Step.Digit(keyCode - GuardKeys.NUMPAD_0)
            GuardKeys.INFO, GuardKeys.GUIDE, GuardKeys.TV,
            GuardKeys.MEDIA_PLAY_PAUSE, GuardKeys.MEDIA_PLAY, GuardKeys.MEDIA_PAUSE,
            GuardKeys.MEDIA_NEXT, GuardKeys.MEDIA_PREVIOUS, GuardKeys.MEDIA_FAST_FORWARD, GuardKeys.MEDIA_REWIND -> Step.Ignore
            else -> Step.Pass
        }
    }

    /** Old QueueKeys.KEYS. */
    private val oldQueueKeys = setOf(
        GuardKeys.DPAD_LEFT, GuardKeys.DPAD_RIGHT,
        GuardKeys.DPAD_CENTER, GuardKeys.ENTER, GuardKeys.NUMPAD_ENTER,
        GuardKeys.MEDIA_PLAY_PAUSE, GuardKeys.MEDIA_PLAY, GuardKeys.MEDIA_PAUSE,
        GuardKeys.MEDIA_NEXT, GuardKeys.MEDIA_PREVIOUS, GuardKeys.MEDIA_FAST_FORWARD, GuardKeys.MEDIA_REWIND,
    )

    /** Old QueueKeys.action. */
    private fun oldQueueAction(keyCode: Int, positionMs: Long): QueueKeys.Action? = when (keyCode) {
        GuardKeys.DPAD_RIGHT, GuardKeys.MEDIA_NEXT -> QueueKeys.Action.NEXT
        GuardKeys.DPAD_LEFT, GuardKeys.MEDIA_PREVIOUS -> if (positionMs > QueueKeys.RESTART_WINDOW_MS) QueueKeys.Action.RESTART else QueueKeys.Action.PREVIOUS
        GuardKeys.DPAD_CENTER, GuardKeys.ENTER, GuardKeys.NUMPAD_ENTER, GuardKeys.MEDIA_PLAY_PAUSE -> QueueKeys.Action.TOGGLE_PAUSE
        GuardKeys.MEDIA_PLAY -> QueueKeys.Action.PLAY
        GuardKeys.MEDIA_PAUSE -> QueueKeys.Action.PAUSE
        GuardKeys.MEDIA_FAST_FORWARD -> QueueKeys.Action.FORWARD
        GuardKeys.MEDIA_REWIND -> QueueKeys.Action.BACK
        else -> null
    }

    /** Old TvViewModel.handles, with the view model's state as arguments. */
    private fun oldHandles(keyCode: Int, hasRole: Boolean, listOpen: Boolean, movesWithin: Boolean): Boolean = hasRole ||
        (listOpen && oldListKey(keyCode, 0, 1, 1) != Step.Pass) ||
        (keyCode in oldQueueKeys && movesWithin) || when (keyCode) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9,
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9,
        KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN,
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN,
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_GUIDE,
        KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS,
        KeyEvent.KEYCODE_BACK -> true
        else -> false
    }

    /** Old TvViewModel.LIST_REPEAT_KEYS. */
    private val oldListRepeat = setOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN,
    )

    /**
     * Old TvViewModel.onKeyDown, verbatim but for names: its effects are replaced by the decision they
     * stood for. ListKey and Remote went on to onListKey/onRemoteKey with the code (compared below).
     */
    private fun oldKeyDown(
        keyCode: Int, role: ButtonRoles.Role?, listOpen: Boolean, settingsVisible: Boolean, digitsPending: Boolean,
        film: Boolean, playlist: Boolean, filmPos: Long, playlistPos: Long,
    ): ScreenKeys.KeyDown {
        when (role) {
            ButtonRoles.Role.CHANNEL_LIST -> return ScreenKeys.KeyDown.ToggleList
            ButtonRoles.Role.PREVIOUS_CHANNEL -> return ScreenKeys.KeyDown.PreviousChannel
            // Newer than this code (ADR-039); the settings compared here never give a button that job.
            ButtonRoles.Role.MENU -> error("no Menu buttons before ADR-039")
            null -> Unit
        }
        if (listOpen) {
            if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_SETTINGS) {
                return ScreenKeys.KeyDown.ListToSettings
            }
            return ScreenKeys.KeyDown.ListKey
        }
        if (settingsVisible) {
            return if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_MENU) ScreenKeys.KeyDown.CloseSettings
            else ScreenKeys.KeyDown.Swallow
        }
        if (film && !digitsPending) {
            oldQueueAction(keyCode, filmPos)?.let { return ScreenKeys.KeyDown.Film(it) }
        }
        if (playlist && !digitsPending) {
            oldQueueAction(keyCode, playlistPos)?.let { return ScreenKeys.KeyDown.Playlist(it) }
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS -> ScreenKeys.KeyDown.OpenSettings
            else -> ScreenKeys.KeyDown.Remote
        }
    }

    /** Old TvController.onRemoteKey with the list closed, through the controller's public calls. */
    private fun oldRemoteKey(c: TvController, keyCode: Int): Boolean = when (keyCode) {
        in GuardKeys.DIGIT_0..GuardKeys.DIGIT_9 -> { c.tuner.onDigit(keyCode - GuardKeys.DIGIT_0); true }
        in GuardKeys.NUMPAD_0..GuardKeys.NUMPAD_9 -> { c.tuner.onDigit(keyCode - GuardKeys.NUMPAD_0); true }
        GuardKeys.CHANNEL_UP, GuardKeys.DPAD_UP, GuardKeys.PAGE_UP -> { c.channelUp(); true }
        GuardKeys.CHANNEL_DOWN, GuardKeys.DPAD_DOWN, GuardKeys.PAGE_DOWN -> { c.channelDown(); true }
        GuardKeys.DPAD_CENTER, GuardKeys.ENTER, GuardKeys.NUMPAD_ENTER -> {
            if (!c.tuner.onConfirm()) c.showBanner()
            true
        }
        GuardKeys.INFO, GuardKeys.GUIDE, GuardKeys.HOME, GuardKeys.TV -> { c.showBanner(); true }
        GuardKeys.BACK -> { c.tuner.onCancel(); true }
        else -> false
    }

    // ---- The new path, as MainActivity and the guard take it ----

    private fun newRemoteKey(c: TvController, keyCode: Int): Boolean = c.onRemoteKey(RemoteKeys.of(keyCode))
    private fun newListKey(keyCode: Int, index: Int, size: Int, page: Int): Step =
        ChannelListNav.onKey(RemoteKeys.of(keyCode), index, size, page)

    // ---- Pure decisions ----

    @Test
    fun `the channel list does the same with every key code`() {
        for (code in codes) for (size in listOf(0, 1, 2, 12)) for (index in listOf(0, 1, 5, 11)) for (page in listOf(1, 5)) {
            // Codes with no name included: an empty list closes on them as on any code.
            assertEquals("code $code index $index size $size page $page",
                oldListKey(code, index, size, page), newListKey(code, index, size, page))
        }
    }

    @Test
    fun `film and series keys do the same with every key code`() {
        for (code in codes) {
            val key = RemoteKeys.of(code)
            assertEquals("code $code", code in oldQueueKeys, key != null && key in QueueKeys.KEYS)
            for (pos in listOf(0L, 4_000L, QueueKeys.RESTART_WINDOW_MS, QueueKeys.RESTART_WINDOW_MS + 1, 60_000L)) {
                assertEquals("code $code at $pos", oldQueueAction(code, pos), key?.let { QueueKeys.action(it, pos) })
            }
        }
    }

    @Test
    fun `the screen keeps exactly the keys it kept before`() {
        val bools = listOf(false, true)
        for (code in codes) for (role in bools) for (list in bools) for (moves in bools) {
            assertEquals("code $code role $role list $list moves $moves",
                oldHandles(code, role, list, moves), ScreenKeys.handles(RemoteKeys.of(code), role, list, moves))
        }
        for (code in codes) {
            val key = RemoteKeys.of(code)
            for (open in listOf(false, true)) {
                assertEquals("repeat $code list $open", open && code in oldListRepeat, ScreenKeys.repeatsInList(key, open))
            }
        }
    }

    /** Caregiver button settings: none, out of the box, and spare buttons with no name in Telly. */
    private val buttonSettings = listOf(
        emptyList<Int>() to emptyList(),
        ButtonRoles.DEFAULT_LIST to emptyList(),
        listOf(GuardKeys.BOOKMARK, GuardKeys.INFO) to listOf(GuardKeys.FEATURED_APP_1, GuardKeys.PROG_BLUE, GuardKeys.DIGIT_0 + 5),
    )

    @Test
    fun `the screen dispatches every key code as it did`() {
        val bools = listOf(false, true)
        var calls = 0
        // Settings may change between handles() and onKeyDown() reading the button's job (a page save).
        for ((atHandles, atKeyDown) in buttonSettings.flatMap { a -> buttonSettings.map { b -> a to b } })
        for (code in codes) {
            val key = RemoteKeys.of(code)
            val roleH = ButtonRoles.roleOf(code, atHandles.first, atHandles.second)
            val roleK = ButtonRoles.roleOf(code, atKeyDown.first, atKeyDown.second)
            for (list in bools) for (overlay in bools) for (digits in bools) for (film in bools) for (playlist in bools)
            for ((filmPos, ytPos) in listOf(0L to 60_000L, 60_000L to 4_000L)) {
                val where = "code $code roles $roleH/$roleK list $list overlay $overlay digits $digits film $film playlist $playlist at $filmPos/$ytPos"
                val moves = film || playlist
                val old = if (!oldHandles(code, roleH != null, list, moves)) null
                    else oldKeyDown(code, roleK, list, overlay, digits, film, playlist, filmPos, ytPos)
                val new = if (!ScreenKeys.handles(key, roleH != null, list, moves)) null
                    else ScreenKeys.onKeyDown(key, roleK, list, overlay, digits, film, playlist, { filmPos }, { ytPos })
                assertEquals(where, old, new)
                calls++
            }
        }
        assertTrue(calls > 100_000)
    }

    @Test
    fun `volume, mute and power have no name and stay with the system`() {
        val system = listOf(
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_MUTE,
            KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_TV_POWER, KeyEvent.KEYCODE_SLEEP, KeyEvent.KEYCODE_WAKEUP,
            KeyEvent.KEYCODE_MEDIA_STOP,
        )
        for (code in system) {
            assertNull("code $code", RemoteKeys.of(code))
            assertFalse("code $code", ScreenKeys.handles(RemoteKeys.of(code), hasRole = false, listOpen = true, movesWithin = true))
            assertEquals("code $code", Step.Pass, newListKey(code, 6, 12, 5))
        }
    }

    @Test
    fun `menu, settings and back keep their own names`() {
        // The settings card closes on BACK or MENU but not SETTINGS, and the list opens it on MENU or SETTINGS.
        assertEquals(RemoteKey.MENU, RemoteKeys.of(KeyEvent.KEYCODE_MENU))
        assertEquals(RemoteKey.SETTINGS, RemoteKeys.of(KeyEvent.KEYCODE_SETTINGS))
        assertEquals(RemoteKey.BACK, RemoteKeys.of(KeyEvent.KEYCODE_BACK))
        assertEquals(RemoteKey.ESCAPE, RemoteKeys.of(KeyEvent.KEYCODE_ESCAPE))
        assertEquals(RemoteKey.OK, RemoteKeys.of(KeyEvent.KEYCODE_ENTER))
        assertEquals(RemoteKey.OK, RemoteKeys.of(KeyEvent.KEYCODE_NUMPAD_ENTER))
        assertEquals(RemoteKey.digit(3), RemoteKeys.of(KeyEvent.KEYCODE_NUMPAD_3))
        // Only those three codes are MENU, SETTINGS and BACK.
        for (code in codes) {
            val key = RemoteKeys.of(code)
            if (key == RemoteKey.MENU) assertEquals(KeyEvent.KEYCODE_MENU, code)
            if (key == RemoteKey.SETTINGS) assertEquals(KeyEvent.KEYCODE_SETTINGS, code)
            if (key == RemoteKey.BACK) assertEquals(KeyEvent.KEYCODE_BACK, code)
        }
    }

    @Test
    fun `every key the guard routes over youtube has a name`() {
        val cfg = GuardConfig()
        for (code in codes) for (pending in listOf(false, true)) {
            if (HomeGuardPolicy.onKeyDuringExternal(code, cfg, 0L, pending) == KeyAction.ROUTE) {
                assertTrue("code $code", RemoteKeys.of(code) != null)
            }
        }
    }

    // ---- The controller, run for real ----

    private class FakeLauncher : ExternalLauncher {
        val opened = mutableListOf<Int>()
        var broughtToFront = 0
        override fun open(channel: Channel): Boolean { opened += channel.number; return true }
        override fun bringAppToFront() { broughtToFront++ }
    }

    private class FakeHandOff : HandOffState {
        override var allowedExternalPackages: Set<String> = emptySet()
        override var externalLaunchedAt: Long = 0L
    }

    private class Rig(val c: TvController, val launcher: FakeLauncher, val handOff: FakeHandOff, val job: Job)

    private data class Snap(
        val handled: Boolean, val current: Int?, val digits: String, val banner: Boolean, val listIndex: Int?,
        val opened: List<Int>, val front: Int, val allowed: Set<String>,
    )

    private fun yt(n: Int) = Channel(id = "y$n", number = n, name = "YT $n", type = SourceType.YOUTUBE, url = "dQw4w9WgXc$n")
    private fun stream(n: Int) = Channel(id = "s$n", number = n, name = "TV $n", url = "http://x/$n.m3u8")
    private val lineup = ChannelList(channels = listOf(stream(1), yt(2), yt(3), stream(4), stream(7), stream(12)))

    private enum class State { STREAM, STREAM_DIGIT, OVER_YOUTUBE, OVER_YOUTUBE_DIGIT }

    private fun TestScope.rig(state: State, channels: MutableStateFlow<ChannelList> = MutableStateFlow(lineup)): Rig {
        val job = Job()
        val scope = CoroutineScope(backgroundScope.coroutineContext + job)
        val launcher = FakeLauncher()
        val handOff = FakeHandOff()
        val last = if (state == State.OVER_YOUTUBE || state == State.OVER_YOUTUBE_DIGIT) 2 else 1
        val store = object : LastChannelStore {
            var v: Int? = last
            override fun get() = v
            override fun put(number: Int) { v = number }
        }
        val c = TvController(
            scope, channels, MutableStateFlow(AppSettings(youtubePlayback = YouTubePlayback.YOUTUBE_APP)),
            launcher, store, handOff, clock = { testScheduler.currentTime },
            entryTimeoutMs = 1500, bannerMs = 3500, reopenGraceMs = 5000,
        )
        runCurrent()
        c.onAppVisible(true)
        if (state == State.OVER_YOUTUBE || state == State.OVER_YOUTUBE_DIGIT) c.onAppVisible(false)
        if (state == State.STREAM_DIGIT || state == State.OVER_YOUTUBE_DIGIT) c.tuner.onDigit(1)
        runCurrent()
        return Rig(c, launcher, handOff, job)
    }

    private fun Rig.snap(handled: Boolean) = Snap(
        handled, c.current.value?.number, c.tuner.pendingDigits.value, c.bannerVisible.value, c.listIndex.value,
        launcher.opened.toList(), launcher.broughtToFront, handOff.allowedExternalPackages,
    )

    @Test
    fun `the controller does the same with every key code while watching`() = runTest {
        for (state in State.entries) for (code in codes) {
            val old = rig(state)
            val new = rig(state)
            val oldHandled = oldRemoteKey(old.c, code)
            val newHandled = newRemoteKey(new.c, code)
            runCurrent()
            assertEquals("$state code $code", old.snap(oldHandled), new.snap(newHandled))
            advanceTimeBy(1501); runCurrent() // typed digits tune
            assertEquals("$state code $code after the entry timeout", old.snap(oldHandled), new.snap(newHandled))
            old.job.cancel(); new.job.cancel()
        }
    }

    @Test
    fun `the controller does the same with every key code while the list is open`() = runTest {
        val sorted = lineup.sorted()
        for (start in listOf(0, 3)) for (code in codes) {
            val r = rig(State.STREAM)
            r.c.listPage = 2
            r.c.openList()
            repeat(start) { r.c.onRemoteKey(RemoteKey.DOWN) }
            runCurrent()
            val before = r.snap(true)
            assertEquals(start, before.listIndex)
            val handled = newRemoteKey(r.c, code)
            runCurrent()
            val after = r.snap(handled)
            val where = "code $code from row $start"
            when (val step = oldListKey(code, start, sorted.size, 2)) {
                is Step.Highlight -> {
                    assertTrue(where, handled)
                    assertEquals(where, before.copy(listIndex = step.index), after)
                }
                is Step.Watch -> {
                    assertTrue(where, handled)
                    assertNull(where, after.listIndex)
                    assertEquals(where, sorted[step.index].number, after.current)
                }
                is Step.Digit -> {
                    assertTrue(where, handled)
                    assertNull(where, after.listIndex)
                    assertEquals(where, "${step.digit}", after.digits)
                    assertEquals(where, before.current, after.current)
                }
                Step.Close -> {
                    assertTrue(where, handled)
                    assertNull(where, after.listIndex)
                    assertEquals(where, before.current, after.current)
                }
                Step.Ignore -> {
                    assertTrue(where, handled)
                    assertEquals(where, before.copy(handled = true), after)
                }
                Step.Pass -> {
                    assertFalse(where, handled)
                    assertEquals(where, before.copy(handled = false), after)
                }
            }
            r.job.cancel()
        }
    }

    @Test
    fun `an open list whose channels all went closes on any key code`() = runTest {
        for (code in codes) {
            val channels = MutableStateFlow(lineup)
            val r = rig(State.STREAM, channels)
            r.c.openList()
            channels.value = ChannelList(channels = emptyList()) // the last channel removed on the page
            runCurrent()
            assertTrue("code $code", r.c.isListOpen())
            // The old onListKey(code) gave Close for every code here, named or not.
            assertEquals("code $code", Step.Close, oldListKey(code, 0, 0, 5))
            // Through the guard (onRemoteKey) here, and through the screen (ListKey -> onListKey) below.
            assertTrue("code $code", newRemoteKey(r.c, code))
            assertFalse("code $code", r.c.isListOpen())
            r.job.cancel()

            val screenChannels = MutableStateFlow(lineup)
            val viaScreen = rig(State.STREAM, screenChannels)
            viaScreen.c.openList()
            screenChannels.value = ChannelList(channels = emptyList())
            runCurrent()
            assertTrue("code $code via the screen", viaScreen.c.onListKey(RemoteKeys.of(code)))
            assertFalse("code $code via the screen", viaScreen.c.isListOpen())
            viaScreen.job.cancel()
        }
    }
}
