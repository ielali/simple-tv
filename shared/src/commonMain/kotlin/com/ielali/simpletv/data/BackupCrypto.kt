package com.ielali.simpletv.data

import okio.ByteString.Companion.toByteString

/**
 * The platform crypto a backup needs (ADR-037). Android uses `javax.crypto`; Apple's AES-GCM waits
 * for the Apple app, which reaches CryptoKit from Swift (backlog). Plain functions behind it, not
 * `expect` classes, which are still Beta in Kotlin.
 */
internal object BackupCrypto {
    /** AES-256-GCM with a 128-bit tag: the ciphertext with the tag appended. */
    fun aesGcmSeal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray =
        platformAesGcmSeal(key, nonce, aad, plaintext)

    /** The plaintext, or null when the tag does not match (wrong key, or any byte changed). */
    fun aesGcmOpen(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? =
        platformAesGcmOpen(key, nonce, aad, sealed)

    /** [size] bytes from the platform's secure random source. */
    fun randomBytes(size: Int): ByteArray = platformRandomBytes(size)
}

/** HMAC-SHA256 under one key, reused across calls so PBKDF2's rounds allocate nothing. */
internal interface Hmac {
    fun update(data: ByteArray)

    /** Writes the 32-byte MAC of everything updated since the last call into [out], and resets. */
    fun doFinal(out: ByteArray)
}

/** An [Hmac] under [key]; an empty key is allowed, as HMAC defines it. */
internal expect fun hmacSha256(key: ByteArray): Hmac

internal expect fun platformAesGcmSeal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray

internal expect fun platformAesGcmOpen(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray?

internal expect fun platformRandomBytes(size: Int): ByteArray

/**
 * PBKDF2 (RFC 8018 §5.2) with HMAC-SHA256, written once here: Android's `PBKDF2WithHmacSHA256`
 * arrived in API 26 and minSdk is 24.
 */
internal object Pbkdf2 {
    private const val H_LEN = 32
    private const val SHA256_BLOCK = 64

    fun hmacSha256(password: ByteArray, salt: ByteArray, iterations: Int, keyLength: Int): ByteArray {
        require(iterations >= 1 && keyLength >= 1)
        // HMAC replaces a key longer than its 64-byte block by the key's SHA-256 (RFC 2104). Doing it
        // once here gives the same result, where Android 7's Mac would redo it every round.
        val key = if (password.size > SHA256_BLOCK) password.toByteString().sha256().toByteArray() else password
        val prf = hmacSha256(key)
        val out = ByteArray(keyLength)
        val u = ByteArray(H_LEN)
        val t = ByteArray(H_LEN)
        val index = ByteArray(4)
        var block = 1
        var offset = 0
        while (offset < keyLength) {
            // T_i = U_1 xor U_2 xor ... xor U_c, with U_1 = PRF(P, S || INT(i)) and U_j = PRF(P, U_{j-1}).
            index[0] = (block ushr 24).toByte(); index[1] = (block ushr 16).toByte()
            index[2] = (block ushr 8).toByte(); index[3] = block.toByte()
            prf.update(salt); prf.update(index); prf.doFinal(u)
            u.copyInto(t)
            for (j in 2..iterations) {
                prf.update(u); prf.doFinal(u)
                for (k in 0 until H_LEN) t[k] = (t[k].toInt() xor u[k].toInt()).toByte()
            }
            val n = minOf(H_LEN, keyLength - offset)
            t.copyInto(out, offset, 0, n)
            offset += n
            block++
        }
        return out
    }
}
