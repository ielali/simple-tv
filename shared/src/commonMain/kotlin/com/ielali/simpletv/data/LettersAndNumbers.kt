package com.ielali.simpletv.data

/**
 * [s] with every run of characters that are neither letters nor numbers (Unicode \p{L} and \p{N})
 * nor one of [keep] turned into one space. Kotlin/Native's regex has no \p{N}, so each platform supplies its own.
 */
internal expect fun lettersAndNumbers(s: String, keep: String = ""): String
