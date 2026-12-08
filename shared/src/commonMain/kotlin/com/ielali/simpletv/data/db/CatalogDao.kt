package com.ielali.simpletv.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.RoomRawQuery
import androidx.room.Transaction
import com.ielali.simpletv.data.Catalog
import com.ielali.simpletv.data.CatalogItem
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.Episode

/** Subscriptions' catalogs and series episodes. */
@Dao
abstract class CatalogDao {

    /**
     * Puts [catalog] in place of everything its provider's catalog held, in one transaction, keeping
     * the items' order. Should anything fail, the previous catalog stays whole. The kinds in
     * [Catalog.keep] were not loaded this time (their categories could not be read): their rows stay
     * as they were, with their names and order (M5 slice 6, F4).
     */
    @Transaction
    open suspend fun replace(catalog: Catalog) {
        val provider = catalog.providerId
        if (CatalogType.LIVE !in catalog.keep) {
            deleteEmptyCategories(provider)
            // A name that has live channels after all is a category like the others.
            val used = catalog.items.mapNotNullTo(HashSet()) { item -> item.group.takeIf { item.type == CatalogType.LIVE } }
            insertEmptyCategories(CatalogRows.emptyCategories(provider, catalog.emptyGroups.filter { it !in used }, catalog.groupOrder))
        }
        if (catalog.keep.isEmpty()) {
            deleteItems(provider)
            deleteSources(provider)
        } else {
            for (type in CatalogType.entries) if (type !in catalog.keep) {
                deleteItemsOf(provider, type)
                deleteSourcesOf(provider, type)
            }
        }
        putInfo(CatalogInfoRow(provider, catalog.loadedAt, catalog.source, catalog.guideUrl))
        insertItems(catalog.items.mapIndexed { i, item -> CatalogRows.row(provider, i, item) })
        insertSources(catalog.items.mapIndexed { i, item -> CatalogRows.source(provider, i, item) })
    }

    /** Removes everything kept for [provider]: its catalog, addresses and episodes. */
    @Transaction
    open suspend fun deleteProvider(provider: String) {
        deleteItems(provider)
        deleteSources(provider)
        deleteEpisodes(provider)
        deleteEmptyCategories(provider)
        deleteInfo(provider)
    }

    /** One item with its address, for playback; read in one transaction so both halves are from one refresh. */
    @Transaction
    open suspend fun item(provider: String, type: CatalogType, id: String): CatalogItem? =
        row(provider, type, id)?.let { it.toItem(sourceAt(provider, type, it.position)) }

    /** When and from where [provider]'s catalog loaded, and its own guide link. */
    @Query("SELECT * FROM catalog_info WHERE provider = :provider")
    abstract suspend fun info(provider: String): CatalogInfoRow?

    /** Every provider with anything cached: a catalog, or episodes fetched before its catalog loaded. */
    @Query("SELECT provider FROM catalog_info UNION SELECT provider FROM episode")
    abstract suspend fun providers(): List<String>

    @Query("SELECT COUNT(*) FROM catalog_item WHERE provider = :provider AND type = :type")
    abstract suspend fun count(provider: String, type: CatalogType): Int

    /** Item counts by category, in the order each first appears; no group and an empty group are both "" ("No category"). */
    @Query(
        """SELECT IFNULL(grp, '') AS grp, COUNT(*) AS count, MIN(position) AS `first` FROM catalog_item
           WHERE provider = :provider AND type = :type GROUP BY IFNULL(grp, '') ORDER BY `first`""",
    )
    abstract suspend fun categories(provider: String, type: CatalogType): List<CategoryCount>

    /** Categories of [type] the provider lists with nothing in them, in its order. */
    @Query("SELECT * FROM empty_category WHERE provider = :provider AND type = :type ORDER BY position")
    abstract suspend fun emptyCategories(provider: String, type: CatalogType): List<EmptyCategoryRow>

    /**
     * Items in the provider's order. [group] null is every category and "" is "No category";
     * [word] is a [CatalogRows.searchWord], or "" for all. Rows carry no address.
     */
    @Query(
        """SELECT * FROM catalog_item WHERE provider = :provider AND type = :type
           AND (:group IS NULL OR grp = :group OR (:group = '' AND grp IS NULL))
           AND instr(search, :word) > 0
           ORDER BY position LIMIT :limit OFFSET :offset""",
    )
    abstract suspend fun page(provider: String, type: CatalogType, group: String?, word: String, offset: Int, limit: Int): List<CatalogItemRow>

    /** The first item with [id], as `firstOrNull` found it in the list. */
    @Query("SELECT * FROM catalog_item WHERE provider = :provider AND type = :type AND id = :id ORDER BY position LIMIT 1")
    abstract suspend fun row(provider: String, type: CatalogType, id: String): CatalogItemRow?

    /**
     * Every listing of [id], in the provider's order: one title can be listed in several categories.
     * Rows carry no address.
     */
    @Query("SELECT * FROM catalog_item WHERE provider = :provider AND type = :type AND id = :id ORDER BY position")
    abstract suspend fun rows(provider: String, type: CatalogType, id: String): List<CatalogItemRow>

    /** Every listing of each of [ids] (a few dozen at most), in the provider's order. Rows carry no address. */
    @Query("SELECT * FROM catalog_item WHERE provider = :provider AND type = :type AND id IN (:ids) ORDER BY position")
    abstract suspend fun rowsOf(provider: String, type: CatalogType, ids: List<String>): List<CatalogItemRow>

    /**
     * Every listing of [id] with its address, for playback; read in one transaction, so each address is
     * its own listing's and not that of whatever a refresh has put at its position since.
     */
    @Transaction
    open suspend fun playable(provider: String, type: CatalogType, id: String): List<CatalogItem> =
        rows(provider, type, id).map { it.toItem(sourceAt(provider, type, it.position)) }

    /**
     * The headers the first listing of [id] is asked for with, as stored, and nothing else of its
     * source: the provider's details call goes out under the same name, and has no use for the address.
     */
    @Query(
        "SELECT s.headers FROM catalog_item i JOIN item_source s ON s.provider = i.provider AND s.type = i.type AND s.position = i.position " +
            "WHERE i.provider = :provider AND i.type = :type AND i.id = :id ORDER BY i.position LIMIT 1",
    )
    abstract suspend fun headersOf(provider: String, type: CatalogType, id: String): String?

    @Query("SELECT * FROM item_source WHERE provider = :provider AND type = :type AND position = :position")
    protected abstract suspend fun sourceAt(provider: String, type: CatalogType, position: Int): ItemSourceRow?

    /** Items of [provider] that pass [filter], in the provider's order, from [offset] (at most [limit], -1 for all). */
    open suspend fun find(
        provider: String,
        filter: CatalogFilter,
        offset: Int = 0,
        limit: Int = -1,
        order: CatalogOrder = CatalogOrder.PROVIDER,
    ): List<CatalogItem> =
        rawRows(filter.query(provider, "SELECT * FROM catalog_item", "ORDER BY ${order.sql} LIMIT $limit OFFSET $offset")).map { it.toItem(null) }

    /**
     * One page and the total it comes from, read in one transaction so a refresh between the two
     * cannot make them disagree. [offset] is kept within the total, as CatalogQuery does.
     */
    @Transaction
    open suspend fun page(provider: String, filter: CatalogFilter, offset: Int, limit: Int, order: CatalogOrder): Pair<Int, Pair<Int, List<CatalogItem>>> {
        val total = count(provider, filter)
        val from = offset.coerceIn(0, total)
        return total to (from to find(provider, filter, from, limit, order))
    }

    /** As [find], with each item's address, for playback and for adding channels. */
    @Transaction
    open suspend fun findPlayable(provider: String, filter: CatalogFilter): List<CatalogItem> =
        rawWithSources(
            filter.query(
                provider,
                "SELECT catalog_item.*, item_source.url AS src_url, item_source.headers AS src_headers FROM catalog_item " +
                    "LEFT JOIN item_source USING (provider, type, position)",
                "ORDER BY position",
            ),
        ).map { it.item.toItem(ItemSourceRow(it.item.provider, it.item.type, it.item.position, it.srcUrl, it.srcHeaders)) }

    /** How many items of [provider] pass [filter]. */
    open suspend fun count(provider: String, filter: CatalogFilter): Int =
        rawCount(filter.query(provider, "SELECT COUNT(*) FROM catalog_item", ""))

    /** The ids of [provider]'s series. */
    @Query("SELECT id FROM catalog_item WHERE provider = :provider AND type = 'SERIES'")
    abstract suspend fun seriesIds(provider: String): List<String>

    /** The ids of [provider]'s live channels. */
    @Query("SELECT id FROM catalog_item WHERE provider = :provider AND type = 'LIVE'")
    abstract suspend fun liveIds(provider: String): List<String>

    /**
     * One page of a search across subscriptions (SearchFilter) and the total it comes from, read in
     * one transaction. [offset] is kept within the total. Rows carry no address.
     */
    @Transaction
    open suspend fun search(filter: SearchFilter, offset: Int, limit: Int): Pair<Int, List<CatalogItemRow>> {
        val total = rawCount(filter.query("SELECT COUNT(*) FROM catalog_item", "", ordered = false))
        val from = offset.coerceIn(0, total)
        return total to rawRows(filter.query("SELECT * FROM catalog_item", "LIMIT $limit OFFSET $from", ordered = true))
    }

    /** How many items of each type a search finds; types with none are left out. */
    open suspend fun searchCounts(filter: SearchFilter): List<TypeCount> =
        rawTypeCounts(filter.query("SELECT type, COUNT(*) AS count FROM catalog_item", "GROUP BY type", ordered = false))

    @RawQuery
    protected abstract suspend fun rawTypeCounts(query: RoomRawQuery): List<TypeCount>

    @RawQuery
    protected abstract suspend fun rawRows(query: RoomRawQuery): List<CatalogItemRow>

    @RawQuery
    protected abstract suspend fun rawWithSources(query: RoomRawQuery): List<ItemWithSourceRow>

    @RawQuery
    protected abstract suspend fun rawCount(query: RoomRawQuery): Int

    /** A series' episodes in the order they were stored (the provider's season and episode order). */
    open suspend fun episodes(provider: String, series: String): List<Episode> = episodeRows(provider, series).map { it.toEpisode() }

    @Transaction
    open suspend fun putEpisodes(provider: String, series: String, episodes: List<Episode>) {
        deleteEpisodes(provider, series)
        insertEpisodes(episodes.mapIndexed { i, e -> CatalogRows.episode(provider, series, i, e) })
    }

    @Query("SELECT * FROM episode WHERE provider = :provider AND series = :series ORDER BY position")
    protected abstract suspend fun episodeRows(provider: String, series: String): List<EpisodeRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun putInfo(row: CatalogInfoRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertEmptyCategories(rows: List<EmptyCategoryRow>)

    @Query("DELETE FROM empty_category WHERE provider = :provider")
    protected abstract suspend fun deleteEmptyCategories(provider: String)

    @Query("DELETE FROM catalog_info WHERE provider = :provider")
    protected abstract suspend fun deleteInfo(provider: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertItems(rows: List<CatalogItemRow>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertSources(rows: List<ItemSourceRow>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertEpisodes(rows: List<EpisodeRow>)

    @Query("DELETE FROM catalog_item WHERE provider = :provider")
    protected abstract suspend fun deleteItems(provider: String)

    @Query("DELETE FROM item_source WHERE provider = :provider")
    protected abstract suspend fun deleteSources(provider: String)

    @Query("DELETE FROM catalog_item WHERE provider = :provider AND type = :type")
    protected abstract suspend fun deleteItemsOf(provider: String, type: CatalogType)

    @Query("DELETE FROM item_source WHERE provider = :provider AND type = :type")
    protected abstract suspend fun deleteSourcesOf(provider: String, type: CatalogType)

    @Query("DELETE FROM episode WHERE provider = :provider")
    protected abstract suspend fun deleteEpisodes(provider: String)

    @Query("DELETE FROM episode WHERE provider = :provider AND series = :series")
    protected abstract suspend fun deleteEpisodes(provider: String, series: String)
}
