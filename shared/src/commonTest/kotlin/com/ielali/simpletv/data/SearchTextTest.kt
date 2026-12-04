package com.ielali.simpletv.data

import kotlin.test.Test
import kotlin.test.assertEquals

class SearchTextTest {

    @Test
    fun `Arabic letter forms the grid lacks fold to the ones it has`() {
        assertEquals("ايه", SearchText.fold("آية"))
        assertEquals("احمد", SearchText.fold("أحمد"))
        assertEquals("اسلام", SearchText.fold("إسلام"))
        assertEquals("مصطفي", SearchText.fold("مصطفى"))
        assertEquals("محمد", SearchText.fold("مُحَمَّد"))
        assertEquals("قناه", SearchText.fold("قنـــاة"))
    }

    @Test
    fun `Latin accents drop and case folds`() {
        assertEquals("elan vital", SearchText.fold("Élan Vital"))
        assertEquals("francais", SearchText.fold("Français"))
        assertEquals("sport 1 hd", SearchText.fold("SPORT 1 HD"))
    }

    @Test
    fun `everything else keeps its place`() {
        for (s in listOf("|EN| Sport 201 4K", "Kids 201 ᴴᴰ", "رياضة الواحة 0", "")) {
            assertEquals(s.lowercase().length, SearchText.fold(s).length, s)
        }
    }
}
