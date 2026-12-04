package com.ielali.simpletv.data

import kotlin.test.Test
import kotlin.test.assertEquals

class MyChannelsEditTest {

    private fun ch(id: String, number: Int) = Channel(id = id, number = number, name = id, url = "http://x/$id")

    private fun numbers(list: List<Channel>) = list.sortedBy { it.number }.map { it.id to it.number }

    @Test
    fun nextNumberIsOneAfterTheHighestAndGapsAreNotRefilled() {
        assertEquals(1, MyChannelsEdit.nextNumber(emptyList()))
        assertEquals(10, MyChannelsEdit.nextNumber(listOf(ch("a", 1), ch("b", 9), ch("c", 4))))
    }

    @Test
    fun removeDropsOnlyThatChannelAndLeavesItsNumberFree() {
        val list = listOf(ch("a", 1), ch("b", 2), ch("c", 3))
        assertEquals(listOf("a" to 1, "c" to 3), numbers(MyChannelsEdit.remove(list, "b")))
        assertEquals(list, MyChannelsEdit.remove(list, "gone"))
    }

    @Test
    fun reorderKeepsTheNumbersInTheirSlots() {
        // Numbers 1, 2, 5 (a gap at 3 and 4): c moves to the top and takes 1, the others shift down.
        val list = listOf(ch("a", 1), ch("b", 2), ch("c", 5))
        assertEquals(listOf("c" to 1, "a" to 2, "b" to 5), numbers(MyChannelsEdit.reorder(list, listOf("c", "a", "b"))))
    }

    @Test
    fun reorderOfAListThatChangedMeanwhileTouchesOnlyTheChannelsStillThere() {
        // The page removed b and added d while the TV was moving: c and a swap their slots, d stays put.
        val now = listOf(ch("a", 1), ch("c", 3), ch("d", 4))
        assertEquals(listOf("c" to 1, "a" to 3, "d" to 4), numbers(MyChannelsEdit.reorder(now, listOf("c", "b", "a"))))
    }

    @Test
    fun moveSlidesOneChannelToAnotherPlace() {
        val ids = listOf("a", "b", "c", "d")
        assertEquals(listOf("b", "c", "a", "d"), MyChannelsEdit.move(ids, from = 0, to = 2))
        assertEquals(listOf("d", "a", "b", "c"), MyChannelsEdit.move(ids, from = 3, to = 0))
        assertEquals(ids, MyChannelsEdit.move(ids, from = 1, to = 1))
        assertEquals(listOf("a", "b", "d", "c"), MyChannelsEdit.move(ids, from = 2, to = 9))
    }
}
