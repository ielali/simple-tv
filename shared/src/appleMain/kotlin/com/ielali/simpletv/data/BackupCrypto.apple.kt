package com.ielali.simpletv.data

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import okio.Buffer
import okio.ByteString.Companion.toByteString
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecSuccess
import platform.Security.kSecRandomDefault

// AES-GCM is not in Apple's public C crypto (CommonCrypto); CryptoKit has it but is Swift-only. Until
// the Apple app exists and passes CryptoKit in, backups cannot be sealed or opened there (backlog,
// ADR-037). The header checks and PBKDF2 work everywhere.

internal actual fun platformAesGcmSeal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray =
    throw UnsupportedOperationException("Backups need the Apple app (backlog)")

internal actual fun platformAesGcmOpen(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? =
    throw UnsupportedOperationException("Backups need the Apple app (backlog)")

@OptIn(ExperimentalForeignApi::class)
internal actual fun platformRandomBytes(size: Int): ByteArray {
    val out = ByteArray(size)
    if (size == 0) return out
    val status = out.usePinned { SecRandomCopyBytes(kSecRandomDefault, size.convert(), it.addressOf(0)) }
    check(status == errSecSuccess) { "SecRandomCopyBytes failed: $status" }
    return out
}

/** Okio's HMAC: correct but allocating per call. Fine until the Apple app exports backups. */
internal actual fun hmacSha256(key: ByteArray): Hmac {
    // HMAC pads a short key with zeros, so one zero byte is the empty key (as on Android).
    val k = (if (key.isEmpty()) ByteArray(1) else key).toByteString()
    val buffer = Buffer()
    return object : Hmac {
        override fun update(data: ByteArray) { buffer.write(data) }
        override fun doFinal(out: ByteArray) {
            buffer.hmacSha256(k).toByteArray().copyInto(out)
            buffer.clear()
        }
    }
}
