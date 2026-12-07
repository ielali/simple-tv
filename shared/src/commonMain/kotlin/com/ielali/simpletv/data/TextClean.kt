package com.ielali.simpletv.data

/**
 * Tidies text that providers send: HTML entities left in names ("Tom &amp; Jerry", sometimes encoded
 * twice), stray control characters and runs of spaces. Guide titles that are really a path or a link
 * (some providers fill empty guides with "/home/1/1...") are dropped, so the TV shows nothing rather
 * than rubbish.
 */
object TextClean {
    private val named = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
        "ndash" to "–", "mdash" to "—", "hellip" to "…", "rsquo" to "’", "lsquo" to "‘", "rdquo" to "”", "ldquo" to "“",
    )
    private val entity = Regex("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z]{2,8});")
    // Whitespace and word characters are spelled out instead of \s and \w: Android's regex engine
    // (ICU) reads those as Unicode classes, the JVM and Kotlin/Native as ASCII only. These rules give
    // every platform what the TV has always done.
    private val link = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://[^ ]*$")

    /** Every run of whitespace, Unicode spaces included, as one space. */
    private fun collapseSpaces(s: String): String = buildString(s.length) {
        var inSpace = false
        for (c in s) {
            if (c.isWhitespace()) { if (!inSpace) append(' '); inSpace = true } else { append(c); inSpace = false }
        }
    }

    /** ICU's \w: letters, marks, digits, connector punctuation and the zero-width joiners. */
    private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '\u200C' || c == '\u200D' ||
        c.category in setOf(
            CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK,
            CharCategory.CONNECTOR_PUNCTUATION, CharCategory.LETTER_NUMBER,
        )

    private fun isPathChar(c: Char): Boolean = isWordChar(c) || c == '.' || c == '~' || c == '%' || c == '-'

    /** A link, or a path: an optional leading slash, a name, then at least one more slash. */
    private fun isPathLike(t: String): Boolean {
        if (link.matches(t)) return true
        val parts = t.removePrefix("/").split('/')
        return parts.size >= 2 && parts[0].isNotEmpty() && parts.all { p -> p.all(::isPathChar) }
    }

    fun decodeEntities(s: String): String {
        var out = s
        // Twice-encoded text ("&amp;amp;") needs more than one pass.
        repeat(3) {
            if ('&' !in out) return out
            val next = entity.replace(out) { m ->
                val body = m.groupValues[1]
                when {
                    body.startsWith("#x") || body.startsWith("#X") -> body.substring(2).toIntOrNull(16)?.let(::codePoint)
                    body.startsWith("#") -> body.substring(1).toIntOrNull()?.let(::codePoint)
                    else -> named[body.lowercase()]
                } ?: m.value
            }
            if (next == out) return out
            out = next
        }
        return out
    }

    private fun codePoint(cp: Int): String? =
        when {
            cp !in 1..0x10FFFF || cp in 0xD800..0xDFFF -> null
            cp < 0x10000 -> cp.toChar().toString()
            // Above the Basic Multilingual Plane: a UTF-16 surrogate pair, as Character.toChars made.
            else -> (cp - 0x10000).let { charArrayOf((0xD800 + (it shr 10)).toChar(), (0xDC00 + (it and 0x3FF)).toChar()) }
                .concatToString()
        }

    /** A channel, film or series name as people should read it. */
    fun name(s: String): String =
        decodeEntities(s).map { if (it.isISOControl() || it == ' ') ' ' else it }.joinToString("")
            .let(::collapseSpaces).trim()

    /** A guide title, or null when it is empty or only a path or link. */
    fun guideTitle(s: String?): String? {
        val t = name(s ?: return null)
        if (t.isEmpty() || isPathLike(t)) return null
        return t
    }

    /** A guide description: tidied, keeping line breaks out (the TV shows a few lines at most). */
    fun guideText(s: String?): String? = s?.let(::name)?.takeIf { it.isNotEmpty() && !isPathLike(it) }

    /**
     * Facts on one line, as "2024 · Drama · 1h 52m". Each keeps its own direction (Unicode's
     * first-strong isolates), so they stay in order in a right-to-left line: without them a
     * provider's English genre takes the number beside it, and in Arabic the length's unit lands
     * after the genre instead of after its number.
     */
    fun facts(parts: List<String>): String = parts.joinToString(" · ") { "\u2068$it\u2069" }
}
