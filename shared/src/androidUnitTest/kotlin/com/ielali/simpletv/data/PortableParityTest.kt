package com.ielali.simpletv.data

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
}
