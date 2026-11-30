package com.ielali.simpletv.data

import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The shared stand-ins against the JVM calls they replaced (ADR-035). JVM only, so it lives here. */
class PortableParityTest {

    private val texts = listOf(
        "", "plain", "with space", "a+b=c&d", "50%", "user@example.com", "p@ss:w/rd?#[]", "*._-~!'()",
        "محمد", "Café", "emoji 😀", "tab\tnew\nline", "\u0000\u007f",
    )

    @Test
    fun `form encoding matches URLEncoder`() {
        for (t in texts) assertEquals(URLEncoder.encode(t, "UTF-8"), Portable.formEncode(t), t)
    }

    @Test
    fun `hex base64 and sha1 match the JVM`() {
        for (t in texts) {
            val bytes = t.toByteArray(Charsets.UTF_8)
            assertEquals(bytes.joinToString("") { "%02x".format(it) }, Portable.hex(bytes), t)
            assertEquals(Base64.getEncoder().encodeToString(bytes), Portable.base64(bytes), t)
            assertEquals(MessageDigest.getInstance("SHA-1").digest(bytes).toList(), Portable.sha1(t).toList(), t)
        }
        val all = ByteArray(256) { it.toByte() }
        assertEquals(all.joinToString("") { "%02x".format(it) }, Portable.hex(all))
    }

    @Test
    fun `rounding and number formats match the JVM`() {
        for (x in listOf(0.0, 0.5, 1.5, 2.5, -0.5, -1.5, 7.25 * 10, 8.349999 * 10, 4.05 * 10, Double.NaN, 9.95 * 10)) {
            assertEquals(Math.round(x), Portable.roundHalfUp(x), "$x")
        }
        for (n in listOf(0, 7, 10, 23, 59, 123)) assertEquals("%02d".format(n), Portable.twoDigits(n))
        for (ms in listOf(0L, 49L, 50L, 99L, 950L, 1049L, 1050L, 1250L, 2350L, 61_234L, 3_599_950L, -40L, -1250L)) {
            assertEquals(String.format(Locale.US, "%.1f s", ms / 1000.0), Portable.secondsOneDecimal(ms) + " s", "$ms")
        }
    }

    @Test
    fun `ids look like UUIDs`() {
        val id = Portable.newId()
        assertEquals(UUID.fromString(id).toString(), id)
        assertTrue(Portable.newId() != id)
    }

    private val addresses = listOf(
        "http://example.com", "http://example.com/", "https://Example.COM:8080/path?q=1#frag", "http://10.0.2.15:8080",
        "http://192.168.1.20", "http://user:pw@host.tv:25461/get.php?username=a&password=b", "http://host.tv:/x",
        "http://ex_ample.com/", "http://myhost.123/", "http://-bad.com/", "http://[::1]:8080/x", "http://bad host/",
        "http://host/%zz", "http://host/a%20b/%D9%85", "http://مثال.com/", "http://", "mailto:x@y",
        "https://www.youtube.com/watch?v=abc&list=PL1", "https://youtu.be/abcdefghijk?t=3", "https://m.youtube.com/@name",
        "https://www.youtube.com/live/abc?si=x", "youtube.com/watch?v=x", "http://host:99999/", "http://host:12ab/",
        "http://a.b.c.d.e/x/y/../z", "http://host/path with space", "http://host/{x}", "ftp://files.example.org/a",
        "http://1.2.3.4.5/", "http://256.1.1.1/", "http://host./", "http://h/?", "http://h/#", "http://h?q", "http://h#f",
    )

    @Test
    fun `address parts match java net URI`() {
        for (a in addresses) {
            val old = runCatching { URI(a) }.getOrNull()
            val new = UriParts.parse(a)
            if (old == null || old.scheme == null) {
                assertEquals(null, new, a)
                continue
            }
            requireNotNull(new) { "parsed by URI but not here: $a" }
            assertEquals(old.scheme, new.scheme, a)
            assertEquals(old.host, new.host, a)
            assertEquals(old.port, new.port, a)
            assertEquals(old.path ?: "", new.path, a)
            assertEquals(old.rawQuery, new.rawQuery, a)
        }
    }
}
