package com.ielali.simpletv.data

internal actual fun platformParseUri(s: String): UriParts? = PortableUriParser.parse(s)
