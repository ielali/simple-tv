package com.ielali.simpletv.data.db

import androidx.room.RoomRawQuery
import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogType

/** Categories of one subscription's catalog that a search leaves out (F4): "" is "No category". */
data class HiddenGroups(val provider: String, val type: CatalogType, val groups: Collection<String>)

/**
 * Full mode's Search (M4, plan Q8): items of every subscription in [providers] and of [types] whose
 * names hold every one of [words] (CatalogQuery.words, each SearchText.fold-ed). Names only, never category
 * names, which would flood the results. Items of [hidden] categories are left out.
 *
 * Results come by name, the names that start with the first word first; ties go by subscription,
 * type and the provider's order, so a page always follows the one before it.
 */
data class SearchFilter(
    val words: List<String>,
    val providers: Collection<String>,
    val types: Collection<CatalogType> = CatalogType.entries,
    val hidden: List<HiddenGroups> = emptyList(),
) {
    internal fun query(select: String, tail: String, ordered: Boolean): RoomRawQuery {
        val args = mutableListOf<String>()
        val where = StringBuilder(" WHERE provider IN (${marks(providers.size)}) AND type IN (${marks(types.size)})")
        args += providers
        args += types.map { it.name }
        // match_name is the name folded in Kotlin, as the words are (SQL's lower() is ASCII-only).
        for (w in words) { where.append(" AND instr(match_name, ?) > 0"); args += w }
        for (h in hidden) {
            if (h.groups.isEmpty()) continue
            where.append(" AND NOT (provider = ? AND type = ? AND IFNULL(grp, '') IN (${marks(h.groups.size)}))")
            args += h.provider; args += h.type.name; args += h.groups
        }
        val order = if (ordered) {
            args += words.firstOrNull().orEmpty()
            " ORDER BY instr(match_name, ?) = 1 DESC, sort_name, provider, type, position"
        } else ""
        return RoomRawQuery("$select$where$order $tail") { st -> args.forEachIndexed { i, a -> st.bindText(i + 1, a) } }
    }

    private fun marks(n: Int) = if (n == 0) "NULL" else List(n) { "?" }.joinToString(",")
}

/** How many items of [type] a search found. */
data class TypeCount(val type: CatalogType, val count: Int)

/** A search's result: the item (without its address) and the subscription it is from. */
data class Found(val provider: String, val item: CatalogItem)
