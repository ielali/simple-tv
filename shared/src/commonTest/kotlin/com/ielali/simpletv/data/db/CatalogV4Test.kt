package com.ielali.simpletv.data.db

import com.ielali.simpletv.data.Catalog
import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogType
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Version 4 (M7b): provider numbers, and live categories that hold no channels. */
class CatalogV4Test {

    private val db = inMemoryTellyDatabase()
    private val dao = db.catalog()
    private val store = CatalogStore(dao)

    @AfterTest
    fun close() = db.close()

    private fun live(id: String, group: String?, num: Int? = null) =
        CatalogItem(id = id, name = "Ch $id", type = CatalogType.LIVE, group = group, url = "http://h/$id.ts", num = num)

    private fun cat(items: List<CatalogItem>, empty: List<String> = emptyList(), keep: Set<CatalogType> = emptySet(), order: List<String> = emptyList()) =
        Catalog("p1", 1, "Xtream API", items, emptyGroups = empty, keep = keep, groupOrder = order)

    @Test
    fun `a provider number reads back with its item and on the page's rows`() = runTest {
        dao.replace(cat(listOf(live("1", "News", 101), live("2", "News"))))
        assertEquals(101, store.item("p1", CatalogType.LIVE, "1")?.num)
        assertEquals(listOf(101, null), store.livePage("p1", "News", "", 0, 10).second.map { it.num })
    }

    @Test
    fun `live categories with no channels keep their place in the provider's list - with none in them`() = runTest {
        dao.replace(cat(listOf(live("1", "News"), live("2", "Sport")), empty = listOf("Kids", "Late"), order = listOf("Kids", "News", "Sport", "Late")))
        assertEquals(listOf("Kids" to 0, "News" to 1, "Sport" to 1, "Late" to 0), store.liveCategories("p1").map { it.grp to it.count })
        assertEquals(0, store.livePage("p1", "Kids", "", 0, 10).first)
    }

    @Test
    fun `an empty category between two others stays between them`() = runTest {
        dao.replace(cat(listOf(live("1", "News"), live("2", "Sport")), empty = listOf("Kids"), order = listOf("News", "Kids", "Sport")))
        assertEquals(listOf("News", "Kids", "Sport"), store.liveCategories("p1").map { it.grp })
    }

    @Test
    fun `an empty category that also has channels is listed once`() = runTest {
        dao.replace(cat(listOf(live("1", "News")), empty = listOf("News", "Kids"), order = listOf("News", "Kids")))
        assertEquals(listOf("News" to 1, "Kids" to 0), store.liveCategories("p1").map { it.grp to it.count })
    }

    @Test
    fun `a new catalog replaces the empty categories - and one that keeps its live kind keeps them`() = runTest {
        dao.replace(cat(listOf(live("1", "News")), empty = listOf("Kids"), order = listOf("News", "Kids")))
        dao.replace(cat(listOf(live("1", "News")), empty = listOf("Weather"), order = listOf("News", "Weather")))
        assertEquals(listOf("News", "Weather"), store.liveCategories("p1").map { it.grp })
        dao.replace(cat(emptyList(), keep = setOf(CatalogType.LIVE)))
        assertEquals(listOf("News", "Weather"), store.liveCategories("p1").map { it.grp })
        dao.deleteProvider("p1")
        assertEquals(emptyList<CategoryCount>(), store.liveCategories("p1"))
    }

    @Test
    fun `the page's category lists leave out empty categories`() = runTest {
        dao.replace(cat(listOf(live("1", "News")), empty = listOf("Kids")))
        assertEquals(listOf("News"), store.categoryCounts("p1", CatalogType.LIVE).map { it.grp })
    }
}
