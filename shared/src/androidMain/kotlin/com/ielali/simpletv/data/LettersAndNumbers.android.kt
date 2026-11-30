package com.ielali.simpletv.data

private val notLettersOrNumbers = Regex("""[^\p{L}\p{N}]+""")

/** The regex the TV always used, so its answers cannot drift (ADR-035). */
internal actual fun lettersAndNumbers(s: String): String = s.replace(notLettersOrNumbers, " ")
