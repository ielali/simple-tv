package com.ielali.simpletv.data

/**
 * Editing My channels with the remote (M4, plan Q1 and Q2). The page edits the same list through
 * `LineupEdit`; these rules keep the TV's edits consistent with it.
 */
object MyChannelsEdit {

    /** The highest number the page accepts (ContentRoutes' 1–9999). */
    const val MAX_NUMBER = 9999

    /** The number an added channel gets: one after the highest, as the page does. A removal's gap is not refilled. */
    fun nextNumber(channels: List<Channel>): Int = next(channels.map { it.number })

    fun next(numbers: List<Int>): Int = (numbers.maxOrNull() ?: 0) + 1

    /** Whether one more channel still gets a number the page accepts. */
    fun canAdd(numbers: List<Int>): Boolean = next(numbers) <= MAX_NUMBER

    fun remove(channels: List<Channel>, id: String): List<Channel> = channels.filterNot { it.id == id }

    /**
     * Moves channel [id] to just after [after] (null: to the top) in number order, the numbers staying
     * in their slots: the channels between its old and new place shift by one slot, gaps stay where they
     * were. Only this one move is applied to the list as stored, so whatever the page changed meanwhile
     * is kept. Either id gone: nothing changes.
     */
    fun moveAfter(channels: List<Channel>, id: String, after: String?): List<Channel> {
        val order = channels.sortedBy { it.number }
        val moving = order.firstOrNull { it.id == id } ?: return channels
        val rest = order.filterNot { it.id == id }
        val at = if (after == null) 0 else rest.indexOfFirst { it.id == after }.takeIf { it >= 0 }?.plus(1) ?: return channels
        val moved = rest.toMutableList().apply { add(at, moving) }
        val slots = order.map { it.number }
        val numbers = moved.mapIndexed { i, c -> c.id to slots[i] }.toMap()
        return channels.map { c -> c.copy(number = numbers.getValue(c.id)) }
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
