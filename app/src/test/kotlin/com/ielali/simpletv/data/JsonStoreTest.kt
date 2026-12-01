package com.ielali.simpletv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class JsonStoreTest {

    @Serializable
    data class Counter(val n: Int = 0, val label: String = "")

    private val dir = Files.createTempDirectory("jsonstore").toFile()
    private val file = File(dir, "counter.json")

    @After
    fun cleanUp() { dir.deleteRecursively() }

    private fun store() = JsonStore(file, Counter.serializer()) { Counter() }

    @Test
    fun `a backup copy is the file's bytes, and nothing when there is no file`() = runBlocking {
        val s = store()
        val slot = s.backup("counter.json")
        assertEquals("counter.json", slot.name)
        assertNull(slot.snapshot())
        s.replace(Counter(3, "three"))
        assertArrayEquals(file.readBytes(), slot.snapshot())
    }

    @Test
    fun `restoring writes the file and the running store reads it`() = runBlocking {
        val s = store()
        s.replace(Counter(1, "before"))
        val restored = """{"n":42,"label":"after"}""".toByteArray()
        s.backup("counter.json").restore(restored)
        assertEquals(Counter(42, "after"), s.current())
        assertEquals(Counter(42, "after"), s.value.value)
        assertArrayEquals(restored, file.readBytes())
        // A second store opened on the same file (the next start) sees the same.
        assertEquals(Counter(42, "after"), store().current())
    }

    @Test
    fun `restoring bytes the store cannot read leaves it at its default`() = runBlocking {
        val s = store()
        s.replace(Counter(5))
        s.backup("counter.json").restore("not json".toByteArray())
        assertEquals(Counter(), s.current())
    }

    @Test
    fun `writes leave no temporary file behind`() = runBlocking {
        val s = store()
        s.replace(Counter(1))
        s.backup("counter.json").restore("""{"n":2}""".toByteArray())
        assertEquals(listOf("counter.json"), dir.list()!!.sorted())
    }

    @Test
    fun `updates read and write as one step, so none is lost`() = runBlocking {
        val s = store()
        withContext(Dispatchers.Default) {
            repeat(200) { launch { s.update { it.copy(n = it.n + 1) } } }
        }
        assertEquals(200, s.current().n)
        assertEquals(200, store().current().n)
    }

    @Test
    fun `an update after a restore builds on the restored value`() = runBlocking {
        val s = store()
        s.replace(Counter(1, "old"))
        s.backup("counter.json").restore("""{"n":10,"label":"restored"}""".toByteArray())
        s.update { it.copy(n = it.n + 1) }
        assertEquals(Counter(11, "restored"), s.current())
        assertTrue(file.readText().contains("restored"))
    }
}
