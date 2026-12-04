package com.ielali.simpletv.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CategoryVisibilityTest {

    @Test
    fun adultNamesAreRecognisedInEnglishAndArabic() {
        listOf(
            "Adults only", "18+ Late night", "After dark 18+", "XXX", "UK | ADULT", "For adults", "+18 Movies", "18 + Club",
            "Erotic", "porn", "AR | للكبار فقط", "قنوات للكبار", "كبار فقط", "١٨+ ليلي", "Late +١٨",
        ).forEach { assertTrue(AdultNames.isAdult(it), it) }
    }

    @Test
    fun lookalikesAreNotAdult() {
        listOf(
            "Kids", "Adultes", "Sussex News", "Essex", "News 18", "Top 180", "Pornographic history", "XXXL Sport", "", "Comedy",
            "الأطفال", "كبار الشخصيات",
        ).forEach { assertFalse(AdultNames.isAdult(it), it) }
    }

    @Test
    fun theNameRuleHidesByDefaultAndThePageChoiceWinsBothWays() {
        val none = CategoryChoices()
        assertTrue(CategoryVisibility.hidden(none, "p", CatalogType.LIVE, "Adults only"))
        assertFalse(CategoryVisibility.hidden(none, "p", CatalogType.LIVE, "News"))
        var c = CategoryVisibility.choose(none, "p", CatalogType.LIVE, listOf("Adults only"), shown = true)
        c = CategoryVisibility.choose(c, "p", CatalogType.LIVE, listOf("News"), shown = false)
        assertFalse(CategoryVisibility.hidden(c, "p", CatalogType.LIVE, "Adults only"))
        assertTrue(CategoryVisibility.hidden(c, "p", CatalogType.LIVE, "News"))
        // Choices are per subscription and per kind: the same names elsewhere follow the rule.
        assertTrue(CategoryVisibility.hidden(c, "q", CatalogType.LIVE, "Adults only"))
        assertFalse(CategoryVisibility.hidden(c, "p", CatalogType.FILM, "News"))
    }

    @Test
    fun aChoiceTheRuleWouldMakeAnywayIsNotKept() {
        var c = CategoryVisibility.choose(CategoryChoices(), "p", CatalogType.LIVE, listOf("News"), shown = false)
        c = CategoryVisibility.choose(c, "p", CatalogType.LIVE, listOf("News"), shown = true)
        assertEquals(CategoryChoices(), c)
        c = CategoryVisibility.choose(c, "p", CatalogType.LIVE, listOf("XXX"), shown = false)
        assertEquals(CategoryChoices(), c)
    }

    @Test
    fun theTvListsOnlyVisibleCategoriesAndSaysWhetherAnyWereLeftOut() {
        val cats = listOf("News", "XXX", "Kids", "Adults only")
        val c = CategoryVisibility.choose(CategoryChoices(), "p", CatalogType.LIVE, listOf("Kids"), shown = false)
        assertEquals(listOf("News") to true, CategoryVisibility.visible(cats, { it }, c, "p", CatalogType.LIVE, revealed = false))
        assertEquals(listOf("News", "Kids") to false, CategoryVisibility.visible(listOf("News", "Kids"), { it }, CategoryChoices(), "p", CatalogType.LIVE, revealed = false))
        assertEquals(cats to false, CategoryVisibility.visible(cats, { it }, c, "p", CatalogType.LIVE, revealed = true))
    }

    @Test
    fun forgettingASubscriptionDropsItsChoices() {
        var c = CategoryVisibility.choose(CategoryChoices(), "p", CatalogType.LIVE, listOf("News"), shown = false)
        c = CategoryVisibility.choose(c, "q", CatalogType.FILM, listOf("Drama"), shown = false)
        c = CategoryVisibility.forget(c, "p")
        assertFalse(CategoryVisibility.hidden(c, "p", CatalogType.LIVE, "News"))
        assertTrue(CategoryVisibility.hidden(c, "q", CatalogType.FILM, "Drama"))
    }

    @Test
    fun sanitizeKeepsTheFileSmall() {
        val big = CategoryChoices(mapOf("p/LIVE" to (0 until 20_000).associate { "g$it" to false }, "  " to mapOf("x" to false)))
        val s = CategoryVisibility.sanitize(big)
        assertEquals(CategoryVisibility.MAX_PER_LIST, s.lists.getValue("p/LIVE").size)
        assertFalse("  " in s.lists)
    }

    @Test
    fun theSettingsMergeNeverTakesTheChoices() {
        val current = AppSettings(categoryChoices = CategoryVisibility.choose(CategoryChoices(), "p", CatalogType.LIVE, listOf("News"), shown = false))
        val patch = kotlinx.serialization.json.Json.parseToJsonElement("""{"categoryChoices":{"lists":{}},"showClock":false}""") as kotlinx.serialization.json.JsonObject
        val merged = SettingsMerge.merge(current, patch)
        assertEquals(current.categoryChoices, merged.categoryChoices)
        assertFalse(merged.showClock)
    }
}
