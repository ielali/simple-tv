package com.ielali.simpletv.data

import kotlin.io.encoding.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The encrypted backup file (ADR-037): what the page's export downloads and its import reads back.
 * It holds the files ADR-033 lists, by name, sealed with a passphrase typed at export.
 *
 * Layout, byte for byte:
 * - `TELLYBAK` (8 ASCII bytes), the format version (1 byte, 1), the KDF (1 byte, 1 = PBKDF2-HMAC-SHA256),
 *   its iteration count (4 bytes, big-endian), the salt's length (1 byte) and the salt, the nonce (12 bytes);
 * - then AES-256-GCM over a UTF-8 JSON manifest, with the 16-byte tag at the end. The header above is
 *   the additional authenticated data, so a changed count or version fails like a changed byte.
 *
 * The manifest is `{"format":1,"appVersion":"…","createdAt":<millis>,"files":{"channels.json":"<base64>",…}}`.
 */
object Backup {

    /** The format this code writes. It reads this one and every older one. */
    const val FORMAT = 1

    /**
     * What a backup holds, relative to the app's files directory (ADR-033). Caches (catalogs, guide
     * listings, logos, `youtube_account.json`, `preview_checks.json`, the guard's screen reference)
     * stay out: they are rebuilt from the provider or the TV.
     */
    val FILES: List<String> = listOf(
        "channels.json",
        "providers.json",
        "settings.json",
        "queue_progress.json",
        // From M5: an older Telly skips it, and a backup without it leaves the TV's own.
        "watch_progress.json",
        "youtube_playlists.json",
        "secrets.json",
        "guide/overrides.json",
    )

    /** At least this many characters (Unicode code points, not trimmed) in a passphrase. */
    const val MIN_PASSPHRASE_LENGTH = 10

    /** At most this many characters (code points) in a passphrase, so a pasted book cannot slow the key derivation. */
    const val MAX_PASSPHRASE_LENGTH = 1024

    /**
     * The largest backup file written or read: 16 MiB. Real ones are far smaller (a lineup of a few
     * thousand channels is a few hundred KB); slice 4 caps the upload with it before buffering.
     */
    const val MAX_FILE_BYTES = 16 * 1024 * 1024

    /** PBKDF2-HMAC-SHA256 rounds written at export: OWASP's 2023 figure. */
    const val ITERATIONS = 600_000

    /** Counts a file may ask for; anything else is refused before deriving a key, so a doctored file cannot stall the TV. */
    val ALLOWED_ITERATIONS: IntRange = 100_000..2_000_000

    /**
     * The backup of [files] (name to contents; names outside [FILES] are a caller's mistake), sealed
     * with [passphrase]. Throws [BackupError.TooShortPassphrase] under [MIN_PASSPHRASE_LENGTH], and
     * [BackupError.BlankPassphrase] when it is only spaces or other whitespace.
     */
    fun seal(files: Map<String, ByteArray>, passphrase: String, appVersion: String, createdAtMillis: Long): ByteArray =
        seal(files, passphrase, appVersion, createdAtMillis, Params())

    /**
     * The manifest and the [FILES] found in [bytes]. File names it does not know (from a newer Telly)
     * are left out; a file the backup lacks is simply absent. Throws a [BackupError].
     */
    fun open(bytes: ByteArray, passphrase: String): OpenedBackup = open(bytes, passphrase, Params())

    /** [passphrase]'s length as people count it: code points, so an emoji or a surrogate pair is one. */
    fun passphraseLength(passphrase: String): Int {
        var n = 0
        var i = 0
        while (i < passphrase.length) {
            val pair = passphrase[i].isHighSurrogate() && i + 1 < passphrase.length && passphrase[i + 1].isLowSurrogate()
            i += if (pair) 2 else 1
            n++
        }
        return n
    }

    /** False when [s] has an unpaired UTF-16 surrogate, which UTF-8 cannot encode (it would become `?`). */
    internal fun isWellFormed(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c.isHighSurrogate() -> if (i + 1 < s.length && s[i + 1].isLowSurrogate()) i++ else return false
                c.isLowSurrogate() -> return false
            }
            i++
        }
        return true
    }

    // ---- Below: the format itself, with its randomness and key derivation open to tests. ----

    internal const val MAGIC = "TELLYBAK"
    internal const val KDF_PBKDF2_SHA256: Int = 1
    internal const val SALT_BYTES = 16
    internal const val NONCE_BYTES = 12
    internal const val TAG_BYTES = 16
    internal const val KEY_BYTES = 32

    /** Format 1's header: magic, version, KDF, count, salt length, a 16-byte salt and the nonce. */
    internal const val HEADER_BYTES = 8 + 1 + 1 + 4 + 1 + SALT_BYTES + NONCE_BYTES

    internal class Params(
        val iterations: Int = ITERATIONS,
        val allowedIterations: IntRange = ALLOWED_ITERATIONS,
        val random: (Int) -> ByteArray = BackupCrypto::randomBytes,
        val derive: (password: ByteArray, salt: ByteArray, iterations: Int) -> ByteArray =
            { p, s, c -> Pbkdf2.hmacSha256(p, s, c, KEY_BYTES) },
    )

    /** The plain part at the front of the file, which is also the GCM additional data. */
    internal class Header(
        val version: Int,
        val kdf: Int,
        val iterations: Long,
        val salt: ByteArray,
        val nonce: ByteArray,
    ) {
        val size: Int get() = MAGIC.length + 1 + 1 + 4 + 1 + salt.size + nonce.size

        fun encode(): ByteArray {
            val out = ByteArray(size)
            var p = 0
            for (c in MAGIC) out[p++] = c.code.toByte()
            out[p++] = version.toByte()
            out[p++] = kdf.toByte()
            for (shift in intArrayOf(24, 16, 8, 0)) out[p++] = (iterations ushr shift).toByte()
            out[p++] = salt.size.toByte()
            salt.copyInto(out, p); p += salt.size
            nonce.copyInto(out, p)
            return out
        }

        companion object {
            /** The header at the start of [bytes]; throws the [BackupError] a reader should see. */
            fun decode(bytes: ByteArray): Header {
                if (bytes.size < MAGIC.length || MAGIC.indices.any { bytes[it] != MAGIC[it].code.toByte() }) {
                    throw BackupError.NotABackup()
                }
                var p = MAGIC.length
                fun byte(): Int = if (p < bytes.size) bytes[p++].toInt() and 0xFF else throw BackupError.WrongPassphraseOrDamaged()
                val version = byte()
                if (version > FORMAT) throw BackupError.NewerFormat(version)
                if (version < 1) throw BackupError.WrongPassphraseOrDamaged()
                val kdf = byte()
                var iterations = 0L
                repeat(4) { iterations = (iterations shl 8) or byte().toLong() }
                val saltSize = byte()
                if (p + saltSize + NONCE_BYTES > bytes.size) throw BackupError.WrongPassphraseOrDamaged()
                val salt = bytes.copyOfRange(p, p + saltSize); p += saltSize
                val nonce = bytes.copyOfRange(p, p + NONCE_BYTES)
                return Header(version, kdf, iterations, salt, nonce)
            }
        }
    }

    @Serializable
    internal class Manifest(
        val format: Int = 0,
        val appVersion: String = "",
        val createdAt: Long = 0,
        val files: Map<String, String> = emptyMap(),
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    internal fun seal(
        files: Map<String, ByteArray>,
        passphrase: String,
        appVersion: String,
        createdAtMillis: Long,
        params: Params,
    ): ByteArray {
        val unknown = files.keys - FILES.toSet()
        require(unknown.isEmpty()) { "Not backup files: $unknown" }
        // In FILES order, so the same files always make the same manifest.
        val encoded = FILES.filter { it in files }.associateWith { Base64.encode(files.getValue(it)) }
        val manifest = Manifest(FORMAT, appVersion, createdAtMillis, encoded)
        return sealPlaintext(json.encodeToString(Manifest.serializer(), manifest).encodeToByteArray(), passphrase, params)
    }

    /** Seals any manifest text; tests use it to write manifests this version would not. */
    internal fun sealPlaintext(plaintext: ByteArray, passphrase: String, params: Params): ByteArray {
        if (!isWellFormed(passphrase)) throw BackupError.MalformedPassphrase()
        val length = passphraseLength(passphrase)
        if (length < MIN_PASSPHRASE_LENGTH) throw BackupError.TooShortPassphrase(MIN_PASSPHRASE_LENGTH)
        if (length > MAX_PASSPHRASE_LENGTH) throw BackupError.TooLongPassphrase(MAX_PASSPHRASE_LENGTH)
        if (passphrase.all { it.isWhitespace() }) throw BackupError.BlankPassphrase()
        if (HEADER_BYTES.toLong() + plaintext.size + TAG_BYTES > MAX_FILE_BYTES) throw BackupError.TooLarge(MAX_FILE_BYTES)
        val salt = params.random(SALT_BYTES)
        val nonce = params.random(NONCE_BYTES)
        val header = Header(FORMAT, KDF_PBKDF2_SHA256, params.iterations.toLong(), salt, nonce).encode()
        val key = params.derive(passphrase.encodeToByteArray(), salt, params.iterations)
        return header + BackupCrypto.aesGcmSeal(key, nonce, header, plaintext)
    }

    internal fun open(bytes: ByteArray, passphrase: String, params: Params): OpenedBackup {
        if (bytes.size > MAX_FILE_BYTES) throw BackupError.TooLarge(MAX_FILE_BYTES)
        val header = Header.decode(bytes)
        if (header.kdf != KDF_PBKDF2_SHA256) throw BackupError.WrongPassphraseOrDamaged()
        if (header.iterations !in params.allowedIterations.first.toLong()..params.allowedIterations.last.toLong()) {
            throw BackupError.WrongPassphraseOrDamaged()
        }
        if (header.salt.size != SALT_BYTES || bytes.size < header.size + TAG_BYTES) throw BackupError.WrongPassphraseOrDamaged()
        // A passphrase seal would refuse cannot have made this file; no need to derive a key to say so.
        if (!isWellFormed(passphrase) || passphraseLength(passphrase) > MAX_PASSPHRASE_LENGTH) {
            throw BackupError.WrongPassphraseOrDamaged()
        }
        val aad = bytes.copyOfRange(0, header.size)
        val key = params.derive(passphrase.encodeToByteArray(), header.salt, header.iterations.toInt())
        val plaintext = BackupCrypto.aesGcmOpen(key, header.nonce, aad, bytes.copyOfRange(header.size, bytes.size))
            ?: throw BackupError.WrongPassphraseOrDamaged()
        // Authenticated from here: a failure below is a writer's bug, reported as damage all the same.
        val manifest = try {
            json.decodeFromString(Manifest.serializer(), plaintext.decodeToString())
        } catch (e: Exception) {
            throw BackupError.WrongPassphraseOrDamaged()
        }
        // The manifest repeats the header's version; anything else is a writer's bug.
        if (manifest.format != header.version) throw BackupError.WrongPassphraseOrDamaged()
        val files = LinkedHashMap<String, ByteArray>()
        for (name in FILES) {
            val data = manifest.files[name] ?: continue
            files[name] = try { Base64.decode(data) } catch (e: IllegalArgumentException) { throw BackupError.WrongPassphraseOrDamaged() }
        }
        return OpenedBackup(BackupInfo(manifest.format, manifest.appVersion, manifest.createdAt), files)
    }
}

/** What a backup says about itself. */
data class BackupInfo(val format: Int, val appVersion: String, val createdAtMillis: Long)

/** An opened backup: its [info] and the [Backup.FILES] it holds, by name, in that order. */
class OpenedBackup(val info: BackupInfo, val files: Map<String, ByteArray>)

/** Why a backup could not be written or read. Each maps to one message on the page. */
sealed class BackupError(message: String) : Exception(message) {
    /** The passphrase has fewer than [minimum] characters. */
    class TooShortPassphrase(val minimum: Int) : BackupError("The passphrase needs at least $minimum characters")

    /** The passphrase is only spaces or other whitespace, however long. */
    class BlankPassphrase : BackupError("The passphrase cannot be only spaces")

    /** The passphrase has more than [maximum] characters. */
    class TooLongPassphrase(val maximum: Int) : BackupError("The passphrase can have at most $maximum characters")

    /** The passphrase has a broken character (an unpaired UTF-16 surrogate), which has no UTF-8 form. */
    class MalformedPassphrase : BackupError("The passphrase has a character that cannot be stored")

    /** The file is over [Backup.MAX_FILE_BYTES]: too big to write, or too big to be a Telly backup. */
    class TooLarge(val maximum: Int) : BackupError("A backup can be at most ${maximum / (1024 * 1024)} MB")

    /** Not a Telly backup at all: the file does not start with `TELLYBAK`. */
    class NotABackup : BackupError("Not a Telly backup")

    /** Written by a newer Telly, in a format this one cannot read. */
    class NewerFormat(val version: Int) : BackupError("Made by a newer Telly (format $version)")

    /** The passphrase is wrong or the file was changed or cut short; GCM cannot tell which. */
    class WrongPassphraseOrDamaged : BackupError("Wrong passphrase, or the file is damaged")
}
