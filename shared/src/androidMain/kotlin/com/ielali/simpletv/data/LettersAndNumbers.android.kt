package com.ielali.simpletv.data

private val notLettersOrNumbers = Regex("""[^\p{L}\p{N}]+""")
private val notLettersNumbersOrPlus = Regex("""[^\p{L}\p{N}+]+""")

/** The regex the TV always used, so its answers cannot drift (ADR-035). */
internal actual fun lettersAndNumbers(s: String, keep: String): String = when (keep) {
    "" -> s.replace(notLettersOrNumbers, " ")
    "+" -> s.replace(notLettersNumbersOrPlus, " ")
    else -> throw IllegalArgumentException("Only \"\" and \"+\" are kept: $keep")
}
