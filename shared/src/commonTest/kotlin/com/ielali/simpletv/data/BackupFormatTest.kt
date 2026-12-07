package com.ielali.simpletv.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The backup format's crypto-free half (ADR-037): header rules, passphrase length and PBKDF2 over the
 * platform HMAC. Runs on Android and Apple; sealing and opening, which need AES-GCM, are in
 * `BackupTest` on Android.
 */
class BackupFormatTest {

    private fun header(
        version: Int = 1,
        kdf: Int = 1,
        iterations: Long = 600_000,
        salt: ByteArray = ByteArray(16) { it.toByte() },
        nonce: ByteArray = ByteArray(12) { (0xA0 + it).toByte() },
    ) = Backup.Header(version, kdf, iterations, salt, nonce).encode()

    /** A file whose header passes, followed by a fake ciphertext and tag. */
    private fun file(head: ByteArray = header()) = head + ByteArray(40) { 7 }

    /** Fails the test if a key is derived: the header alone must refuse the file. */
    private val noDerive = Backup.Params(derive = { _, _, _ -> fail("derived a key") })

    private fun open(bytes: ByteArray) = Backup.open(bytes, "a long passphrase", noDerive)

    @Test
    fun `the header is laid out byte for byte`() {
        val h = header(iterations = 600_000)
        assertEquals(43, h.size)
        assertEquals("TELLYBAK", h.copyOfRange(0, 8).decodeToString())
        assertEquals(1, h[8].toInt())
        assertEquals(1, h[9].toInt())
        assertEquals("000927c0", Portable.hex(h.copyOfRange(10, 14)))
        assertEquals(16, h[14].toInt())
        assertEquals(Portable.hex(ByteArray(16) { it.toByte() }), Portable.hex(h.copyOfRange(15, 31)))
        assertEquals(Portable.hex(ByteArray(12) { (0xA0 + it).toByte() }), Portable.hex(h.copyOfRange(31, 43)))
    }

    @Test
    fun `the header reads back as written`() {
        val h = Backup.Header.decode(header(iterations = 0xFFFFFFFFL))
        assertEquals(1, h.version)
        assertEquals(0xFFFFFFFFL, h.iterations)
        assertEquals(16, h.salt.size)
        assertEquals(12, h.nonce.size)
    }

    @Test
    fun `a file without the magic is not a backup`() {
        assertFailsWith<BackupError.NotABackup> { open(ByteArray(0)) }
        assertFailsWith<BackupError.NotABackup> { open("TELLY".encodeToByteArray()) }
        assertFailsWith<BackupError.NotABackup> { open("{\"channels\":[]}".encodeToByteArray() + ByteArray(80)) }
        val wrong = file(); wrong[0] = 't'.code.toByte()
        assertFailsWith<BackupError.NotABackup> { open(wrong) }
    }

    @Test
    fun `a newer format is refused by its number`() {
        val e = assertFailsWith<BackupError.NewerFormat> { open(file(header(version = 2))) }
        assertEquals(2, e.version)
        assertFailsWith<BackupError.NewerFormat> { open(file(header(version = 255))) }
    }

    @Test
    fun `a broken header is damage`() {
        assertFailsWith<BackupError.WrongPassphraseOrDamaged> { open(file(header(version = 0))) }
        assertFailsWith<BackupError.WrongPassphraseOrDamaged> { open(file(header(kdf = 2))) }
        // Format 1's salt is exactly 16 bytes, so its header is exactly 43.
        for (n in listOf(0, 4, 15, 17, 32, 255)) {
            assertFailsWith<BackupError.WrongPassphraseOrDamaged>("salt $n") { open(file(header(salt = ByteArray(n)))) }
        }
        assertFailsWith<BackupError.WrongPassphraseOrDamaged> { open("TELLYBAK".encodeToByteArray() + byteArrayOf(1)) }
        // Header complete but no room for the tag.
        assertFailsWith<BackupError.WrongPassphraseOrDamaged> { open(header() + ByteArray(15)) }
        // Cut inside the salt or nonce.
        for (n in 9 until 43) {
            assertFailsWith<BackupError.WrongPassphraseOrDamaged>("cut at $n") { open(header().copyOf(n)) }
        }
    }

    @Test
    fun `iteration counts out of range are refused without deriving`() {
        for (count in listOf(0L, 1L, 99_999L, 2_000_001L, 10_000_000L, 0x7FFFFFFFL, 0xFFFFFFFFL)) {
            assertFailsWith<BackupError.WrongPassphraseOrDamaged>("$count") { open(file(header(iterations = count))) }
        }
    }

    @Test
    fun `iteration counts at the ends of the range are derived`() {
        class Derived : Exception()
        val params = Backup.Params(derive = { _, _, _ -> throw Derived() })
        for (count in listOf(100_000L, 600_000L, 2_000_000L)) {
            assertFailsWith<Derived>("$count") { Backup.open(file(header(iterations = count)), "a long passphrase", params) }
        }
        assertEquals(100_000..2_000_000, Backup.ALLOWED_ITERATIONS)
    }

    @Test
    fun `a blank passphrase is refused before anything random is drawn`() {
        val params = Backup.Params(random = { fail("drew random bytes") }, derive = { _, _, _ -> fail("derived a key") })
        for (p in listOf(" ".repeat(10), " \t\n ".repeat(4), "\u3000".repeat(10), "\u00A0".repeat(12))) {
            assertFailsWith<BackupError.BlankPassphrase>(p) { Backup.seal(emptyMap(), p, "1.0", 0, params) }
        }
        // Spaces count towards the length when there is something else too.
        assertEquals(10, Backup.passphraseLength(" abc  def "))
    }

    /** Draws nothing and derives nothing: every refusal below must come first. */
    private val untouched = Backup.Params(random = { fail("drew random bytes") }, derive = { _, _, _ -> fail("derived a key") })

    @Test
    fun `a file over the size cap is refused before anything else`() {
        assertEquals(16 * 1024 * 1024, Backup.MAX_FILE_BYTES)
        val big = file() + ByteArray(Backup.MAX_FILE_BYTES - file().size + 1)
        assertFailsWith<BackupError.TooLarge> { open(big) }
        // Not even the magic is read.
        assertFailsWith<BackupError.TooLarge> { open(ByteArray(Backup.MAX_FILE_BYTES + 1)) }
    }

    @Test
    fun `a backup that would pass the size cap is not sealed`() {
        // Base64 grows 3 bytes to 4, so 12 MiB of files is over 16 MiB sealed.
        val files = mapOf("channels.json" to ByteArray(12 * 1024 * 1024))
        assertFailsWith<BackupError.TooLarge> { Backup.seal(files, "a long passphrase", "1.0", 0, untouched) }
    }

    @Test
    fun `a passphrase over 1024 code points is refused`() {
        val long = "a".repeat(1025)
        val e = assertFailsWith<BackupError.TooLongPassphrase> { Backup.seal(emptyMap(), long, "1.0", 0, untouched) }
        assertEquals(1024, e.maximum)
        assertFailsWith<BackupError.TooLongPassphrase> { Backup.seal(emptyMap(), "😀".repeat(1025), "1.0", 0, untouched) }
        // Opening treats it as a wrong passphrase, without deriving.
        assertFailsWith<BackupError.WrongPassphraseOrDamaged> { Backup.open(file(), long, noDerive) }
    }

    @Test
    fun `a passphrase with an unpaired surrogate is refused`() {
        val broken = listOf("abcdefghij\uD83D", "\uDE00abcdefghij", "abcde\uDE00\uD83Dfghij", "abcdefghij\uD83Dk")
        for (p in broken) {
            assertFailsWith<BackupError.MalformedPassphrase>(p) { Backup.seal(emptyMap(), p, "1.0", 0, untouched) }
            assertFailsWith<BackupError.WrongPassphraseOrDamaged>(p) { Backup.open(file(), p, noDerive) }
        }
    }

    @Test
    fun `PBKDF2 hashes a password longer than 64 bytes once as HMAC would`() {
        // Python: hashlib.pbkdf2_hmac("sha256", b"a" * 65, b"salt", 2, 32), and with the password's SHA-256.
        val expected = "9f3e73a7a18ef815e92cfde43cccc37df2e505e2e62cad65b1ccd33521fc680d"
        assertEquals(expected, Portable.hex(Pbkdf2.hmacSha256("a".repeat(65).encodeToByteArray(), "salt".encodeToByteArray(), 2, 32)))
    }

    @Test
    fun `passphrases are counted in code points`() {
        assertEquals(0, Backup.passphraseLength(""))
        assertEquals(10, Backup.passphraseLength("abcdefghij"))
        assertEquals(10, Backup.passphraseLength("كلمة سر ط"+"و"))
        assertEquals(10, Backup.passphraseLength("😀".repeat(10)))
        assertEquals(20, "😀".repeat(10).length)
        assertEquals(3, Backup.passphraseLength("  a"))
    }

    @Test
    fun `a short passphrase is refused before anything random is drawn`() {
        val params = untouched
        for (p in listOf("", "123456789", "😀".repeat(9), "         ", "كلمةسرقصي")) {
            val e = assertFailsWith<BackupError.TooShortPassphrase>(p) {
                Backup.seal(emptyMap(), p, "1.0", 0, params)
            }
            assertEquals(10, e.minimum)
        }
    }

    @Test
    fun `only backup files can be sealed`() {
        assertFailsWith<IllegalArgumentException> {
            Backup.seal(mapOf("catalog/1.json" to ByteArray(1)), "a long passphrase", "1.0", 0, noDerive)
        }
    }

    @Test
    fun `the file list is the one ADR-033 names with M5s places`() {
        assertEquals(
            listOf(
                "channels.json", "providers.json", "settings.json", "queue_progress.json", "watch_progress.json",
                "youtube_playlists.json", "secrets.json", "guide/overrides.json",
            ),
            Backup.FILES,
        )
        for (cache in listOf("youtube_account.json", "preview_checks.json", "youtube_picker.json")) {
            assertTrue(cache !in Backup.FILES, cache)
        }
    }

    @Test
    fun `PBKDF2-HMAC-SHA256 matches RFC 7914 with one round`() {
        val dk = Pbkdf2.hmacSha256("passwd".encodeToByteArray(), "salt".encodeToByteArray(), 1, 64)
        assertEquals(
            "55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc" +
                "49ca9cccf179b645991664b39d77ef317c71b845b1e30bd509112041d3a19783",
            Portable.hex(dk),
        )
    }

    @Test
    fun `PBKDF2 gives any length asked for`() {
        val long = Pbkdf2.hmacSha256("passwd".encodeToByteArray(), "salt".encodeToByteArray(), 1, 64)
        val short = Pbkdf2.hmacSha256("passwd".encodeToByteArray(), "salt".encodeToByteArray(), 1, 20)
        assertEquals(Portable.hex(long.copyOf(20)), Portable.hex(short))
        assertEquals(32, Pbkdf2.hmacSha256("passwd".encodeToByteArray(), ByteArray(0), 3, 32).size)
    }

    @Test
    fun `PBKDF2 takes an empty password as HMAC does`() {
        // Python's hashlib.pbkdf2_hmac("sha256", b"", b"salt", 2, 32); opening with an empty passphrase must not crash.
        assertEquals(
            "62384466264daadc4144018c6bd864648272b34da8980d31521ffcce92ae003b",
            Portable.hex(Pbkdf2.hmacSha256(ByteArray(0), "salt".encodeToByteArray(), 2, 32)),
        )
    }
}
