package com.ielali.simpletv.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RestoreJournalTest {

    private val dir = Files.createTempDirectory("journal").toFile()
    private val journal = RestoreJournal(dir)

    @After
    fun cleanUp() { dir.deleteRecursively() }

    private fun file(name: String) = File(dir, name)
    private fun write(name: String, text: String) = file(name).apply { parentFile.mkdirs(); writeText(text) }
    private fun staged(vararg pairs: Pair<String, String>) = pairs.associate { it.first to it.second.toByteArray() }

    @Test
    fun `staging touches no live file until the restore completes`() {
        write("channels.json", "old lineup")
        journal.stage(staged("channels.json" to "new lineup"))
        assertEquals("old lineup", file("channels.json").readText())
        assertTrue(journal.pending())
    }

    @Test
    fun `completing moves every staged file over its target and cleans up`() {
        write("channels.json", "old lineup")
        write("youtube_playlists.json", "not in the backup")
        write("catalog/catalog_p1.json", "a cache")
        journal.stage(staged("channels.json" to "new lineup", "secrets.json" to "new secrets", "guide/overrides.json" to "new matches"))

        assertEquals(listOf("channels.json", "secrets.json", "guide/overrides.json"), journal.complete())

        assertEquals("new lineup", file("channels.json").readText())
        assertEquals("new secrets", file("secrets.json").readText())
        assertEquals("new matches", file("guide/overrides.json").readText())
        assertEquals("not in the backup", file("youtube_playlists.json").readText())
        assertEquals("a cache", file("catalog/catalog_p1.json").readText())
        assertFalse(journal.pending())
        assertFalse(file(RestoreJournal.STAGING).exists())
        assertFalse(file(RestoreJournal.MARKER).exists())
    }

    @Test
    fun `nothing pending is nothing to do`() {
        write("channels.json", "lineup")
        assertEquals(emptyList<String>(), journal.complete())
        assertEquals("lineup", file("channels.json").readText())
    }

    @Test
    fun `a staging directory without its marker is thrown away`() {
        // The process died while staging: the import never happened.
        write("channels.json", "old lineup")
        write("${RestoreJournal.STAGING}/channels.json", "half staged")
        assertFalse(journal.pending())
        assertEquals(emptyList<String>(), journal.complete())
        assertEquals("old lineup", file("channels.json").readText())
        assertFalse(file(RestoreJournal.STAGING).exists())
    }

    @Test
    fun `a restore cut short between two renames finishes at the next start`() {
        write("channels.json", "old lineup")
        write("settings.json", "old settings")
        journal.stage(staged("channels.json" to "new lineup", "settings.json" to "new settings"))
        // The first rename happened, then the TV lost power.
        assertTrue(file("${RestoreJournal.STAGING}/channels.json").renameTo(file("channels.json")))

        assertEquals(listOf("channels.json", "settings.json"), journal.complete())
        assertEquals("new lineup", file("channels.json").readText())
        assertEquals("new settings", file("settings.json").readText())
        // And again: nothing left to do.
        assertEquals(emptyList<String>(), journal.complete())
        assertEquals("new lineup", file("channels.json").readText())
    }

    @Test
    fun `a new staging replaces one that was never completed`() {
        journal.stage(staged("channels.json" to "first", "settings.json" to "first settings"))
        journal.stage(staged("channels.json" to "second"))
        journal.complete()
        assertEquals("second", file("channels.json").readText())
        assertFalse(file("settings.json").exists())
    }

    @Test
    fun `discarding drops a staged restore`() {
        write("channels.json", "old lineup")
        journal.stage(staged("channels.json" to "new lineup"))
        journal.discard()
        assertFalse(journal.pending())
        journal.complete()
        assertEquals("old lineup", file("channels.json").readText())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `only backup files can be staged`() {
        journal.stage(staged("../outside.json" to "x"))
    }

    @Test
    fun `a marker naming a file outside the backup is ignored`() {
        file(RestoreJournal.STAGING).mkdirs()
        write("${RestoreJournal.STAGING}/x.json", "evil")
        file(RestoreJournal.MARKER).writeText("../x.json\nx.json\n")
        assertEquals(emptyList<String>(), journal.complete())
        assertFalse(file("x.json").exists())
        assertFalse(file(RestoreJournal.MARKER).exists())
    }
}
