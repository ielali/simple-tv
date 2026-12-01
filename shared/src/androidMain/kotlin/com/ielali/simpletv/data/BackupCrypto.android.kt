package com.ielali.simpletv.data

import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// javax.crypto, all present from API 24 (minSdk).

private val secureRandom = SecureRandom()

private fun gcm(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray): Cipher =
    Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        updateAAD(aad)
    }

internal actual fun platformAesGcmSeal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray =
    gcm(Cipher.ENCRYPT_MODE, key, nonce, aad).doFinal(plaintext)

internal actual fun platformAesGcmOpen(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? =
    try {
        gcm(Cipher.DECRYPT_MODE, key, nonce, aad).doFinal(sealed)
    } catch (e: AEADBadTagException) {
        null
    }

internal actual fun platformRandomBytes(size: Int): ByteArray = ByteArray(size).also { secureRandom.nextBytes(it) }

internal actual fun hmacSha256(key: ByteArray): Hmac {
    // HMAC pads a short key with zeros, so one zero byte is the empty key, which SecretKeySpec refuses.
    val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(if (key.isEmpty()) ByteArray(1) else key, "HmacSHA256")) }
    return object : Hmac {
        override fun update(data: ByteArray) = mac.update(data)
        override fun doFinal(out: ByteArray) { mac.doFinal(out, 0) }
    }
}
