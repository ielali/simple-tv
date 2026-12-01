package com.ielali.simpletv.data

import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** Sealing and opening backups with Android's crypto (ADR-037), checked against the JVM's own. */
class BackupTest {

    private val pass = "correct horse battery"

    /** Few rounds, so the tests that open hundreds of files stay quick; the format is the same. */
    private val quick = Backup.Params(iterations = 1_000, allowedIterations = 1..100_000)

    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private val everyFile: Map<String, ByteArray> = Backup.FILES.associateWith { name ->
        when (name) {
            "channels.json" -> """{"channels":[{"number":1,"name":"الجزيرة","url":"http://x/1.ts"}]}""".encodeToByteArray()
            "secrets.json" -> """{"pin":"1234","tmdbKey":"k"}""".encodeToByteArray()
            "guide/overrides.json" -> ByteArray(256) { it.toByte() } // every byte value
            else -> """{"name":"$name","emoji":"📺"}""".encodeToByteArray()
        }
    }

    // ---- PBKDF2 ----

    @Test
    fun `PBKDF2 matches RFC 7914 with 80000 rounds`() {
        val dk = Pbkdf2.hmacSha256("Password".encodeToByteArray(), "NaCl".encodeToByteArray(), 80_000, 64)
        assertEquals(
            "4ddcd8f60b98be21830cee5ef22701f9641a4418d04c0414aeff08876b34ab56" +
                "a1d425a1225833549adb841b51c9b3176a272bdebba1d078478f62b397f33c8d",
            Portable.hex(dk),
        )
    }

    @Test
    fun `PBKDF2 matches the JVM's PBKDF2WithHmacSHA256`() {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val random = Random(37)
        repeat(40) {
            val password = String(CharArray(1 + random.nextInt(30)) { (0x21 + random.nextInt(0x5D)).toChar() })
            val salt = random.nextBytes(random.nextInt(1, 40)) // the JVM refuses an empty salt
            val rounds = 1 + random.nextInt(2_000)
            val bits = 8 * (1 + random.nextInt(80))
            // The JVM's PBEKeySpec feeds the password as UTF-8 for this algorithm; ASCII keeps it unambiguous.
            val expected = factory.generateSecret(PBEKeySpec(password.toCharArray(), salt, rounds, bits)).encoded
            assertEquals(Portable.hex(expected), Portable.hex(Pbkdf2.hmacSha256(password.encodeToByteArray(), salt, rounds, bits / 8)))
        }
    }

    @Test
    fun `PBKDF2 with passwords longer than a SHA-256 block matches the JVM`() {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val salt = "telly salt 16 by".encodeToByteArray()
        for (n in listOf(63, 64, 65, 200, 1000)) {
            val password = String(CharArray(n) { 'a' + it % 26 })
            val expected = factory.generateSecret(PBEKeySpec(password.toCharArray(), salt, 500, 256)).encoded
            assertEquals(Portable.hex(expected), Portable.hex(Pbkdf2.hmacSha256(password.encodeToByteArray(), salt, 500, 32)), "$n")
        }
    }

    @Test
    fun `a 1024 code point passphrase round trips`() {
        val p = "كلمة سر 😀 ".repeat(102) + "كلمة" // 1024 code points, 1126 chars, 1946 UTF-8 bytes
        assertEquals(1024, Backup.passphraseLength(p))
        val opened = Backup.open(Backup.seal(everyFile, p, "1", 0, quick), p, quick)
        assertEquals(everyFile.size, opened.files.size)
    }

    @Test
    fun `PBKDF2 with 600000 rounds takes this long on the JVM`() {
        val start = System.nanoTime()
        Pbkdf2.hmacSha256(pass.encodeToByteArray(), ByteArray(16), Backup.ITERATIONS, 32)
        println("PBKDF2-HMAC-SHA256, ${Backup.ITERATIONS} rounds: ${(System.nanoTime() - start) / 1_000_000} ms")
    }

    // ---- AES-GCM ----

    @Test
    fun `AES-GCM matches the GCM spec's test case 16`() {
        val key = unhex("feffe9928665731c6d6a8f9467308308feffe9928665731c6d6a8f9467308308")
        val nonce = unhex("cafebabefacedbaddecaf888")
        val aad = unhex("feedfacedeadbeeffeedfacedeadbeefabaddad2")
        val plain = unhex(
            "d9313225f88406e5a55909c5aff5269a86a7a9531534f7da2e4c303d8a318a72" +
                "1c3c0c95956809532fcf0e2449a6b525b16aedf5aa0de657ba637b39",
        )
        val expected = "522dc1f099567d07f47f37a32a84427d643a8cdcbfe5c0c97598a2bd2555d1aa" +
            "8cb08e48590dbb3da7b08b1056828838c5f61e6393ba7a0abcc9f662" + "76fc6ece0f4e1768cddf8853bb2d551b"
        assertEquals(expected, Portable.hex(BackupCrypto.aesGcmSeal(key, nonce, aad, plain)))
        assertContentEquals(plain, BackupCrypto.aesGcmOpen(key, nonce, aad, unhex(expected)))
    }

    @Test
    fun `AES-GCM matches the JVM's Cipher and refuses a changed tag or aad`() {
        val random = Random(11)
        repeat(20) {
            val key = random.nextBytes(32)
            val nonce = random.nextBytes(12)
            val aad = random.nextBytes(random.nextInt(0, 60))
            val plain = random.nextBytes(random.nextInt(0, 300))
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(aad)
            val expected = cipher.doFinal(plain)
            val sealed = BackupCrypto.aesGcmSeal(key, nonce, aad, plain)
            assertContentEquals(expected, sealed)
            assertContentEquals(plain, BackupCrypto.aesGcmOpen(key, nonce, aad, sealed))
            val bad = sealed.copyOf(); bad[bad.size - 1] = (bad.last().toInt() xor 1).toByte()
            assertNull(BackupCrypto.aesGcmOpen(key, nonce, aad, bad))
            assertNull(BackupCrypto.aesGcmOpen(key, nonce, aad + 0, sealed))
        }
    }

    @Test
    fun `random bytes are random`() {
        assertEquals(16, BackupCrypto.randomBytes(16).size)
        assertFalse(BackupCrypto.randomBytes(16).contentEquals(BackupCrypto.randomBytes(16)))
    }

    // ---- The file ----

    @Test
    fun `every file comes back as it went in`() {
        val bytes = Backup.seal(everyFile, pass, "1.4.0", 1_764_000_000_000, quick)
        val opened = Backup.open(bytes, pass, quick)
        assertEquals(BackupInfo(1, "1.4.0", 1_764_000_000_000), opened.info)
        assertEquals(Backup.FILES, opened.files.keys.toList())
        for ((name, data) in everyFile) assertContentEquals(data, opened.files[name], name)
    }

    @Test
    fun `the real settings round trip`() {
        val bytes = Backup.seal(everyFile, pass, "1.4.0", 5)
        assertEquals(Backup.ITERATIONS.toLong(), Backup.Header.decode(bytes).iterations)
        val opened = Backup.open(bytes, pass)
        for ((name, data) in everyFile) assertContentEquals(data, opened.files[name], name)
    }

    @Test
    fun `a file missing at export is absent`() {
        val some = mapOf("channels.json" to "{}".encodeToByteArray(), "secrets.json" to ByteArray(0))
        val opened = Backup.open(Backup.seal(some, pass, "1", 0, quick), pass, quick)
        assertEquals(listOf("channels.json", "secrets.json"), opened.files.keys.toList())
        assertEquals(0, opened.files.getValue("secrets.json").size)
        assertTrue(Backup.open(Backup.seal(emptyMap(), pass, "1", 0, quick), pass, quick).files.isEmpty())
    }

    @Test
    fun `unknown file names in the manifest are ignored`() {
        val manifest = """{"format":1,"appVersion":"2.0","createdAt":9,"future":true,""" +
            """"files":{"channels.json":"e30=","../../etc/passwd":"e30=","favourites.json":"e30="}}"""
        val bytes = Backup.sealPlaintext(manifest.encodeToByteArray(), pass, quick)
        val opened = Backup.open(bytes, pass, quick)
        assertEquals(listOf("channels.json"), opened.files.keys.toList())
        assertEquals("{}", opened.files.getValue("channels.json").decodeToString())
        assertEquals(BackupInfo(1, "2.0", 9), opened.info)
    }

    @Test
    fun `a manifest format other than the header's is damage`() {
        for (format in listOf(0, 2, -1)) {
            val bytes = Backup.sealPlaintext("""{"format":$format,"files":{}}""".encodeToByteArray(), pass, quick)
            assertFailsWith<BackupError.WrongPassphraseOrDamaged>("$format") { Backup.open(bytes, pass, quick) }
        }
        val missing = Backup.sealPlaintext("""{"files":{}}""".encodeToByteArray(), pass, quick)
        assertFailsWith<BackupError.WrongPassphraseOrDamaged> { Backup.open(missing, pass, quick) }
    }

    @Test
    fun `a manifest that is not JSON is damage`() {
        val bytes = Backup.sealPlaintext("not json".encodeToByteArray(), pass, quick)
        assertFailsWith<BackupError.WrongPassphraseOrDamaged> { Backup.open(bytes, pass, quick) }
        val badBase64 = Backup.sealPlaintext("""{"format":1,"files":{"channels.json":"%%%"}}""".encodeToByteArray(), pass, quick)
        assertFailsWith<BackupError.WrongPassphraseOrDamaged> { Backup.open(badBase64, pass, quick) }
    }

    @Test
    fun `a wrong passphrase is refused`() {
        val bytes = Backup.seal(everyFile, pass, "1", 0, quick)
        for (wrong in listOf("correct horse battery ", "Correct horse battery", "correct horse batter", "")) {
            assertFailsWith<BackupError.WrongPassphraseOrDamaged>(wrong) { Backup.open(bytes, wrong, quick) }
        }
    }

    @Test
    fun `changing any single byte is caught`() {
        val bytes = Backup.seal(mapOf("settings.json" to "{}".encodeToByteArray()), pass, "1", 0, quick)
        for (i in bytes.indices) {
            for (flip in intArrayOf(0x01, 0x80)) {
                val changed = bytes.copyOf()
                changed[i] = (changed[i].toInt() xor flip).toByte()
                if (i >= HEADER_BYTES) {
                    // Ciphertext and tag: only the tag check can catch it.
                    assertFailsWith<BackupError.WrongPassphraseOrDamaged>("byte $i xor $flip") { Backup.open(changed, pass, quick) }
                } else {
                    try {
                        val opened = Backup.open(changed, pass, quick)
                        fail("byte $i xor $flip opened: ${opened.files.keys}")
                    } catch (e: BackupError) {
                        // In the header any refusal will do (not a backup, newer, damaged); a wrong result would not.
                    }
                }
            }
        }
    }

    @Test
    fun `a truncated file is refused`() {
        val bytes = Backup.seal(mapOf("settings.json" to "{}".encodeToByteArray()), pass, "1", 0, quick)
        for (n in 0 until bytes.size) {
            assertFailsWith<BackupError>("cut to $n") { Backup.open(bytes.copyOf(n), pass, quick) }
        }
        assertFailsWith<BackupError>("one byte more") { Backup.open(bytes + 0, pass, quick) }
    }

    @Test
    fun `passphrases of 10 code points are accepted`() {
        for (p in listOf("0123456789", "كلمة سر طو", "😀".repeat(10), "  a b c d ")) {
            val bytes = Backup.seal(everyFile, p, "1", 0, quick)
            assertEquals(everyFile.size, Backup.open(bytes, p, quick).files.size, p)
        }
        assertFailsWith<BackupError.TooShortPassphrase> { Backup.seal(everyFile, "😀".repeat(9), "1", 0) }
    }

    @Test
    fun `two seals of the same files differ`() {
        val a = Backup.seal(everyFile, pass, "1", 0, quick)
        val b = Backup.seal(everyFile, pass, "1", 0, quick)
        assertFalse(a.contentEquals(b))
        val ha = Backup.Header.decode(a); val hb = Backup.Header.decode(b)
        assertFalse(ha.salt.contentEquals(hb.salt))
        assertFalse(ha.nonce.contentEquals(hb.nonce))
    }

    /**
     * One backup made with a fixed salt and nonce, kept as hex. If this fails, the format changed:
     * a new format number and an ADR, never an edit of the hex.
     */
    @Test
    fun `a known backup still opens and is still written the same way`() {
        val fixed = Backup.Params(random = { n -> ByteArray(n) { (if (n == 16) it else 0xA0 + it).toByte() } })
        val files = mapOf(
            "channels.json" to """{"channels":[{"number":1,"name":"قناة"}]}""".encodeToByteArray(),
            "secrets.json" to """{"pin":"1234"}""".encodeToByteArray(),
        )
        val sealed = Backup.seal(files, "telly backup 1", "1.4.0", 1_764_547_200_000, fixed)
        assertEquals(KNOWN, Portable.hex(sealed))
        val opened = Backup.open(unhex(KNOWN), "telly backup 1")
        assertEquals(BackupInfo(1, "1.4.0", 1_764_547_200_000), opened.info)
        assertEquals("""{"pin":"1234"}""", opened.files.getValue("secrets.json").decodeToString())
    }

    private companion object {
        const val HEADER_BYTES = 43

        const val KNOWN =
            "54454c4c5942414b0101000927c010000102030405060708090a0b0c0d0e0fa0a1a2a3a4a5a6a7a8a9aaab4b3b159650" +
            "2fb942605d855e464f520ef2eb76d00713ec22d4cb3252826f4e7db9893fef600ae6fdf1c32071ebbecd3f2fd80dd362" +
            "8b7db396eb8342e8a9767385a3a5293b940f8afa169e41f515b3b2a8cceed61d4fa848fc2bff1286686160f568f91005" +
            "0f05da3194b1d95fc6e721094ba898b0f6b502661e6a4bb7fb9ab0f726e41238b3e952ce9ffdcc91444f5fbf6c81b3ba" +
            "49fddf210c7a8a9eb6892e639541fa18c9a0325c7c38ecaea8092140cd4d45ef55b783bbd0eac360074568f9f6ab6d50" +
            "59f62160eb"
    }
}
