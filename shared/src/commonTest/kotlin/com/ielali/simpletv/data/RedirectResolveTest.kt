package com.ielali.simpletv.data

import kotlin.test.Test
import kotlin.test.assertEquals

/** Where a redirect goes (RFC 3986): the new address keeps only its own query. */
class RedirectResolveTest {

    private fun r(base: String, location: String) = KtorTransport.resolve(base, location)

    @Test
    fun `absolute relative and protocol-relative locations`() {
        val base = "http://p.tv:8080/live/get.php?username=u&password=p"
        assertEquals("http://other.tv/playlist?id=2", r(base, "http://other.tv/playlist?id=2"))
        assertEquals("http://other.tv/x", r(base, "//other.tv/x"))
        assertEquals("http://p.tv:8080/playlist?id=2", r(base, "/playlist?id=2"))
        assertEquals("http://p.tv:8080/live/list.m3u", r(base, "list.m3u"))
        assertEquals("http://p.tv:8080/list.m3u", r(base, "../list.m3u"))
        assertEquals("http://p.tv:8080/live/get.php?page=2", r(base, "?page=2"))
        assertEquals("http://p.tv:8080/ok", r(base, "/a/../ok#frag"))
    }
}
