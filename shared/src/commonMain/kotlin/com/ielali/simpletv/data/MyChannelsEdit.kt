package com.ielali.simpletv.data

/**
 * Editing My channels with the remote (M4, plan Q1 and Q2). The page edits the same list through
 * `LineupEdit`; these rules keep the TV's edits consistent with it.
 */
object MyChannelsEdit {

    /** The number an added channel gets: one after the highest, as the page does. A removal's gap is not refilled. */
    fun nextNumber(channels: List<Channel>): Int = (channels.maxOfOrNull { it.number } ?: 0) + 1

    fun remove(channels: List<Channel>, id: String): List<Channel> = channels.filterNot { it.id == id }

    /**
     * Puts the channels in the order of [ids] while the numbers stay in their slots: the first id takes
     * the lowest number among them, and so on, so gaps stay where they were. Ids no longer in the list
     * are skipped and channels not named keep their numbers (the page may have changed the list meanwhile).
     */
    fun reorder(channels: List<Channel>, ids: List<String>): List<Channel> {
        val byId = channels.associateBy { it.id }
        val moving = ids.distinct().mapNotNull { byId[it] }
        val slots = moving.map { it.number }.sorted()
        val renumbered = moving.mapIndexed { i, c -> c.id to slots[i] }.toMap()
        return channels.map { c -> renumbered[c.id]?.let { c.copy(number = it) } ?: c }
    }

    /** [items] with the one at [from] taken out and put back at [to] (clamped to the list). */
    fun <T> move(items: List<T>, from: Int, to: Int): List<T> {
        if (from !in items.indices) return items
        val list = items.toMutableList()
        val item = list.removeAt(from)
        list.add(to.coerceIn(0, list.size), item)
        return list
    }
}
