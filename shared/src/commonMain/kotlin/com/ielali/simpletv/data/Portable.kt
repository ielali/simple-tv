package com.ielali.simpletv.data

import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid
import okio.ByteString.Companion.encodeUtf8

/**
 * Small stand-ins for the JVM calls the shared core used to make (ADR-035). Each gives the same
 * result as the call it replaces; `PortableParityTest` checks them against the JVM on Android.
 */
object Portable {

    /** A random id, as `UUID.randomUUID().toString()` made: 36 lowercase characters. */
    fun newId(): String = Uuid.random().toString()

    /** `URLEncoder.encode(s, "UTF-8")`: form encoding, a space as `+`, upper-case `%XX`. */
    fun formEncode(s: String): String = buildString {
        for (b in s.encodeToByteArray()) {
            val c = b.toInt() and 0xFF
            when {
                c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code ||
                    c == '.'.code || c == '-'.code || c == '*'.code || c == '_'.code -> append(c.toChar())
                c == ' '.code -> append('+')
                else -> { append('%'); append(HEX_UPPER[c shr 4]); append(HEX_UPPER[c and 0xF]) }
            }
        }
    }

    /** Lower-case hex, two digits a byte, as `"%02x".format(b)` joined. */
    fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) { val c = b.toInt() and 0xFF; append(HEX_LOWER[c shr 4]); append(HEX_LOWER[c and 0xF]) }
    }

    /** Standard Base64 with padding, as `java.util.Base64.getEncoder()`. */
    fun base64(bytes: ByteArray): String = Base64.encode(bytes)

    /** SHA-1 of the UTF-8 bytes. */
    fun sha1(s: String): ByteArray = s.encodeUtf8().sha1().toByteArray()

    /** MD5 of the UTF-8 bytes, as `MessageDigest.getInstance("MD5").digest(s.toByteArray())`. */
    fun md5(s: String): ByteArray = s.encodeUtf8().md5().toByteArray()

    /**
     * [bytes] as UTF-8, or null where `StandardCharsets.UTF_8.newDecoder().decode(...)` threw:
     * malformed or truncated sequences, overlong forms, encoded surrogates, past U+10FFFF.
     */
    fun strictUtf8(bytes: ByteArray): String? =
        try { bytes.decodeToString(throwOnInvalidSequence = true) } catch (e: CharacterCodingException) { null }

    /**
     * Epoch millis: `System.currentTimeMillis()` on Android itself. kotlinx-datetime's Clock.System
     * goes through java.time there, which Android 7 (API 24-25, still in minSdk) does not have.
     */
    fun nowMillis(): Long = platformNowMillis()

    /** `Math.round(x)`: halves round up, NaN gives 0. */
    fun roundHalfUp(x: Double): Long = if (x.isNaN()) 0L else kotlin.math.floor(x + 0.5).toLong()

    /** `"%02d".format(n)` for 0..99 and beyond. */
    fun twoDigits(n: Int): String = n.toString().padStart(2, '0')

    /** `String.format(Locale.US, "%.1f", ms / 1000.0)`: seconds with one decimal, halves up. */
    fun secondsOneDecimal(ms: Long): String {
        if (ms < 0) return "-" + secondsOneDecimal(-ms)
        val tenths = (ms + 50) / 100
        return "${tenths / 10}.${tenths % 10}"
    }

    private const val HEX_UPPER = "0123456789ABCDEF"
    private const val HEX_LOWER = "0123456789abcdef"
}

internal expect fun platformNowMillis(): Long
