package com.ielali.simpletv.data

import com.ielali.simpletv.youtube.YouTubeEmbed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * On Apple platforms the callers read addresses through PortableUriParser; these are the answers
 * they give on the TV with Android's java.net.URI. (Android's unit tests run on the desktop JDK,
 * whose URI is stricter than Android's, so this cannot run there.)
 */
class UriCallersAppleTest {

    @Test
    fun `callers give the answers they gave with java net URI`() {
        assertEquals("http://3box:8080", XtreamCodes.baseUrl("http://3box:8080/get.php?x=1"))
        assertEquals("http://live_tv.lan:8080", XtreamCodes.baseUrl("live_tv.lan:8080"))
        assertEquals("http://[fe80::1%wlan0]:8080", XtreamCodes.baseUrl("http://[fe80::1%wlan0]:8080/player_api.php"))
        assertEquals(YouTubeEmbed.Target.Video("dQw4w9WgXcQ"), YouTubeEmbed.parse("//youtu.be/dQw4w9WgXcQ"))
        assertEquals("@name", YouTubeEmbed.handleOf("//www.youtube.com/@name"))
        assertNull(YouTubeEmbed.parse("https://one@two@youtube.com/watch?v=abcdefghijk"))
        assertNull(YouTubeEmbed.parse("https://youtube.com:2147483648/watch?v=abcdefghijk"))
        assertNull(YouTubeEmbed.handleOf("https://www.youtube.com/@name/[abc]"))
        assertEquals("http://null", XtreamCodes.baseUrl("http://192.168.1.999:8080/get.php"))
        assertEquals("http://[2001:db8:1]:8080/get.php", XtreamCodes.baseUrl("http://[2001:db8:1]:8080/get.php"))
        assertEquals("http://u:100%off@iptv.lan:8080/get.php", XtreamCodes.baseUrl("http://u:100%off@iptv.lan:8080/get.php"))
        assertNull(YouTubeEmbed.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ#part#next"))
    }
}
