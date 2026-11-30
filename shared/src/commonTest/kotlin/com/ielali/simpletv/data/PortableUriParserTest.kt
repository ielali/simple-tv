package com.ielali.simpletv.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The answers Android's java.net.URI gives (checked on Android 35's implementation), which the
 * Apple parser must match. On Android, UriParts.parse is java.net.URI itself.
 */
class PortableUriParserTest {

    private fun p(s: String) = PortableUriParser.parse(s)

    @Test
    fun `servers with ports paths and queries`() {
        assertEquals(UriParts("http", "example.com", -1, "", null), p("http://example.com"))
        assertEquals(UriParts("https", "Example.COM", 8080, "/path", "q=1"), p("https://Example.COM:8080/path?q=1#frag"))
        assertEquals(UriParts("http", "10.0.2.15", 8080, "", null), p("http://10.0.2.15:8080"))
        assertEquals(UriParts("http", "h", 25461, "/get.php", "username=a&password=b"), p("http://u:pw@h:25461/get.php?username=a&password=b"))
        assertEquals(UriParts("http", "host", -1, "/a b/م", null), p("http://host/a%20b/%D9%85"))
    }

    @Test
    fun `android reads underscores and digit-first names as hosts`() {
        assertEquals("3box", p("http://3box:8080")?.host)
        assertEquals("live_tv.lan", p("http://live_tv.lan:8080")?.host)
        assertEquals(UriParts("http", "[fe80::1%wlan0]", 8080, "/player_api.php", null), p("http://[fe80::1%wlan0]:8080/player_api.php"))
    }

    @Test
    fun `addresses without a scheme keep their host`() {
        assertEquals(UriParts(null, "youtu.be", -1, "/dQw4w9WgXcQ", null), p("//youtu.be/dQw4w9WgXcQ"))
        assertEquals(UriParts(null, "www.youtube.com", -1, "/@name", null), p("//www.youtube.com/@name"))
        assertEquals(UriParts(null, null, -1, "youtube.com/watch", "v=x"), p("youtube.com/watch?v=x"))
    }

    @Test
    fun `authorities that are not a server have no host`() {
        assertNull(p("https://one@two@youtube.com/watch?v=abcdefghijk")?.host)
        assertNull(p("https://youtube.com:2147483648/watch?v=abcdefghijk")?.host)
        assertNull(p("http://host:12ab/")?.host)
        assertEquals(UriParts("mailto", null, -1, null, null), p("mailto:x@y"))
    }

    @Test
    fun `an empty address is a relative one with an empty path`() {
        assertEquals(UriParts(null, null, -1, "", null), p(""))
    }

    @Test
    fun `malformed addresses get what android gives them`() {
        assertNull(p("http://192.168.1.999:8080/get.php")?.host)
        assertEquals("192.168.1.20", p("http://192.168.1.20:8080/get.php")?.host)
        assertEquals("[2001:db8::1]", p("http://[2001:db8::1]:8080/get.php")?.host)
        assertEquals("[::ffff:192.168.1.20]", p("http://[::ffff:192.168.1.20]/")?.host)
        assertNull(p("http://[2001:db8:1]:8080/get.php"))
        assertNull(p("http://u:100%off@iptv.lan:8080/get.php"))
        assertNull(p("https://www.youtube.com/watch?v=dQw4w9WgXcQ#part#next"))
    }

    @Test
    fun `addresses URI refuses`() {
        for (bad in listOf("http://", "http:", "http://bad host/", "http://host/%zz", "http://host/{x}",
            "https://www.youtube.com/@name/[abc]", "http://host/a|b", "http://h/\u0001")) {
            assertNull(p(bad), bad)
        }
    }
}
