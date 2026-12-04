package com.ielali.simpletv.data.db

import com.ielali.simpletv.data.Catalog
import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogQuery
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.SearchText
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Search across subscriptions (M4) answers as the rule below does over the catalogs in memory. */
class CatalogSearchTest {

    private val db = inMemoryTellyDatabase()
    private val store = CatalogStore(db.catalog())

    @AfterTest
    fun close() = db.close()

    private val names = listOf(
        "Lantern Hill", "The Lantern Road", "Lane Seven", "Lanka Travel", "Landmark Docs", "PLANET Earth", "Atlantic",
        "AR | Lana TV", "lan", "Moonlight", "طريق الفانوس", "طرق الصحراء", "طيور البحر", "Élan Vital", "ÉLAN", "Sport 1", "Sport 2 HD", "آية", "قناة الأطفال", "مُحَمَّد",
    )
    private val groups = listOf("News", "Adults only", null, "", "Docs", "Sport")

    private fun catalog(provider: String, salt: Int) = Catalog(
        provider, 1, "xtream",
        CatalogType.entries.flatMap { type ->
            names.mapIndexed { i, name ->
                CatalogItem(id = "${type.name[0]}$i", name = name, type = type, group = groups[(i + salt) % groups.size], url = "http://h/$provider/$i")
            }
        },
    )

    private val catalogs = listOf(catalog("p1", 0), catalog("p2", 3), catalog("gone", 1))

    /** The rule: names (not categories) holding every word, hidden categories left out, by name with prefixes first. */
    private fun expected(q: String, providers: List<String>, types: Collection<CatalogType>, hidden: List<HiddenGroups>): List<Found> {
        val words = CatalogQuery.words(q).map(SearchText::fold)
        val first = words.first()
        return catalogs.filter { it.providerId in providers }.flatMap { c ->
            c.items.mapIndexed { pos, item -> Triple(c.providerId, pos, item) }
        }.filter { (p, _, item) ->
            item.type in types && words.all { it in SearchText.fold(item.name) } &&
                hidden.none { it.provider == p && it.type == item.type && item.group.orEmpty() in it.groups }
        }.sortedWith(
            compareBy<Triple<String, Int, CatalogItem>> { !SearchText.fold(it.third.name).startsWith(first) }
                .thenBy { it.third.name.lowercase() }.thenBy { it.first }.thenBy { it.third.type.name }.thenBy { it.second },
        ).map { Found(it.first, it.third.copy(url = null)) }
    }

    private suspend fun load() = catalogs.forEach { db.catalog().replace(it) }

    @Test
    fun `search matches the rule for every query - type set and page`() = runTest {
        load()
        val providers = listOf("p1", "p2")
        val hidden = listOf(HiddenGroups("p1", CatalogType.LIVE, setOf("Adults only")), HiddenGroups("p2", CatalogType.FILM, setOf("", "Adults only")))
        for (q in listOf("lan", "LAN", "la", "lantern road", "road lantern", "طر", "élan", "elan", "ايه", "اطفال", "قناه", "محمد", "sport 2", "news", "zz", "an ")) {
            for (types in listOf(CatalogType.entries, listOf(CatalogType.LIVE), listOf(CatalogType.FILM, CatalogType.SERIES))) {
                for (h in listOf(emptyList(), hidden)) {
                    val all = expected(q, providers, types, h)
                    for ((offset, limit) in listOf(0 to 50, 0 to 3, 3 to 3, 40 to 10, 500 to 5)) {
                        val (total, page) = store.search(q, providers, types, h, offset, limit)
                        assertEquals(all.size, total, "$q $types $h")
                        assertEquals(all.drop(offset).take(limit), page, "$q $types $h $offset")
                    }
                }
            }
        }
    }

    @Test
    fun `counts by type agree with the pages`() = runTest {
        load()
        val hidden = listOf(HiddenGroups("p1", CatalogType.LIVE, setOf("Adults only", "")))
        val counts = store.searchCounts("lan", listOf("p1", "p2"), hidden)
        for (type in CatalogType.entries) {
            assertEquals(expected("lan", listOf("p1", "p2"), listOf(type), hidden).size, counts[type] ?: 0, "$type")
        }
    }

    @Test
    fun `category names never match and nothing carries an address`() = runTest {
        load()
        assertEquals(0, store.search("news", listOf("p1", "p2"), CatalogType.entries, emptyList(), 0, 50).first)
        assertEquals(0, store.search("docs", listOf("p1"), CatalogType.entries, emptyList(), 0, 50).first - 3)
        val (_, page) = store.search("a", listOf("p1"), CatalogType.entries, emptyList(), 0, 200)
        assertTrue(page.isNotEmpty())
        assertTrue(page.all { it.item.url == null })
    }

    @Test
    fun `only the subscriptions asked for - and no words finds nothing`() = runTest {
        load()
        val (_, page) = store.search("lan", listOf("p2"), CatalogType.entries, emptyList(), 0, 200)
        assertTrue(page.all { it.provider == "p2" })
        assertEquals(0, store.search("lan", emptyList(), CatalogType.entries, emptyList(), 0, 50).first)
        assertEquals(0, store.search("   ", listOf("p1"), CatalogType.entries, emptyList(), 0, 50).first)
        assertEquals(emptyMap(), store.searchCounts(" ", listOf("p1"), emptyList()))
    }
}
