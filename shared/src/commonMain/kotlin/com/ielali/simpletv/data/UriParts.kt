package com.ielali.simpletv.data

/**
 * The parts of an address the shared core reads, exactly as `java.net.URI` gives them (ADR-035).
 * On Android, [parse] is `java.net.URI` itself, so the TV keeps its behaviour by construction; on
 * Apple platforms it is [PortableUriParser], written to give Android's answers.
 */
data class UriParts(
    /** The scheme, or null for a relative address such as `//host/path`. */
    val scheme: String?,
    /** The host, or null when there is none or it is not a valid server name or address. */
    val host: String?,
    /** The port, or -1 when there is none. */
    val port: Int,
    /** The path with %XX decoded; null for an opaque address such as `mailto:x`. */
    val path: String?,
    /** The query as written, without the `?`, or null when there is none. */
    val rawQuery: String?,
) {
    companion object {
        /** Null when `java.net.URI` would have refused the address. */
        fun parse(s: String): UriParts? = platformParseUri(s)
    }
}

internal expect fun platformParseUri(s: String): UriParts?

/**
 * `java.net.URI` as Android implements it, for platforms without it. Android's `URI` is laxer than
 * the desktop JDK's: it accepts underscores and digit-first names in hosts. `PortableUriParserTest`
 * pins the answers Android gives.
 */
object PortableUriParser {
    // RFC 3986 appendix B, with the scheme optional as java.net.URI allows.
    private val shape = Regex("^(?:([a-zA-Z][a-zA-Z0-9+.-]*):)?(?://([^/?#]*))?([^?#]*)(?:\\?([^#]*))?(?:#(.*))?$")
    private const val ILLEGAL = " \"<>\\^`{|}"
    private val ipv6Zone = Regex("%[^\\]]*\\]")

    fun parse(s: String): UriParts? {
        if (s.isEmpty()) return UriParts(null, null, -1, "", null) // a relative address with an empty path
        if (s.any { it in ILLEGAL || it.code < 0x20 || it.code == 0x7F }) return null
        val m = shape.matchEntire(s) ?: return null
        val scheme = m.groups[1]?.value
        val authority = m.groups[2]?.value
        val path = m.groupValues[3]
        val query = m.groups[4]?.value
        val fragment = m.groups[5]?.value
        if (scheme != null && authority == null && !path.startsWith("/")) {
            // Opaque, such as mailto:x. URI refuses "http:" with nothing after it.
            return if (path.isEmpty() && query == null && fragment == null) null else UriParts(scheme, null, -1, null, null)
        }
        // Brackets belong to an IPv6 host; a path may not hold them, a query or fragment may.
        if ('[' in path || ']' in path) return null
        if (!percentsValid(path) || !percentsValid(query) || !percentsValid(fragment)) return null
        if (fragment != null && '#' in fragment) return null
        var host: String? = null
        var portNumber = -1
        if (authority != null) {
            if (authority.isEmpty()) {
                if (scheme != null && path.isEmpty()) return null
            } else {
                // An IPv6 literal URI cannot read, or a bad %XX outside an IPv6 zone, is refused outright.
                if (authority.substringAfter('@').startsWith("[") && !isIpv6Literal(authority.substringAfter('@').substringBefore(']') + "]")) return null
                if (!percentsValid(authority.replace(ipv6Zone, "]"))) return null
                val server = server(authority)
                if (server != null) { host = server.first; portNumber = server.second }
            }
        }
        return UriParts(scheme, host, portNumber, decode(path), query)
    }

    /** Host and port when the authority is a server (`[user@]host[:port]`), else null. */
    private fun server(authority: String): Pair<String, Int>? {
        if (authority.count { it == '@' } > 1) return null
        val hostPort = authority.substringAfter('@')
        val (h, p) = splitHostPort(hostPort) ?: return null
        val port = when {
            p == null || p.isEmpty() -> -1
            p.all { it in '0'..'9' } -> p.toIntOrNull() ?: return null
            else -> return null
        }
        return if (isIpv6Literal(h) || isHostName(h)) h to port else null
    }

    private fun splitHostPort(hp: String): Pair<String, String?>? {
        if (hp.startsWith("[")) {
            val end = hp.indexOf(']')
            if (end < 0) return null
            val rest = hp.substring(end + 1)
            return when {
                rest.isEmpty() -> hp to null
                rest.startsWith(":") -> hp.substring(0, end + 1) to rest.substring(1)
                else -> null
            }
        }
        val colon = hp.lastIndexOf(':')
        return if (colon < 0) hp to null else hp.substring(0, colon) to hp.substring(colon + 1)
    }

    private fun isAlnum(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'

    /**
     * Labels of letters, digits, `_` and inner dashes, as Android's URI reads a host name. Only digits
     * and dots must be an IPv4 address.
     */
    private fun isHostName(h: String): Boolean {
        if (h.isEmpty()) return false
        if (h.all { it in '0'..'9' || it == '.' }) return isIpv4(h)
        return h.removeSuffix(".").split('.').all { l ->
            l.isNotEmpty() && l.first() != '-' && l.last() != '-' && l.all { isAlnum(it) || it == '-' || it == '_' }
        }
    }

    /** `[` IPv6 `]`, with an optional `%zone`. */
    private fun isIpv6Literal(h: String): Boolean {
        if (h.length <= 2 || !h.startsWith("[") || !h.endsWith("]")) return false
        val inner = h.substring(1, h.length - 1)
        val address = inner.substringBefore('%')
        val zone = inner.substringAfter('%', "")
        if (!isIpv6(address)) return false
        return '%' !in inner || (zone.isNotEmpty() && zone.all { isAlnum(it) || it == '_' || it == '-' || it == '.' })
    }

    private fun isIpv4(h: String): Boolean {
        val parts = h.split('.')
        return parts.size == 4 && parts.all { p -> p.length in 1..3 && p.all { it in '0'..'9' } && p.toInt() <= 255 }
    }

    /** Eight groups of 1 to 4 hex digits, one `::` standing for missing ones, optionally ending in IPv4. */
    private fun isIpv6(a: String): Boolean {
        if (a.count { it == ':' } < 2) return false
        val doubles = Regex("::").findAll(a).count()
        if (doubles > 1 || ":::" in a) return false
        val groups = a.split(':').let { all -> if (doubles == 1) all.filter { it.isNotEmpty() } else all }
        var count = 0
        for ((i, g) in groups.withIndex()) {
            when {
                i == groups.lastIndex && '.' in g -> { if (!isIpv4(g)) return false; count += 2 }
                g.length in 1..4 && g.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } -> count++
                else -> return false
            }
        }
        return if (doubles == 1) count < 8 else count == 8
    }

    private fun percentsValid(s: String?): Boolean {
        if (s == null) return true
        var i = s.indexOf('%')
        while (i >= 0) {
            if (i + 2 >= s.length || !s[i + 1].isHexDigitAscii() || !s[i + 2].isHexDigitAscii()) return false
            i = s.indexOf('%', i + 3)
        }
        return true
    }

    private fun Char.isHexDigitAscii() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    private fun decode(s: String): String {
        if ('%' !in s) return s
        val bytes = ByteArray(s.length)
        var n = 0
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (s[i] == '%') {
                bytes[n++] = s.substring(i + 1, i + 3).toInt(16).toByte(); i += 3
            } else {
                if (n > 0) { sb.append(bytes.decodeToString(0, n)); n = 0 }
                sb.append(s[i]); i++
            }
        }
        if (n > 0) sb.append(bytes.decodeToString(0, n))
        return sb.toString()
    }
}
