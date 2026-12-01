package com.ielali.simpletv.data

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RestoreJournalTest {

    private val dir = Files.createTempDirectory("journal").toFile()
    private var now = 5_000L

    @After
    fun cleanUp() { dir.deleteRecursively() }

    private class Crash(step: String) : RuntimeException(step)

    /**
     * A journal whose renames fail for [failing] targets, which "loses power" at step number [crashAt],
     * whose writes fail for files named in [unwritable], and which records each directory sync.
     */
    private fun journal(
        failing: Set<String> = emptySet(),
        crashAt: Int = -1,
        steps: MutableList<String>? = null,
        unwritable: Set<String> = emptySet(),
        syncs: MutableList<Sync>? = null,
    ): RestoreJournal {
        var n = 0
        return RestoreJournal(
            dir,
            clock = { now },
            rename = { from, to -> if (to.name in failing.map { File(it).name }) false else RestoreJournal.defaultRename(from, to) },
            step = { s -> steps?.add(s); if (n++ == crashAt) throw Crash(s) },
            dirSync = { d -> syncs?.add(Sync(d.relativeTo(dir).path.ifEmpty { "." }, file(RestoreJournal.MARKER).isFile, file(RestoreJournal.PREVIOUS).exists())) },
            write = { f, bytes ->
                if (unwritable.any { f.name.startsWith(it) }) throw java.io.IOException("No space left on device")
                RestoreJournal.writeSynced(f, bytes)
            },
        )
    }

    /** A directory sync, and what was on disk when it happened. */
    private data class Sync(val dir: String, val marker: Boolean, val previous: Boolean)

    private fun file(name: String) = File(dir, name)
    private fun write(name: String, bytes: ByteArray) = file(name).apply { parentFile.mkdirs(); writeBytes(bytes) }
    private fun write(name: String, text: String) = write(name, text.toByteArray())

    /** Bytes no text round trip would keep. */
    private val oldLineup = ByteArray(300) { (it * 7 + 1).toByte() }
    private val oldSettings = "old settings".toByteArray()

    private val backup = mapOf(
        "channels.json" to "new lineup".toByteArray(),
        "settings.json" to "new settings".toByteArray(),
        "secrets.json" to "new secrets".toByteArray(),
    )

    private fun tvBefore() {
        write("channels.json", oldLineup)
        write("settings.json", oldSettings)
        // No secrets.json yet: the TV never had a PIN or a key.
        write("youtube_playlists.json", "not in the backup")
        write("catalog/catalog_p1.json", "a cache")
    }

    private fun assertAllNew() {
        for ((name, bytes) in backup) assertArrayEquals(name, bytes, file(name).readBytes())
        assertUntouched()
    }

    private fun assertAllOld() {
        assertArrayEquals(oldLineup, file("channels.json").readBytes())
        assertArrayEquals(oldSettings, file("settings.json").readBytes())
        assertFalse("secrets.json did not exist before", file("secrets.json").exists())
        assertUntouched()
    }

    private fun assertUntouched() {
        assertEquals("not in the backup", file("youtube_playlists.json").readText())
        assertEquals("a cache", file("catalog/catalog_p1.json").readText())
    }

    private fun assertClean() {
        assertFalse(journal().pending())
        for (name in listOf(RestoreJournal.STAGING, RestoreJournal.PREVIOUS, RestoreJournal.MARKER)) assertFalse(name, file(name).exists())
    }

    @Test
    fun `staging touches no live file until the restore completes`() {
        tvBefore()
        journal().stage("r1", backup)
        assertAllOld()
        assertTrue(journal().pending())
    }

    @Test
    fun `a staged restore is never replaced by another`() {
        tvBefore()
        journal().stage("r1", backup)
        try {
            journal().stage("r2", mapOf("channels.json" to "other".toByteArray()))
            fail("a second restore replaced the first")
        } catch (e: IllegalStateException) {
            // expected
        }
        journal().complete()
        assertAllNew()
        assertEquals("r1", journal().result()!!.id)
    }

    @Test
    fun `completing moves every staged file over its target, records success and cleans up`() {
        tvBefore()
        journal().stage("r1", backup + ("guide/overrides.json" to "new matches".toByteArray()))
        now = 9_000L
        val outcome = journal().complete()!!
        assertEquals(RestoreJournal.Outcome("r1", ok = true, reason = "", at = 9_000L), outcome)
        assertEquals(outcome, journal().result())
        assertAllNew()
        assertEquals("new matches", file("guide/overrides.json").readText())
        assertClean()
        // And again: nothing left to do, the result stays.
        assertNull(journal().complete())
        assertEquals(outcome, journal().result())
    }

    @Test
    fun `nothing pending is nothing to do`() {
        tvBefore()
        assertNull(journal().complete())
        assertNull(journal().result())
        assertAllOld()
    }

    @Test
    fun `a staging without its marker is thrown away`() {
        // The process died while staging: the import never happened.
        tvBefore()
        write("${RestoreJournal.STAGING}/channels.json", "half staged")
        write("${RestoreJournal.PREVIOUS}/channels.json", "half copied")
        assertFalse(journal().pending())
        assertNull(journal().complete())
        assertAllOld()
        assertClean()
    }

    @Test
    fun `a rename that fails half-way puts back the exact previous files`() {
        tvBefore()
        journal().stage("r1", backup)
        // channels.json moves, then settings.json cannot.
        val outcome = journal(failing = setOf("settings.json")).complete()!!
        assertFalse(outcome.ok)
        assertEquals("r1", outcome.id)
        assertTrue(outcome.reason, outcome.reason.contains("settings.json"))
        assertAllOld()
        assertClean()
        assertEquals(outcome, journal().result())
    }

    @Test
    fun `a staged file gone missing changes nothing and records the failure`() {
        tvBefore()
        journal().stage("r1", backup)
        assertTrue(file("${RestoreJournal.STAGING}/settings.json").delete())
        val outcome = journal().complete()!!
        assertFalse(outcome.ok)
        assertTrue(outcome.reason, outcome.reason.contains("settings.json"))
        assertAllOld()
        assertClean()
    }

    @Test
    fun `a staged file cut short changes nothing and records the failure`() {
        tvBefore()
        journal().stage("r1", backup)
        file("${RestoreJournal.STAGING}/channels.json").writeText("new")
        assertFalse(journal().complete()!!.ok)
        assertAllOld()
    }

    @Test
    fun `a crash at any step of a restore ends with all of the backup`() {
        tvBefore()
        val steps = ArrayList<String>()
        journal().stage("r1", backup)
        journal(steps = steps).complete()
        assertTrue(steps.toString(), steps.size >= 4)
        for (crashAt in steps.indices) {
            dir.listFiles()!!.forEach { it.deleteRecursively() }
            tvBefore()
            journal().stage("r1", backup)
            try {
                journal(crashAt = crashAt).complete()
                fail("no crash at ${steps[crashAt]}")
            } catch (e: Crash) {
                // The power went at this step; the next start carries on.
            }
            val outcome = journal().complete() ?: journal().result()
            assertTrue("after a crash at ${steps[crashAt]}: $outcome", outcome!!.ok)
            assertAllNew()
            assertClean()
        }
    }

    @Test
    fun `a crash at any step of a rollback ends with all of the old files`() {
        tvBefore()
        val steps = ArrayList<String>()
        journal().stage("r1", backup)
        journal(failing = setOf("secrets.json"), steps = steps).complete()
        assertTrue(steps.toString(), steps.any { it.startsWith("rollback") })
        for (crashAt in steps.indices) {
            dir.listFiles()!!.forEach { it.deleteRecursively() }
            tvBefore()
            journal().stage("r1", backup)
            try {
                journal(failing = setOf("secrets.json"), crashAt = crashAt).complete()
                fail("no crash at ${steps[crashAt]}")
            } catch (e: Crash) {
                // The power went at this step.
            }
            // The next start: the rename that failed may work now, or not; either way the TV is whole.
            val outcome = journal(failing = setOf("secrets.json")).complete() ?: journal().result()
            val after = steps[crashAt]
            if (outcome!!.ok) assertAllNew() else assertAllOld()
            // Once the rollback has begun, it is finished, never undone.
            if (steps.indexOfFirst { it.startsWith("rollback") } <= crashAt) {
                assertFalse("after a crash at $after", outcome.ok)
                assertAllOld()
            }
            assertClean()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `only backup files can be staged`() {
        journal().stage("r1", mapOf("../outside.json" to "x".toByteArray()))
    }

    @Test
    fun `a marker naming a file outside the backup restores nothing`() {
        tvBefore()
        write("${RestoreJournal.STAGING}/x.json", "evil")
        file(RestoreJournal.MARKER).writeText("id=r9\nphase=staged\nfile=../x.json|0|4\nfile=x.json|0|4\n")
        val outcome = journal().complete()!!
        assertFalse(outcome.ok)
        assertFalse(file("x.json").exists())
        assertAllOld()
        assertClean()
    }

    @Test
    fun `directories are synced after their entries change, the marker last`() {
        tvBefore()
        val syncs = ArrayList<Sync>()
        journal(syncs = syncs).stage("r1", backup)
        val dirs = syncs.map { it.dir }
        // The staged files and the copies are durable before the marker that makes them real.
        assertTrue(dirs.toString(), dirs.indexOf(RestoreJournal.STAGING) in 0 until dirs.indexOf(RestoreJournal.PREVIOUS))
        assertEquals(".", dirs.last())
        assertTrue(syncs.last().marker)
        assertTrue(syncs.filter { it.dir != "." }.none { it.marker })

        syncs.clear()
        journal(syncs = syncs).complete()
        val top = syncs.filter { it.dir == "." }
        // A sync of the files directory after the phase change and after each file put in place.
        assertTrue(syncs.toString(), top.size >= backup.size + 2)
        // The marker's end is durable before the copies for a rollback go.
        val last = top.last()
        assertFalse(last.marker)
        assertTrue("the copies went before the marker's end was durable", last.previous)
    }

    @Test
    fun `a missing copy of an old file stops the restore before anything changes`() {
        tvBefore()
        journal().stage("r1", backup)
        assertTrue(file("${RestoreJournal.PREVIOUS}/settings.json").delete())
        val outcome = journal().complete()!!
        assertFalse(outcome.ok)
        assertTrue(outcome.reason, outcome.reason.contains("settings.json"))
        assertAllOld()
        assertClean()
    }

    @Test
    fun `an outcome that cannot be written is still finished and reported`() {
        tvBefore()
        val j = journal(unwritable = setOf(RestoreJournal.RESULT))
        j.stage("r1", backup)
        val outcome = j.complete()!!
        assertTrue(outcome.ok)
        assertAllNew()
        assertFalse(j.pending())
        // Not on disk, but this process still knows.
        assertNull(journal().result())
        assertEquals(outcome, j.result())
    }

    @Test
    fun `a rollback that cannot write stays staged, is reported, and finishes at a later start`() {
        tvBefore()
        journal().stage("r1", backup)
        // secrets.json cannot be put in place, and then the disk is full: the old files cannot go back.
        val stuck = journal(failing = setOf("secrets.json"), unwritable = setOf("channels.json", "settings.json")).complete()!!
        assertFalse(stuck.ok)
        assertFalse(stuck.done)
        assertTrue(journal().pending())
        assertEquals("rollback", journal().phase())
        // The next start, with room again: the rollback finishes.
        val outcome = journal(failing = setOf("secrets.json")).complete()!!
        assertFalse(outcome.ok)
        assertTrue(outcome.done)
        assertAllOld()
        assertClean()
    }

    @Test
    fun `a restore still waiting can be cancelled, one under way cannot`() {
        tvBefore()
        journal().stage("r1", backup)
        assertEquals("r1", journal().pendingId())
        assertEquals(RestoreJournal.Cancel.CANCELLED, journal().cancel())
        assertAllOld()
        assertClean()
        assertNull(journal().pendingId())
        assertEquals(RestoreJournal.Cancel.NONE, journal().cancel())

        journal().stage("r2", backup)
        try { journal(crashAt = 0).complete() } catch (e: Crash) { /* the power went after "verified" */ }
        assertEquals("forward", journal().phase())
        assertEquals(RestoreJournal.Cancel.STARTED, journal().cancel())
        assertTrue(journal().pending())
        journal().complete()
        assertAllNew()
    }
}
