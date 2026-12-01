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
    fun `writes leave no temporary file behind`() = runBlocking {
        val s = store()
        s.replace(Counter(1))
        s.update { it.copy(n = 2) }
        assertEquals(listOf("counter.json"), dir.list()!!.sorted())
        assertEquals(Counter(2), store().current())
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
}
