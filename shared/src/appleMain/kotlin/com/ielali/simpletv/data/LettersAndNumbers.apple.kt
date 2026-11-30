package com.ielali.simpletv.data

private val numbers = setOf(CharCategory.DECIMAL_DIGIT_NUMBER, CharCategory.LETTER_NUMBER, CharCategory.OTHER_NUMBER)

/**
 * By character category. A character outside the Basic Multilingual Plane (a surrogate pair) is
 * kept as a letter: Kotlin has no common code-point category, and those in film titles are letters
 * far more often than not.
 */
internal actual fun lettersAndNumbers(s: String, keep: String): String {
    val out = StringBuilder(s.length)
    var gap = false
    var i = 0
    while (i < s.length) {
        val c = s[i]
        val pair = c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()
        val kept = pair || c.isLetter() || c.category in numbers || c in keep
        if (kept) {
            out.append(c); if (pair) out.append(s[i + 1]); gap = false
        } else if (!gap) {
            out.append(' '); gap = true
        }
        i += if (pair) 2 else 1
    }
    return out.toString()
}
