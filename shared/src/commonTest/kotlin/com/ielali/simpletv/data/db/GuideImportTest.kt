package com.ielali.simpletv.data.db

import com.ielali.simpletv.data.GuideChannel
import com.ielali.simpletv.data.Programme
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GuideImportTest {
    private val db = inMemoryTellyDatabase()
    private val dao = db.guide()
    private var now = 0L
    private val import = GuideImport(db) { now }

    @AfterTest
    fun close() = db.close()

    private fun ch(source: String, id: String) = GuideChannel("$source|$id", id, listOf(id.uppercase()), source)
    private fun p(start: Long, title: String = "P$start") = Programme(start, start + 10, title)

    /** A guide with [channels] channels of [each] programmes, read as a stream. */
    private fun guide(source: String, channels: Int, each: Int, onlyFirst: Boolean = false): suspend (GuideImport.Sink) -> Unit = { sink ->
        for (c in 0 until channels) {
            sink.channel(ch(source, "c$c"))
            if (!onlyFirst || c == 0) for (i in 0 until each) sink.programme("$source|c$c", p(i * 10L))
        }
    }

    @Test
    fun `a guide is written whole and replaces the source's old one`() = runTest {
        import.replace("free", GuideImport.Limits(), guide("free", 3, 4))
        assertEquals(12, dao.programmeCount())
        // A programme for a channel the guide never listed belongs to the source too.
        val counts = import.replace("free", GuideImport.Limits()) { sink ->
            sink.channel(ch("free", "a")); sink.programme("free|unlisted", p(0)); sink.programme("free|a", p(5))
        }
        assertEquals(listOf("free|a"), counts.channels.map { it.key })
        assertEquals(2, dao.programmeCount())
        assertEquals(listOf("free|a"), dao.channels().map { it.key })
        assertEquals("P5", dao.now("free|a", 6)?.title)
    }

    @Test
    fun `a read that fails part way leaves the old guide untouched`() = runTest {
        import.replace("free", GuideImport.Limits(), guide("free", 2, 3))
        import.replace("other", GuideImport.Limits(), guide("other", 1, 1))
        assertFailsWith<IllegalStateException> {
            import.replace("free", GuideImport.Limits()) { sink ->
                guide("free", 5, 3000)(sink) // past a batch, so rows were written before the failure
                error("connection lost")
            }
        }
        assertEquals(7, dao.programmeCount())
        assertEquals(setOf("free|c0", "free|c1", "other|c0"), dao.channels().map { it.key }.toSet())
    }

    @Test
    fun `a guide with no channels changes nothing`() = runTest {
        import.replace("free", GuideImport.Limits(), guide("free", 1, 2))
        assertFailsWith<GuideImport.Empty> { import.replace("free", GuideImport.Limits()) { } }
        assertEquals(2, dao.programmeCount())
    }

    @Test
    fun `a guide over the programme limit is kept for My channels only`() = runTest {
        val limits = GuideImport.Limits(maxProgrammes = 100)
        val counts = import.replaceOrLimit("free", limits) { sink, limited -> guide("free", 50, 10, onlyFirst = limited)(sink) }
        assertTrue(counts.limited)
        assertEquals(10, counts.programmes)
        assertEquals(50, counts.channels.size) // every channel stays for matching and search
        assertEquals(10, dao.programmeCount())

        val small = import.replaceOrLimit("free", limits) { sink, _ -> guide("free", 5, 10)(sink) }
        assertFalse(small.limited)
        assertEquals(50, dao.programmeCount())
    }

    @Test
    fun `a guide that reads for too long is kept for My channels only`() = runTest {
        val limits = GuideImport.Limits(maxMillis = 1_000)
        val counts = import.replaceOrLimit("free", limits) { sink, limited ->
            sink.channel(ch("free", "a"))
            for (i in 0 until 10_000) { if (!limited) now += 1; sink.programme("free|a", p(i * 10L)) }
        }
        assertTrue(counts.limited)
        assertEquals(10_000, dao.programmeCount())
    }

    @Test
    fun `a channel's short guide is replaced on its own and read back by prefix`() = runTest {
        dao.replaceChannel("short|ch1", listOf(p(0), p(10)))
        dao.replaceChannel("short|ch2", listOf(p(0)))
        dao.replaceChannel("short|ch1", listOf(p(20, "New")))
        assertEquals(mapOf("short|ch1" to listOf(p(20, "New")), "short|ch2" to listOf(p(0))), dao.programmesByChannel("short|"))
        assertEquals(listOf(p(20, "New")), dao.programmes("short|ch1"))
    }
}
