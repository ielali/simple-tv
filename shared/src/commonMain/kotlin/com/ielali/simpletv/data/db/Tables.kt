package com.ielali.simpletv.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import com.ielali.simpletv.data.CatalogType

// The cache tables (ADR-038). Everything here can be downloaded again, so a new schema version
// rebuilds the database instead of migrating it.

/**
 * One item of a subscription's catalog, without its stream address (see [ItemSourceRow]), so the
 * page's queries cannot leak one. [position] is the provider's order, which unsorted lists keep.
 */
@Entity(
    tableName = "catalog_item",
    primaryKeys = ["provider", "type", "id"],
    indices = [Index("provider", "type", "position"), Index("provider", "type", "grp")],
)
data class CatalogItemRow(
    val provider: String,
    val type: CatalogType,
    val id: String,
    val position: Int,
    val name: String,
    /** [CatalogRows.searchKey]: what a search matches, worked out in Kotlin (SQL's case rules are ASCII-only). */
    val search: String,
    val grp: String?,
    val logo: String?,
    val year: String?,
    val minutes: Int?,
    val ext: String?,
    @ColumnInfo(name = "epg_id") val epgId: String?,
    val score: Double?,
    val added: Long?,
)

/** Where an item plays from. Only playback reads this table. */
@Entity(tableName = "item_source", primaryKeys = ["provider", "type", "id"])
data class ItemSourceRow(
    val provider: String,
    val type: CatalogType,
    val id: String,
    val url: String?,
    /** The request headers as a JSON object, or null when there are none. */
    val headers: String?,
)

/** An episode of a series, fetched when a series channel is made or played. */
@Entity(tableName = "episode", primaryKeys = ["provider", "series", "id"])
data class EpisodeRow(
    val provider: String,
    val series: String,
    val id: String,
    val season: Int,
    val episode: Int,
    val title: String,
    val ext: String?,
    val minutes: Int?,
)

/** A channel of a guide source; [key] is GuideChannel.key. */
@Entity(tableName = "guide_channel", primaryKeys = ["key"], indices = [Index("source")])
data class GuideChannelRow(
    val key: String,
    val id: String,
    val source: String,
    /** The channel's names as a JSON array. */
    val names: String,
    val icon: String?,
)

/** One programme of a guide channel. The key (channel, start) is also the now/next index. */
@Entity(tableName = "programme", primaryKeys = ["channel", "start"], indices = [Index("stop")])
data class ProgrammeRow(
    val channel: String,
    val start: Long,
    val stop: Long,
    val title: String,
    val desc: String?,
    val category: String?,
    val episode: String?,
)

/** A category of a catalog and how many items it holds; [grp] null is "No category". */
data class CategoryCount(val grp: String?, val count: Int)
