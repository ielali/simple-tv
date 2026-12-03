package com.ielali.simpletv.data

/**
 * Provider names carry tags: a country or package before the name ("AR |", "UK:", "[FR]") and the
 * picture quality anywhere ("FHD", "4K", "ᴴᴰ"). Full mode shows the name without them and the tags as
 * chips (handover section 3, board Categories). Pure; spaces are found with [Char.isWhitespace], which
 * is Unicode-aware on every platform, not with a regex class.
 */
object ChannelName {

    data class Parts(val name: String, val chips: List<String>)

    /** At most this many chips on a row; the rest are dropped. */
    const val MAX_CHIPS = 3

    private val QUALITY = setOf(
        "SD", "HD", "FHD", "UHD", "QHD", "4K", "8K", "HDR", "HEVC", "H264", "H265", "H.264", "H.265",
        "480P", "576P", "720P", "1080P", "1080I", "2160P", "50FPS", "60FPS",
    )

    /** Small-letter quality marks some playlists use. */
    private val SUPERSCRIPT = mapOf("ᴴᴰ" to "HD", "ᶠᴴᴰ" to "FHD", "ᵁᴴᴰ" to "UHD", "ˢᴰ" to "SD", "⁴ᴷ" to "4K", "⁸ᴷ" to "8K")

    fun split(raw: String): Parts {
        val whole = collapse(raw)
        val chips = mutableListOf<String>()
        var rest = whole
        // Up to two tags before the name: "VIP | AR: Sahara Cinema".
        repeat(2) {
            val (tag, after) = leadingTag(rest) ?: return@repeat
            chips += tag
            rest = after
        }
        val words = rest.split(' ').filter { it.isNotEmpty() }.filter { w ->
            val q = quality(w)
            if (q != null) chips += q
            q == null
        }
        val name = words.joinToString(" ").trimEnd('|', ':', '-', ' ').trimStart('|', ':', '-', ' ').trim()
        if (name.isEmpty()) return Parts(whole, emptyList())
        return Parts(name, chips.distinct().take(MAX_CHIPS))
    }

    private fun collapse(s: String): String {
        val out = StringBuilder()
        var space = false
        for (c in s.trim { it.isWhitespace() }) {
            if (c.isWhitespace()) space = true
            else { if (space && out.isNotEmpty()) out.append(' '); space = false; out.append(c) }
        }
        return out.toString()
    }

    /** "AR | x", "UK: x", "FR - x", "|AR| x", "[UK] x", "(FR) x": the tag and what follows it. */
    private fun leadingTag(s: String): Pair<String, String>? {
        if (s.isEmpty()) return null
        val close = when (s[0]) { '|' -> '|'; '[' -> ']'; '(' -> ')'; else -> null }
        if (close != null) {
            val end = s.indexOf(close, 1).takeIf { it > 1 } ?: return null
            val tag = s.substring(1, end).trim()
            return if (isTag(tag)) tag.uppercase() to s.substring(end + 1).trimStart(' ', '|', ':', '-') else null
        }
        val sep = s.indexOfFirst { it == '|' || it == ':' || it == '-' }.takeIf { it > 0 } ?: return null
        val tag = s.substring(0, sep).trim()
        // A dash also joins words ("Summit - Tennis"), so only a short tag counts before one.
        if (!isTag(tag) || (s[sep] == '-' && tag.length > 3)) return null
        val after = s.substring(sep + 1).trimStart(' ', '|', ':', '-')
        return if (after.isEmpty()) null else tag to after
    }

    /** Two to six capital letters or digits (a slash or plus allowed): "AR", "UK", "VIP", "US/CA", "4K". */
    private fun isTag(t: String): Boolean =
        t.length in 2..6 && t.any { it in 'A'..'Z' } &&
            t.all { it in 'A'..'Z' || it in '0'..'9' || it == '/' || it == '+' }

    private fun quality(word: String): String? {
        SUPERSCRIPT[word]?.let { return it }
        val w = word.trim('(', ')', '[', ']').uppercase()
        return w.takeIf { it in QUALITY && word.trim('(', ')', '[', ']').let { o -> o == o.uppercase() || o.endsWith("p") } }
    }
}
