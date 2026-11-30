package com.ielali.simpletv.player

import com.ielali.simpletv.data.PlaylistQueue
import com.ielali.simpletv.data.QueueEntry
import com.ielali.simpletv.tv.RemoteKey
import com.ielali.simpletv.player.QueueKeys.Action
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class QueueKeysTest {
    @Test
    fun `right goes to the next one`() {
        assertEquals(Action.NEXT, QueueKeys.action(RemoteKey.RIGHT, 0))
        assertEquals(Action.NEXT, QueueKeys.action(RemoteKey.NEXT, 5_000))
    }

    @Test
    fun `left restarts or goes back when it has only just started`() {
        assertEquals(Action.RESTART, QueueKeys.action(RemoteKey.LEFT, 60_000))
        assertEquals(Action.PREVIOUS, QueueKeys.action(RemoteKey.LEFT, 4_000))
        assertEquals(Action.PREVIOUS, QueueKeys.action(RemoteKey.LEFT, QueueKeys.RESTART_WINDOW_MS))
    }

    @Test
    fun `ok and play-pause pause and carry on while up and down are left to channel changes`() {
        assertEquals(Action.TOGGLE_PAUSE, QueueKeys.action(RemoteKey.OK, 0))
        assertEquals(Action.TOGGLE_PAUSE, QueueKeys.action(RemoteKey.PLAY_PAUSE, 0))
        assertNull(QueueKeys.action(RemoteKey.UP, 0))
        assertNull(QueueKeys.action(RemoteKey.CHANNEL_DOWN, 0))
        assertEquals(Action.FORWARD, QueueKeys.action(RemoteKey.FAST_FORWARD, 0))
    }

    @Test
    fun `page actions by name`() {
        assertEquals(Action.NEXT, QueueKeys.fromName("next"))
        assertEquals(Action.PLAY, QueueKeys.fromName("resume"))
        assertNull(QueueKeys.fromName("explode"))
    }

    @Test
    fun `previous wraps from the first to the last`() {
        val q = (1..3).map { QueueEntry("$it", "Item $it", "", null, null) }
        assertEquals(2, PlaylistQueue.previousIndex(q, 0))
        assertEquals(0, PlaylistQueue.previousIndex(q, 1))
        assertEquals(0, PlaylistQueue.previousIndex(emptyList(), 0))
    }
}
