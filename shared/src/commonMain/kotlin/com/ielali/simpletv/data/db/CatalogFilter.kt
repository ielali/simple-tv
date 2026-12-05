package com.ielali.simpletv.data.db

import androidx.room.Embedded
import androidx.room.RoomRawQuery
import com.ielali.simpletv.data.CatalogType

/**
 * Which items of one type a catalog query wants: one category ([group], "" for "No category"), any of
 * several categories ([groups]) or ids ([ids]) — an item in either matches when both are given — and
 * search [words] (CatalogQuery.words) that must all appear in the name or category. Null means no condition.
 * [without] leaves out whole categories (the ones the TV hides, F4), and [dated] keeps only items the
 * provider gave an added date.
 */
data class CatalogFilter(
    val type: CatalogType,
    val group: String? = null,
    val groups: Collection<String>? = null,
    val ids: Collection<String>? = null,
    val words: List<String> = emptyList(),
    val without: Collection<String>? = null,
    val dated: Boolean = false,
) {
    internal fun query(provider: String, select: String, tail: String): RoomRawQuery {
        val where = StringBuilder(" WHERE catalog_item.provider = ? AND catalog_item.type = ?")
        val args = mutableListOf(provider, type.name)
        if (group != null) { where.append(" AND IFNULL(grp, '') = ?"); args += group }
        val anyOf = buildList {
            if (groups != null) { add("IFNULL(grp, '') IN (${marks(groups.size)})"); args += groups }
            if (ids != null) { add("catalog_item.id IN (${marks(ids.size)})"); args += ids }
        }
        if (anyOf.isNotEmpty()) where.append(anyOf.joinToString(" OR ", " AND (", ")"))
        if (!without.isNullOrEmpty()) { where.append(" AND IFNULL(grp, '') NOT IN (${marks(without.size)})"); args += without }
        if (dated) where.append(" AND added IS NOT NULL")
        for (w in words) {
            // A word holding the key's separator could match across the name and the category; in
            // CatalogQuery it matches neither.
            if (CatalogRows.SEPARATOR in w) where.append(" AND 0")
            else { where.append(" AND instr(search, ?) > 0"); args += CatalogRows.searchWord(w) }
        }
        return RoomRawQuery("$select$where $tail") { st -> args.forEachIndexed { i, a -> st.bindText(i + 1, a) } }
    }

    // An empty list matches nothing; "IN ()" is not SQL, so it compares with NULL instead.
    private fun marks(n: Int) = if (n == 0) "NULL" else List(n) { "?" }.joinToString(",")
}

/**
 * Orders SQL can sort in exactly as CatalogSort does: ties go by name, then by the provider's order
 * (CatalogSort's sort is stable). Names compare as SQLite compares text, by code point, which is
 * Kotlin's order for every name without characters beyond U+FFFF.
 */
enum class CatalogOrder(internal val sql: String) {
    PROVIDER("position"),
    NAME("sort_name, position"),
    /** Latest added first, unknown last. */
    ADDED("added IS NULL, added DESC, sort_name, position"),
}

/** An item and its address, read together. */
data class ItemWithSourceRow(
    @Embedded val item: CatalogItemRow,
    @androidx.room.ColumnInfo(name = "src_url") val srcUrl: String?,
    @androidx.room.ColumnInfo(name = "src_headers") val srcHeaders: String?,
)
