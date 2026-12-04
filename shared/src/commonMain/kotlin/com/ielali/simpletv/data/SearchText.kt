package com.ielali.simpletv.data

/**
 * What Full mode's Search compares (M4): a name and the typed words folded alike, so every name can
 * be found with the keys the grid has. Lower case; Arabic alef forms to ا, ة to ه, ى to ي, without
 * harakat or tatweel; Latin letters without their accents. Nothing else changes, so a name's
 * letters keep their places.
 */
object SearchText {

    private val map: Map<Char, String> = buildMap {
        "آأإٱ".forEach { put(it, "ا") }
        put('ة', "ه")
        put('ى', "ي")
        put('ـ', "") // tatweel
        for (c in 'ً'..'ْ') put(c, "") // harakat: fathatan to sukun
        put('ٰ', "") // superscript alef
        val latin = mapOf(
            "a" to "àáâãäåā", "c" to "çćč", "e" to "èéêëēė", "i" to "ìíîïī", "n" to "ñń",
            "o" to "òóôõöøō", "u" to "ùúûüū", "y" to "ýÿ", "s" to "śš", "z" to "źżž",
        )
        for ((plain, marked) in latin) marked.forEach { put(it, plain) }
    }

    fun fold(s: String): String {
        val lower = s.lowercase()
        if (lower.none { it in map }) return lower
        return buildString(lower.length) { for (c in lower) append(map[c] ?: c) }
    }
}
