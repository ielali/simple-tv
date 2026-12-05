package com.ielali.simpletv.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Where films stopped, kept in memory at once and written after (M5 slice 3). */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchStoreTest {
    private val dir = Files.createTempDirectory("watch").toFile()
    private val path = File(dir, "watch_progress.json")
    private val providers = mutableSetOf("p1", "p2")
    private val hour = 3_600_000L

    @After fun clean() { dir.deleteRecursively() }

    private fun TestScope.store(prune: Boolean = true) =
        WatchStore(path, backgroundScope, known = { it in providers }, clock = { 7L }, prune = prune, io = StandardTestDispatcher(testScheduler))

    /** The file is written through JsonStore, on a real IO thread: wait for it a little. */
    private fun TestScope.settle(done: () -> Boolean) {
        repeat(400) {
            runCurrent()
            if (done()) return
            Thread.sleep(5)
        }
    }

    private fun onDisk(): WatchFile = Json { ignoreUnknownKeys = true }.decodeFromString(WatchFile.serializer(), path.readText())

    @Test fun `a place shows at once and reaches the file after`() = runTest {
        val s = store()
        s.record("p1", CatalogType.FILM, "7", 600_000, hour, ended = false)
        // Before any write has run: the screens already read it.
        assertEquals(600_000L, WatchProgress.place(s.file.value, "p1", CatalogType.FILM, "7")?.positionMs)
        assertFalse(path.exists())
        settle { path.exists() }
        assertEquals(s.current(), onDisk())
    }

    @Test fun `many saves in a row are written as the last of them`() = runTest {
        val s = store()
        for (i in 1..50) s.record("p1", CatalogType.FILM, "7", 60_000L * i, hour, ended = false)
        settle { path.exists() && onDisk() == s.current() }
        assertEquals(3_000_000L, WatchProgress.place(onDisk(), "p1", CatalogType.FILM, "7")?.positionMs)
    }

    @Test fun `a subscription removed keeps no place though its film saves after`() = runTest {
        val s = store()
        s.record("p1", CatalogType.FILM, "7", 600_000, hour, ended = false)
        providers -= "p1"
        s.forget("p1")
        // The film still playing as its subscription went: its last save comes after.
        s.record("p1", CatalogType.FILM, "7", 660_000, hour, ended = false)
        settle { path.exists() && onDisk().places.isEmpty() }
        assertTrue(s.current().places.isEmpty())
        assertTrue(onDisk().places.isEmpty())
    }

    @Test fun `places of subscriptions no longer on the TV go at the start`() = runTest {
        val f = WatchProgress.record(WatchProgress.record(WatchFile(), "p1", CatalogType.FILM, "7", 600_000, hour, 1), "gone", CatalogType.FILM, "8", 600_000, hour, 2)
        path.writeText(Json.encodeToString(WatchFile.serializer(), f))
        val s = store()
        assertEquals(listOf("7"), s.current().places.map { it.id })
        settle { onDisk().places.size == 1 }
        assertEquals(listOf("7"), onDisk().places.map { it.id })
    }

    @Test fun `while a restore waits half done nothing is pruned`() = runTest {
        val f = WatchProgress.record(WatchFile(), "gone", CatalogType.FILM, "8", 600_000, hour, 2)
        path.writeText(Json.encodeToString(WatchFile.serializer(), f))
        val s = store(prune = false)
        assertEquals(listOf("8"), s.current().places.map { it.id })
        assertNull(WatchProgress.place(s.current(), "p1", CatalogType.FILM, "8"))
    }

    @Test fun `a subscription removed while a save is under way keeps no place`() = runTest {
        val asked = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        // The save is held as it asks whether its subscription is on the TV.
        val s = WatchStore(path, backgroundScope, known = { p ->
            val on = p in providers
            asked.countDown()
            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            on
        }, clock = { 7L }, prune = false, io = StandardTestDispatcher(testScheduler))
        val saver = Thread { s.record("p1", CatalogType.FILM, "7", 600_000, hour, ended = false) }
        saver.start()
        assertTrue(asked.await(5, java.util.concurrent.TimeUnit.SECONDS))
        // The page removes the subscription now: it waits for the save, or (were the two not one
        // step) is done before the save goes on.
        val page = Thread {
            providers -= "p1"
            s.forget("p1")
        }
        page.start()
        val until = System.currentTimeMillis() + 5_000
        while (page.state != Thread.State.BLOCKED && page.state != Thread.State.TERMINATED && System.currentTimeMillis() < until) Thread.sleep(1)
        release.countDown()
        saver.join(5_000)
        page.join(5_000)
        assertTrue(s.current().places.isEmpty())
    }

    @Test fun `a backup holds the places as the TV shows them though the file is not written yet`() = runTest {
        // The writer never runs here: nothing reaches the file.
        val s = WatchStore(path, backgroundScope, known = { it in providers }, clock = { 7L }, io = StandardTestDispatcher(testScheduler))
        assertNull(s.backup.snapshot())
        s.record("p1", CatalogType.FILM, "7", 600_000, hour, ended = false)
        assertFalse(path.exists())
        val bytes = s.backup.snapshot()!!
        assertEquals("watch_progress.json", s.backup.name)
        assertEquals(s.current(), Json { ignoreUnknownKeys = true }.decodeFromString(WatchFile.serializer(), bytes.decodeToString()))
    }
}
