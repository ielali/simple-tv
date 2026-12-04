package com.ielali.simpletv.tv

/** What a key of Search's grid does. */
enum class KeyKind {
    /** Types its [SearchKey.text]. */
    CHAR,
    DELETE,
    SPACE,
    /** To the digits and signs. */
    DIGITS,
    /** To the Arabic letters (ع). */
    ARABIC,
    /** To the English letters (EN). */
    LATIN,
    /** From the digits back to the letters last used. */
    LETTERS,
}

data class SearchKey(val kind: KeyKind, val text: String = "", val span: Int = 1)

/** Search's three grids: English letters, Arabic letters, digits and signs. */
enum class KeyLayout { LATIN, ARABIC, DIGITS }

/**
 * Search's key grids (boards Search, Search-AR): seven columns, rows top to bottom, each row's keys
 * from its start (left in English, right in Arabic, as the screen reads). Both letter grids keep
 * Delete, the other alphabet, 123 and space within one reach of the bottom rows.
 */
object SearchKeys {
    const val COLUMNS = 7

    private fun chars(s: String) = s.map { SearchKey(KeyKind.CHAR, it.toString()) }

    private val latin: List<List<SearchKey>> = chars("abcdefghijklmnopqrstu").chunked(COLUMNS) +
        listOf(chars("vwxyz") + SearchKey(KeyKind.DELETE) + SearchKey(KeyKind.ARABIC)) +
        listOf(listOf(SearchKey(KeyKind.DIGITS), SearchKey(KeyKind.SPACE, span = 6)))

    private val arabic: List<List<SearchKey>> = chars("ابتثجحخدذرزسشصضطظعغفقكلمنهوي").chunked(COLUMNS) +
        listOf(listOf(SearchKey(KeyKind.DIGITS), SearchKey(KeyKind.SPACE, span = 4), SearchKey(KeyKind.DELETE), SearchKey(KeyKind.LATIN)))

    private val digits: List<List<SearchKey>> = listOf(
        chars("1234567"),
        chars("890") + chars("-'&."),
        listOf(SearchKey(KeyKind.LETTERS), SearchKey(KeyKind.SPACE, span = 5), SearchKey(KeyKind.DELETE)),
    )

    fun rows(layout: KeyLayout): List<List<SearchKey>> = when (layout) {
        KeyLayout.LATIN -> latin
        KeyLayout.ARABIC -> arabic
        KeyLayout.DIGITS -> digits
    }

    /** The column a row's [index]-th key starts at. */
    fun startColumn(row: List<SearchKey>, index: Int): Int = row.take(index).sumOf { it.span }

    /** The key of [row] that covers [column] (the last key when the row is shorter). */
    fun keyAt(row: List<SearchKey>, column: Int): Int {
        var c = 0
        row.forEachIndexed { i, k -> if (column < c + k.span) return i; c += k.span }
        return row.lastIndex
    }
}
