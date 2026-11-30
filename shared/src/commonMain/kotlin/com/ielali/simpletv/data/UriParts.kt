package com.ielali.simpletv.data

/**
 * The parts of an absolute address the shared core reads, parsed the way `java.net.URI` did
 * (ADR-035): an address `URI` refused gives null, and a host `URI` could not read as a server name
 * or IP address is null. `UriPartsParityTest` compares it with `java.net.URI` on Android.
 */
data class UriParts(
    val scheme: String,
    /** The host as written (lower case is up to the caller), or null when it is not a valid name or address. */
    val host: String?,
    /** The port, or -1 when there is none. */
    val port: Int,
    /** The path with %XX decoded, or "" when there is none. */
    val path: String,
    /** The query as written, without the `?`, or null when there is none. */
    val rawQuery: String?,
) {
    companion object {
        // RFC 3986 appendix B.
        private val shape = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):(?://([^/?#]*))?([^?#]*)(?:\\?([^#]*))?(?:#(.*))?$")
        private const val ILLEGAL = " \"<>\\^`{|}"
        private val port = Regex("^[0-9]*$")

        /** Null when `java.net.URI` would have thrown, or for an address without a scheme. */
        fun parse(s: String): UriParts? {
            if (s.any { it in ILLEGAL || it.code < 0x20 || it.code == 0x7F } || !percentsValid(s)) return null
            val m = shape.matchEntire(s) ?: return null
            val authority = m.groups[2]?.value
            val path = m.groupValues[3]
            if (authority == null && !path.startsWith("/") && path.isNotEmpty()) {
                // An opaque address such as mailto:x has no host, path or query.
                return UriParts(m.groupValues[1], null, -1, "", null)
            }
            var host: String? = null
            var portNumber = -1
            if (!authority.isNullOrEmpty()) {
                val hostPort = authority.substringAfterLast('@')
                val (h, p) = splitHostPort(hostPort)
                if (p != null && !port.matches(p)) {
                    host = null
                } else if (isServerName(h) || isIpv4(h) || isIpv6Literal(h)) {
                    host = h
                    portNumber = p?.takeIf { it.isNotEmpty() }?.toIntOrNull() ?: -1
                }
            } else if (authority != null) {
                // "http://" with nothing after it: URI refuses an empty authority with a scheme.
                if (path.isEmpty()) return null
            }
            return UriParts(m.groupValues[1], host, portNumber, decode(path), m.groups[4]?.value)
        }

        private fun splitHostPort(hp: String): Pair<String, String?> {
            if (hp.startsWith("[")) {
                val end = hp.indexOf(']')
                if (end < 0) return hp to null
                val rest = hp.substring(end + 1)
                return hp.substring(0, end + 1) to (if (rest.startsWith(":")) rest.substring(1) else null)
            }
            val colon = hp.lastIndexOf(':')
            return if (colon < 0) hp to null else hp.substring(0, colon) to hp.substring(colon + 1)
        }

        private fun isAlnum(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'

        /** RFC 2396 hostname, as `URI` reads it: labels of letters, digits and inner dashes; the last starts with a letter. */
        private fun isServerName(h: String): Boolean {
            if (h.isEmpty()) return false
            val labels = h.removeSuffix(".").split('.')
            if (labels.any { it.isEmpty() || !isAlnum(it.first()) || !isAlnum(it.last()) || !it.all { c -> isAlnum(c) || c == '-' } }) return false
            return labels.last().first().isLetter()
        }

        private fun isIpv4(h: String): Boolean {
            val parts = h.split('.')
            return parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.length <= 3 && p.all { it in '0'..'9' } && p.toInt() <= 255 }
        }

        private fun isIpv6Literal(h: String): Boolean =
            h.length > 2 && h.startsWith("[") && h.endsWith("]") &&
                h.substring(1, h.length - 1).all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }

        private fun percentsValid(s: String): Boolean {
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
            val out = ByteArray(s.length)
            var n = 0
            var i = 0
            val sb = StringBuilder()
            while (i < s.length) {
                if (s[i] == '%') {
                    out[n++] = s.substring(i + 1, i + 3).toInt(16).toByte(); i += 3
                } else {
                    if (n > 0) { sb.append(out.decodeToString(0, n)); n = 0 }
                    sb.append(s[i]); i++
                }
            }
            if (n > 0) sb.append(out.decodeToString(0, n))
            return sb.toString()
        }
    }
}
