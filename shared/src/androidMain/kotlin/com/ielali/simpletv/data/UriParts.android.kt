package com.ielali.simpletv.data

/** The TV keeps using java.net.URI itself, so its answers cannot drift (ADR-035). */
internal actual fun platformParseUri(s: String): UriParts? {
    val u = runCatching { java.net.URI(s) }.getOrNull() ?: return null
    return UriParts(u.scheme, u.host, u.port, u.path, u.rawQuery)
}
