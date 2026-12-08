package com.ielali.simpletv.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.ielali.simpletv.data.CatalogType

// The cache tables (ADR-038). Everything here can be downloaded again, so a new schema version
// rebuilds the database instead of migrating it.

/** A subscription's catalog as a whole: when and from where it loaded, and an M3U's own guide link. */
@Entity(tableName = "catalog_info", primaryKeys = ["provider"])
data class CatalogInfoRow(
    val provider: String,
    @ColumnInfo(name = "loaded_at") val loadedAt: Long,
    val source: String,
    @ColumnInfo(name = "guide_url") val guideUrl: String?,
)

/**
 * One item of a subscription's catalog, without its stream address (see [ItemSourceRow]), so the
 * page's queries cannot leak one. [position] is the provider's order, which unsorted lists keep, and
 * the key: an M3U can list one id twice (one address under two names), and both stay, as in the JSON.
 * A lookup by id takes the first, as `firstOrNull` did.
 *
 * Search compares [search] anywhere in the text (`instr`), which no index can serve; it reads one
 * provider's items of one type. Plan Q4: measured on the Kogan, full-text search only if it is slow.
 */
@Entity(
    tableName = "catalog_item",
    primaryKeys = ["provider", "type", "position"],
    indices = [Index("provider", "type", "id"), Index("provider", "type", "grp"), Index("provider", "type", "sort_name")],
)
data class CatalogItemRow(
    val provider: String,
    val type: CatalogType,
    val position: Int,
    val id: String,
    val name: String,
    /** [CatalogRows.searchKey]: what a search matches, worked out in Kotlin (SQL's case rules are ASCII-only). */
    val search: String,
    /** The name lower-cased in Kotlin, for sorting by name (SQL's lower() is ASCII-only). */
    @ColumnInfo(name = "sort_name") val sortName: String,
    /** The name as Search compares it (SearchText.fold), so letters the key grid lacks still match. */
    @ColumnInfo(name = "match_name") val matchName: String,
    val grp: String?,
    val logo: String?,
    val year: String?,
    val minutes: Int?,
    val ext: String?,
    @ColumnInfo(name = "epg_id") val epgId: String?,
    val score: Double?,
    val added: Long?,
    /** Live channels: the provider's own number (F3: shown, never tuned). */
    val num: Int?,
)

/**
 * A live category the provider lists with no channels in it (Live TV's State-empty board), in the
 * provider's order by [position]. Categories with channels come from [CatalogItemRow.grp].
 */
@Entity(tableName = "empty_category", primaryKeys = ["provider", "type", "position"])
data class EmptyCategoryRow(
    val provider: String,
    val type: CatalogType,
    val position: Int,
    val name: String,
    /** The category with channels it follows in the provider's list; null when none comes before it. */
    val after: String?,
)

/** Where an item plays from, by the item's [CatalogItemRow.position]. Only playback reads this table. */
@Entity(tableName = "item_source", primaryKeys = ["provider", "type", "position"])
data class ItemSourceRow(
    val provider: String,
    val type: CatalogType,
    val position: Int,
    val url: String?,
    /** The request headers as a JSON object, or null when there are none. */
    val headers: String?,
)

/**
 * An episode of a series, fetched when a series channel is made or played. Kept in the provider's
 * order by [position], which is also the key: a provider can list one episode id twice.
 */
@Entity(tableName = "episode", primaryKeys = ["provider", "series", "position"])
data class EpisodeRow(
    val provider: String,
    val series: String,
    val position: Int,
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

/**
 * One programme of a guide channel. Guides can list two programmes with the same start; both stay,
 * and [seq] (the order they were written) breaks the tie as the list order does in NowNext.of.
 */
@Entity(tableName = "programme", indices = [Index("channel", "start"), Index("stop")])
data class ProgrammeRow(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val channel: String,
    val start: Long,
    val stop: Long,
    val title: String,
    val desc: String?,
    val category: String?,
    val episode: String?,
)

/**
 * A category of a catalog and how many items it holds; [grp] "" is "No category" (no group or an
 * empty one). [first] is the position of its first item: equal counts keep the catalog's order.
 */
data class CategoryCount(val grp: String, val count: Int, val first: Int)
