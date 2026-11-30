package com.ielali.simpletv.data

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The shared guide code against the java.time and java.nio code the TV ran before (ADR-035), kept
 * word for word in LegacyGuide.kt. JVM only, so it lives here.
 */
class GuideParityTest {

    /** The answer, or "threw" where the call threw (a bad offset fails the whole download, then and now). */
    private fun outcome(f: () -> Long?): String = try { f().toString() } catch (e: Exception) { "threw" }

    private fun assertTimeSame(raw: String?) =
        assertEquals(outcome { LegacyXmltvTime.parse(raw) }, outcome { XmltvTime.parse(raw) }, "\"$raw\"")

    private val corpus = listOf(
        // As guides write them.
        "20261124193000 +1100", "20261124083000 +0000", "20261124083000", "20261124113000 +03:00", "20261124193000 -0530",
        "20261124193000 +0530", "20261124193000 -05:30", "20261124193000 +14:00", "20261124193000 +1400", "20261124193000 -1200",
        "20261124193000 +0545", "20261124193000 +1245", "20261124193000 -0000", "20261124193000 GMT", "20261124193000 +0100 (CET)",
        "20261124193000+0100", "  20261124193000 +0100  ", "20261124193000\t+0100", "20261124193000 +01", "20261124193000 +1",
        "20261124193000 0100", "20261124193000 ++0100", "20261124193000 +01:", "20261124193000 +01:0",
        // Seconds or minutes missing, extra digits.
        "202611241930 +1100", "202611241930", "2026112419 +1100", "20261124", "202611241930001 +0000", "2026112419300099 +0000",
        "20261124193000123 +0200",
        // Garbage.
        "", " ", "soon", "now playing", "2026-11-24 19:30:00", "2026-11-24T19:30:00Z", "abcdefghijklmn", "20261124193000 +zz00",
        "20261124 193000 +0100", "        20261124", "٢٠٢٦١١٢٤١٩٣٠٠٠ +0000",
        "20261124193000 +٠١٠٠",
        // Calendar edges: DST changeovers, leap days, month ends, year boundaries, midnight.
        "20260405020000 +1100", "20260405030000 +1000", "20261004020000 +1000", "20261004030000 +1100", "20260329010000 +0000",
        "20260329020000 +0100", "20261025010000 +0100", "20260308020000 -0500", "20261101020000 -0400",
        "20240229120000 +0000", "20250229120000 +0000", "20000229120000", "19000229120000", "21000229120000", "20240230120000",
        "20250230120000", "20260431120000", "20260631120000", "20260931120000", "20261131120000", "20260132120000", "20260100120000",
        "20261231235959 +0000", "20261231235959 -1000", "20270101000000 +1400", "19991231235959", "20000101000000", "19700101000000",
        "19691231235959", "00010101000000", "00000101000000", "99991231235959", "99991231235959 -1800",
        // Out-of-range fields.
        "20261324193000", "20260024193000", "20261124243000", "20261124240000", "20261124240000 +1100", "20261231240000",
        "20240228240000", "20261124240001", "20261124236000", "20261124235960", "20261124999999",
        // Offsets ZoneOffset refused.
        "20261124193000 +1800", "20261124193000 -1800", "20261124193000 +1801", "20261124193000 +1900", "20261124193000 -1830",
        "20261124193000 +0060", "20261124193000 +0099", "20261124193000 +99:99", "20261124193000 -0060",
        null,
    )

    @Test
    fun `xmltv times match java time over real and odd strings`() {
        for (raw in corpus) assertTimeSame(raw)
    }

    @Test
    fun `xmltv times match java time over random strings`() {
        val r = Random(20261124)
        val pieces = listOf("+", "-", ":", " ", "0", "00", "1", "12", "18", "19", "24", "29", "30", "31", "59", "60", "99", "x", "Z")
        repeat(20_000) {
            val date = buildString {
                append(r.nextInt(0, 10_000).toString().padStart(4, '0'))
                append(r.nextInt(0, 14).toString().padStart(2, '0'))
                append(r.nextInt(0, 33).toString().padStart(2, '0'))
                append(r.nextInt(0, 26).toString().padStart(2, '0'))
                append(r.nextInt(0, 62).toString().padStart(2, '0'))
                append(r.nextInt(0, 62).toString().padStart(2, '0'))
            }.take(r.nextInt(10, 17))
            val tail = buildString { repeat(r.nextInt(0, 5)) { append(pieces[r.nextInt(pieces.size)]) } }
            assertTimeSame(date + tail)
        }
        // Every day of a leap and a common year, at every hour, with offsets either side.
        for (year in listOf(2024, 2026)) for (month in 1..12) for (day in 1..31) for (hour in listOf(0, 1, 2, 3, 12, 23, 24)) {
            val d = "$year" + "$month".padStart(2, '0') + "$day".padStart(2, '0') + "$hour".padStart(2, '0') + "0000"
            assertTimeSame(d); assertTimeSame("$d +1100"); assertTimeSame("$d -0930")
        }
    }

    private val base64Texts = listOf(
        "", "News", "Plain title", "QUJDIE5ld3M=", "VGhlIGRheSdzIG5ld3Mu", "QUJD", "QUI=", "QQ==", "QQ", "Q", "====", "QUJDIE5ld3M",
        "2YXYrdmF2K8=", "2YXYrdmF", "4pyTIMOgIGxhIG1vZGU=", "8J+YgA==", "AAEC", "AQID", "CQoN", "/w==", "gA==", "wMA=", "7aCA",
        "9JCAgA==", "4oKs", "4oI=", "SGVsbG8KV29ybGQ=", "SGVsbG8Ad29ybGQ=", "ab+/", " QUJD ", "QUJD\n", "Q U J D", "QUJD!", "QUJD==",
        "QUJDRA===", "abcd", "1234", "Test", "ﾃｽﾄ", "٠١٢٣", "مرحبا", "QUJD=E5l",
    )

    @Test
    fun `base64 guide text decodes as before`() {
        for (s in base64Texts) {
            assertEquals(LegacyXtreamGuide.maybeBase64(s), XtreamGuide.maybeBase64(s), s)
            assertEquals(LegacyBase64Lite.decode(s)?.toList(), Base64Lite.decode(s)?.toList(), s)
        }
        val r = Random(7)
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/="
        repeat(20_000) {
            val s = if (r.nextBoolean()) {
                Portable.base64(ByteArray(r.nextInt(0, 24)) { r.nextInt(256).toByte() })
            } else {
                String(CharArray(r.nextInt(0, 6) * 4) { alphabet[r.nextInt(alphabet.length)] })
            }
            assertEquals(LegacyXtreamGuide.maybeBase64(s), XtreamGuide.maybeBase64(s), s)
            assertEquals(LegacyBase64Lite.decode(s)?.toList(), Base64Lite.decode(s)?.toList(), s)
        }
    }
}
