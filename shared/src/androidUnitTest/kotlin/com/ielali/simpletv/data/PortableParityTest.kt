package com.ielali.simpletv.data

import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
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
    fun `md5 matches the JVM`() {
        for (t in texts + listOf("Netflix_2015_logo.svg", "Aljazeera_eng.png", "Logo_قناة.png")) {
            assertEquals(MessageDigest.getInstance("MD5").digest(t.toByteArray()).toList(), Portable.md5(t).toList(), t)
        }
    }

    /** `StandardCharsets.UTF_8.newDecoder().decode(...)`, null where it threw. */
    private fun jvmStrictUtf8(bytes: ByteArray): String? =
        runCatching { StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() }.getOrNull()

    @Test
    fun `strict UTF-8 decoding matches the JVM decoder`() {
        val samples = texts.map { it.toByteArray(Charsets.UTF_8) } + listOf(
            byteArrayOf(0x80.toByte()), // lone continuation
            byteArrayOf(0xC3.toByte()), // cut-off two-byte sequence
            byteArrayOf(0xC0.toByte(), 0x80.toByte()), // overlong NUL
            byteArrayOf(0xE0.toByte(), 0x80.toByte(), 0x80.toByte()), // overlong three-byte
            byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()), // encoded surrogate
            byteArrayOf(0xF4.toByte(), 0x90.toByte(), 0x80.toByte(), 0x80.toByte()), // past U+10FFFF
            byteArrayOf(0xF8.toByte(), 0x88.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte()), // five-byte form
            byteArrayOf(0xFF.toByte()), byteArrayOf(0xFE.toByte(), 0xFF.toByte()),
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 0x41), // BOM kept
            byteArrayOf(0x41, 0xE2.toByte(), 0x82.toByte()), // cut-off euro sign
            byteArrayOf(0xF0.toByte(), 0x9F.toByte(), 0x98.toByte(), 0x80.toByte()), // emoji
        )
        for (b in samples) assertEquals(jvmStrictUtf8(b), Portable.strictUtf8(b), b.toList().toString())
        val r = kotlin.random.Random(42)
        repeat(50_000) {
            val b = ByteArray(r.nextInt(0, 9)) { r.nextInt(256).toByte() }
            assertEquals(jvmStrictUtf8(b), Portable.strictUtf8(b), b.toList().toString())
        }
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

    @Test
    fun `now is the JVM's own clock`() {
        val before = System.currentTimeMillis()
        val now = Portable.nowMillis()
        assertTrue(now >= before && now - before < 1_000, "$before $now")
    }
}
