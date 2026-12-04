package com.ielali.simpletv.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MyChannelsEditTest {

    private fun ch(id: String, number: Int) = Channel(id = id, number = number, name = id, url = "http://x/$id")

    private fun numbers(list: List<Channel>) = list.sortedBy { it.number }.map { it.id to it.number }

    @Test
    fun nextNumberIsOneAfterTheHighestAndGapsAreNotRefilled() {
        assertEquals(1, MyChannelsEdit.nextNumber(emptyList()))
        assertEquals(10, MyChannelsEdit.nextNumber(listOf(ch("a", 1), ch("b", 9), ch("c", 4))))
    }

    @Test
    fun nothingIsAddedPastTheHighestNumberThePageAccepts() {
        assertEquals(9999, MyChannelsEdit.next(listOf(1, 9998)))
        assertEquals(10000, MyChannelsEdit.next(listOf(9999)))
        assertTrue(MyChannelsEdit.canAdd(listOf(1, 9998)))
        assertFalse(MyChannelsEdit.canAdd(listOf(9999)))
        assertTrue(MyChannelsEdit.canAdd(emptyList()))
    }

    @Test
    fun theImportUsesTheSameNextNumber() {
        // The page's add and the TV's add both number through ProviderImport.merge.
        val provider = Provider(id = "p", name = "P", url = "http://p", kind = ProviderKind.M3U)
        val merged = ProviderImport.merge(listOf(ch("a", 4), ch("b", 9)), listOf(ch("new", 0).copy(sourceId = "s1")), provider)
        assertEquals(listOf(MyChannelsEdit.next(listOf(4, 9))), merged.numbers)
    }

    @Test
    fun aYouTubeLinkInAPlaylistIsAddedAsAYouTubeChannel() {
        val items = listOf(
            CatalogItem(id = "1", type = CatalogType.LIVE, name = "Clip", url = "https://youtu.be/abcdefghijk"),
            CatalogItem(id = "2", type = CatalogType.LIVE, name = "Stream", url = "http://p/live/2.ts"),
        )
        assertEquals(listOf(SourceType.YOUTUBE, SourceType.STREAM), ProviderImport.fromCatalog(items).map { it.type })
    }

    @Test
    fun removeDropsOnlyThatChannelAndLeavesItsNumberFree() {
        val list = listOf(ch("a", 1), ch("b", 2), ch("c", 3))
        assertEquals(listOf("a" to 1, "c" to 3), numbers(MyChannelsEdit.remove(list, "b")))
        assertEquals(list, MyChannelsEdit.remove(list, "gone"))
    }

    @Test
    fun moveAfterPutsOneChannelBehindAnotherAndTheNumbersStayInTheirSlots() {
        val list = listOf(ch("a", 1), ch("b", 2), ch("c", 5), ch("d", 6))
        assertEquals(listOf("b" to 1, "a" to 2, "c" to 5, "d" to 6), numbers(MyChannelsEdit.moveAfter(list, "a", after = "b")))
        assertEquals(listOf("d" to 1, "a" to 2, "b" to 5, "c" to 6), numbers(MyChannelsEdit.moveAfter(list, "d", after = null)))
    }

    @Test
    fun moveAfterKeepsWhatThePageChangedMeanwhile() {
        // The TV moved a below b while the page swapped c and d: both changes are kept.
        val stored = listOf(ch("a", 1), ch("b", 2), ch("d", 3), ch("c", 4))
        assertEquals(listOf("b" to 1, "a" to 2, "d" to 3, "c" to 4), numbers(MyChannelsEdit.moveAfter(stored, "a", after = "b")))
    }

    @Test
    fun moveAfterAChannelThatIsGoneChangesNothing() {
        val list = listOf(ch("a", 1), ch("b", 2))
        assertEquals(list, MyChannelsEdit.moveAfter(list, "a", after = "gone"))
        assertEquals(list, MyChannelsEdit.moveAfter(list, "gone", after = "a"))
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
