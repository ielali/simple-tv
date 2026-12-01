package com.ielali.simpletv.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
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
     * the items' order. Should anything fail, the previous catalog stays whole.
     */
    @Transaction
    open suspend fun replace(catalog: Catalog) {
        val provider = catalog.providerId
        deleteItems(provider)
        deleteSources(provider)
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
        deleteInfo(provider)
    }

    /** One item with its address, for playback; read in one transaction so both halves are from one refresh. */
    @Transaction
    open suspend fun item(provider: String, type: CatalogType, id: String): CatalogItem? =
        row(provider, type, id)?.let { it.toItem(sourceAt(provider, type, it.position)) }

    /** When and from where [provider]'s catalog loaded, and its own guide link. */
    @Query("SELECT * FROM catalog_info WHERE provider = :provider")
    abstract suspend fun info(provider: String): CatalogInfoRow?

    @Query("SELECT provider FROM catalog_info")
    abstract suspend fun providers(): List<String>

    @Query("SELECT COUNT(*) FROM catalog_item WHERE provider = :provider AND type = :type")
    abstract suspend fun count(provider: String, type: CatalogType): Int

    /** Item counts by category; no group and an empty group are both "" ("No category"), as in CatalogQuery. */
    @Query("SELECT IFNULL(grp, '') AS grp, COUNT(*) AS count FROM catalog_item WHERE provider = :provider AND type = :type GROUP BY IFNULL(grp, '')")
    abstract suspend fun categories(provider: String, type: CatalogType): List<CategoryCount>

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

    @Query("SELECT * FROM item_source WHERE provider = :provider AND type = :type AND position = :position")
    protected abstract suspend fun sourceAt(provider: String, type: CatalogType, position: Int): ItemSourceRow?

    /** A series' episodes in season and episode order. */
    open suspend fun episodes(provider: String, series: String): List<Episode> = episodeRows(provider, series).map { it.toEpisode() }

    @Transaction
    open suspend fun putEpisodes(provider: String, series: String, episodes: List<Episode>) {
        deleteEpisodes(provider, series)
        insertEpisodes(episodes.map { CatalogRows.episode(provider, series, it) })
    }

    @Query("SELECT * FROM episode WHERE provider = :provider AND series = :series ORDER BY season, episode")
    protected abstract suspend fun episodeRows(provider: String, series: String): List<EpisodeRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun putInfo(row: CatalogInfoRow)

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

    @Query("DELETE FROM episode WHERE provider = :provider")
    protected abstract suspend fun deleteEpisodes(provider: String)

    @Query("DELETE FROM episode WHERE provider = :provider AND series = :series")
    protected abstract suspend fun deleteEpisodes(provider: String, series: String)
}
