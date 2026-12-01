package com.ielali.simpletv.data

import android.content.ContextWrapper
import androidx.room.Room
import com.ielali.simpletv.data.db.TellyDatabase
import com.ielali.simpletv.data.db.configured
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CatalogMoveTest {
    @get:Rule val tmp = TemporaryFolder()

    private val db = Room.inMemoryDatabaseBuilder(ContextWrapper(null), TellyDatabase::class.java).configured().build()
    private val dao = db.catalog()
    private val json = Json

    @After fun close() = db.close()

    private fun film(id: String, name: String) = CatalogItem(id, name, CatalogType.FILM, group = "Action", url = "http://h/$id.mp4")

    private fun write(dir: File, name: String, text: String) = File(dir, name).apply { writeText(text) }

    @Test
    fun `json catalogs and episodes move into the database and their files go`() = runTest {
        val dir = tmp.newFolder("catalog")
        val catalog = Catalog("p-1", 5, "xtream", listOf(film("1", "A"), film("2", "B"), CatalogItem("77", "Show", CatalogType.SERIES)), guideUrl = "http://h/epg")
        write(dir, "catalog_p-1.json", json.encodeToString(Catalog.serializer(), catalog))
        write(dir, "episodes_p-1_77.json", json.encodeToString(ListSerializer(Episode.serializer()), listOf(Episode("e1", 1, 1, "Pilot"))))
        write(dir, "status.json", "{}")

        CatalogMove(dir, dao).run(setOf("p-1"))

        assertEquals(film("2", "B"), dao.item("p-1", CatalogType.FILM, "2"))
        assertEquals("http://h/epg", dao.info("p-1")?.guideUrl)
        assertEquals(listOf("e1"), dao.episodes("p-1", "77").map { it.id })
        assertEquals(listOf("status.json"), dir.list()!!.toList())
    }

    @Test
    fun `a file that will not read is deleted and that catalog is left to download`() = runTest {
        val dir = tmp.newFolder("catalog")
        write(dir, "catalog_p1.json", "{ not json")
        write(dir, "episodes_p1_1.json", "[")
        write(dir, "catalog_p1.json.tmp", "half")

        CatalogMove(dir, dao).run(setOf("p1"))

        assertNull(dao.info("p1"))
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `catalogs of subscriptions that are gone are dropped`() = runTest {
        val dir = tmp.newFolder("catalog")
        dao.replace(Catalog("kept", 1, "m3u", listOf(film("1", "A"))))
        dao.replace(Catalog("gone", 1, "m3u", listOf(film("1", "A"))))
        write(dir, "catalog_old.json", json.encodeToString(Catalog.serializer(), Catalog("old", 1, "m3u", listOf(film("1", "A")))))

        CatalogMove(dir, dao).run(setOf("kept"))

        assertEquals(listOf("kept"), dao.providers())
        assertFalse(File(dir, "catalog_old.json").exists())
    }

    @Test
    fun `a second start finds nothing to move and keeps the database`() = runTest {
        val dir = tmp.newFolder("catalog")
        write(dir, "catalog_p1.json", json.encodeToString(Catalog.serializer(), Catalog("p1", 1, "m3u", listOf(film("1", "A")))))
        CatalogMove(dir, dao).run(setOf("p1"))
        CatalogMove(dir, dao).run(setOf("p1"))
        assertEquals("A", dao.item("p1", CatalogType.FILM, "1")?.name)
    }

    private fun episodes(vararg ids: String) = json.encodeToString(ListSerializer(Episode.serializer()), ids.mapIndexed { i, id -> Episode(id, 1, i + 1) })

    @Test
    fun `episode files are matched to the series ids the TV knows, odd characters included`() = runTest {
        val dir = tmp.newFolder("catalog")
        val catalog = Catalog("p1", 1, "xtream", listOf(CatalogItem("a.b", "Show", CatalogType.SERIES)))
        write(dir, "catalog_p1.json", json.encodeToString(Catalog.serializer(), catalog))
        write(dir, "episodes_p1_a_b.json", episodes("e1"))
        // A series channel in My channels whose series is not in a catalog file.
        write(dir, "episodes_p1_show_42.json", episodes("e2", "e2"))
        write(dir, "episodes_p1_unknown.json", episodes("e3"))

        CatalogMove(dir, dao).run(setOf("p1"), lineupSeries = mapOf("p1" to setOf("show:42")))

        assertEquals(listOf("e1"), dao.episodes("p1", "a.b").map { it.id })
        assertEquals(listOf("e2", "e2"), dao.episodes("p1", "show:42").map { it.id })
        assertEquals(emptyList<String>(), dao.episodes("p1", "unknown").map { it.id })
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `with a restore unfinished nothing is swept`() = runTest {
        val dir = tmp.newFolder("catalog")
        dao.replace(Catalog("old", 1, "m3u", listOf(film("1", "A"))))
        CatalogMove(dir, dao).run(setOf("new"), sweep = false)
        assertEquals(listOf("old"), dao.providers())
    }

    @Test
    fun `episodes of a subscription that is gone are swept even without its catalog`() = runTest {
        val dir = tmp.newFolder("catalog")
        dao.putEpisodes("gone", "s1", listOf(Episode("e1", 1, 1)))
        CatalogMove(dir, dao).run(setOf("kept"))
        assertEquals(emptyList<String>(), dao.providers())
        assertEquals(0, dao.episodes("gone", "s1").size)
    }
}
