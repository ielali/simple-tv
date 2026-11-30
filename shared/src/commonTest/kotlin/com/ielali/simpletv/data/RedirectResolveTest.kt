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

    @Test
    fun `dot segments go everywhere and an empty or fragment-only location keeps the query`() {
        val base = "http://p.tv/frag?key=2"
        assertEquals("http://other.tv/echo", r(base, "http://other.tv/a/../echo"))
        assertEquals("http://other.tv/echo", r(base, "//other.tv/a/./b/../../echo"))
        assertEquals("http://p.tv/frag?key=2", r(base, "#part"))
        assertEquals("http://p.tv/frag?key=2", r(base, ""))
    }

    @Test
    fun `addresses are sent with non-ascii and brackets percent-encoded and the rest as written`() {
        assertEquals("http://h/%D9%85%D8%B3%D8%A7%D8%B1?k=1&m=x&k=2", KtorTransport.onTheWire("http://h/\u0645\u0633\u0627\u0631?k=1&m=x&k=2"))
        assertEquals("http://h/echo?x%5B%5D=1&x%5B%5D=2", KtorTransport.onTheWire("http://h/echo?x[]=1&x[]=2"))
        assertEquals("http://h/a%2Fb?q=%20&k=v", KtorTransport.onTheWire("http://h/a%2Fb?q=%20&k=v"))
    }
}
