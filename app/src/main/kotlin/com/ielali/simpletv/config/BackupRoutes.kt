package com.ielali.simpletv.config

import com.ielali.simpletv.data.BackedUpFile
import com.ielali.simpletv.data.Backup
import com.ielali.simpletv.data.BackupError
import com.ielali.simpletv.data.ChannelList
import com.ielali.simpletv.data.OpenedBackup
import com.ielali.simpletv.data.ProviderList
import com.ielali.simpletv.data.SecretsStore
import com.ielali.simpletv.data.SourceType
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.decodeURLPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Export and import on the page (ADR-033, ADR-037).
 *
 * - `POST /api/backup/export` `{"passphrase","confirm"}`: the household's files ([files]) sealed with
 *   the passphrase, as `telly-YYYY-MM-DD.tellybackup` (the TV's date). Refused (403) while no PIN is
 *   set: the file carries the subscriptions' passwords, and only the household may take them away.
 * - `POST /api/backup/inspect`: the file as the raw body, the passphrase percent-encoded (UTF-8) in
 *   `X-Telly-Passphrase`. Read up to [Backup.MAX_FILE_BYTES] and no further (413 beyond). Opens it
 *   and answers a [Summary] of counts only, never a password, key or address; the opened files wait
 *   in memory under a one-time token for [PENDING_MS]. One pending import at a time.
 * - `POST /api/backup/apply` `{"token"}`: replaces each file the backup has (one it lacks is left as
 *   it is), each written whole and read at once by the store that owns it ([BackedUpFile.restore]).
 *   A changed PIN signs every page out.
 *
 * Sign-in is the PIN gate's ([pinGate]): with a PIN set, every route needs the session; with none (a
 * fresh install, as when moving to the release key), inspect and apply are as open as the rest of the page.
 */
class BackupRoutes(
    private val files: List<BackedUpFile>,
    private val pin: () -> String?,
    private val auth: PinAuth,
    private val appVersion: () -> String,
    /** Wraps the writing of an import, so the app can compare before and after and refresh what follows from it. */
    private val restoring: suspend (names: Set<String>, write: suspend () -> Unit) -> Unit = { _, write -> write() },
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: TimeZone = TimeZone.getDefault(),
    private val random: SecureRandom = SecureRandom(),
) {
    @Serializable data class ExportRequest(val passphrase: String = "", val confirm: String = "")

    @Serializable data class ApplyRequest(val token: String = "")

    /** The same shape as the page's other error answers ([ConfigServer.ErrorBody]). */
    @Serializable data class Problem(val error: String, val code: String? = null)

    /**
     * What a backup holds, for the page to show before "Replace". Counts only. [files]: the names it
     * carries; [expiresInSeconds]: how long [token] stays good.
     */
    @Serializable data class Summary(
        val token: String,
        val format: Int,
        val appVersion: String,
        val createdAt: Long,
        val files: List<String>,
        val channels: Int,
        val filmChannels: Int,
        val subscriptions: Int,
        val filmResumePoints: Int,
        val youtubeResumePoints: Int,
        val guideMatches: Int,
        val hasPin: Boolean,
        val expiresInSeconds: Int,
    )

    /** [signIn]: the backup set a new PIN, so the page signs in again with it. */
    @Serializable data class Applied(val ok: Boolean = true, val restored: List<String>, val signIn: Boolean)

    private class Pending(val token: String, val opened: OpenedBackup, val until: Long)

    private val lock = Any()
    private var pending: Pending? = null

    fun Route.install() {
        post("/api/backup/export") {
            if (pin().isNullOrEmpty()) return@post call.problem(HttpStatusCode.Forbidden, "Set a PIN first", "nopin")
            val req = call.receive<ExportRequest>()
            if (req.passphrase != req.confirm) {
                return@post call.problem(HttpStatusCode.BadRequest, "The two passphrases are not the same.", "mismatch")
            }
            val now = clock()
            val contents = LinkedHashMap<String, ByteArray>()
            for (slot in files) if (slot.name in Backup.FILES) slot.snapshot()?.let { contents[slot.name] = it }
            val sealed = try {
                // PBKDF2 takes a moment on the TV: never on the thread that serves requests.
                withContext(Dispatchers.Default) { Backup.seal(contents, req.passphrase, appVersion(), now) }
            } catch (e: BackupError) {
                return@post call.problem(statusOf(e), messageOf(e), codeOf(e))
            }
            call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"${fileName(now)}\"")
            call.respondBytes(sealed, ContentType.Application.OctetStream)
        }

        post("/api/backup/inspect") {
            val passphrase = call.request.headers[PASSPHRASE_HEADER]?.let { runCatching { it.decodeURLPart() }.getOrNull() }
            val stated = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
            if (stated != null && stated > Backup.MAX_FILE_BYTES) return@post call.tooLarge()
            val bytes = readCapped(call.receiveChannel(), Backup.MAX_FILE_BYTES) ?: return@post call.tooLarge()
            if (passphrase.isNullOrEmpty()) return@post call.problem(HttpStatusCode.BadRequest, "Type the passphrase the backup was made with.", "passphrase")
            val opened = try {
                withContext(Dispatchers.Default) { Backup.open(bytes, passphrase) }
            } catch (e: BackupError) {
                return@post call.problem(statusOf(e), messageOf(e), codeOf(e))
            }
            val token = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
            synchronized(lock) { pending = Pending(token, opened, clock() + PENDING_MS) }
            call.respond(summaryOf(opened, token))
        }

        post("/api/backup/apply") {
            val token = call.receive<ApplyRequest>().token
            val p = synchronized(lock) {
                pending?.takeIf { it.token == token && token.isNotEmpty() && clock() <= it.until }?.also { pending = null }
            } ?: return@post call.problem(HttpStatusCode.BadRequest, "This check has run out. Check the file again.", "expired")
            val names = p.opened.files.keys
            val pinBefore = pin().orEmpty()
            try {
                restoring(names) {
                    for (slot in files) p.opened.files[slot.name]?.let { slot.restore(it) }
                }
            } catch (e: Exception) {
                return@post call.problem(HttpStatusCode.InternalServerError, "The TV could not save all of the backup. Check the file again.", "write")
            }
            val pinAfter = pin().orEmpty()
            val pinChanged = pinAfter != pinBefore
            if (pinChanged) auth.reset()
            call.respond(Applied(restored = names.toList(), signIn = pinChanged && pinAfter.isNotEmpty()))
        }
    }

    private fun fileName(now: Long): String =
        "telly-" + SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = zone }.format(Date(now)) + ".tellybackup"

    private suspend fun ApplicationCall.problem(status: HttpStatusCode, message: String, code: String? = null) =
        respond(status, Problem(message, code))

    private suspend fun ApplicationCall.tooLarge() =
        problem(HttpStatusCode.PayloadTooLarge, messageOf(BackupError.TooLarge(Backup.MAX_FILE_BYTES)), "large")

    companion object {
        const val PASSPHRASE_HEADER = "X-Telly-Passphrase"

        /** How long a checked backup waits for "Replace". */
        const val PENDING_MS = 5 * 60_000L

        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        /**
         * All of [body] when it is at most [max] bytes, null as soon as it is longer: it never holds
         * more than [max] bytes and a buffer, however much is sent.
         */
        suspend fun readCapped(body: ByteReadChannel, max: Int): ByteArray? {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = body.readAvailable(buf, 0, buf.size)
                if (n < 0) break
                if (out.size().toLong() + n > max) {
                    body.cancel(null)
                    return null
                }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        private fun statusOf(e: BackupError) = if (e is BackupError.TooLarge) HttpStatusCode.PayloadTooLarge else HttpStatusCode.BadRequest

        /** The page's words for each [BackupError]. */
        fun messageOf(e: BackupError): String = when (e) {
            is BackupError.TooShortPassphrase -> "The passphrase needs at least ${e.minimum} characters."
            is BackupError.BlankPassphrase -> "The passphrase cannot be only spaces."
            is BackupError.TooLongPassphrase -> "The passphrase can have at most ${e.maximum} characters."
            is BackupError.MalformedPassphrase -> "The passphrase has a character that cannot be saved. Try other characters."
            is BackupError.TooLarge -> "This file is too big to be a Telly backup."
            is BackupError.NotABackup -> "This file is not a Telly backup."
            is BackupError.NewerFormat -> "Made by a newer Telly: update this TV first."
            is BackupError.WrongPassphraseOrDamaged -> "Wrong passphrase, or the file is damaged."
        }

        private fun codeOf(e: BackupError): String = when (e) {
            is BackupError.TooShortPassphrase, is BackupError.BlankPassphrase,
            is BackupError.TooLongPassphrase, is BackupError.MalformedPassphrase -> "passphrase"
            is BackupError.TooLarge -> "large"
            is BackupError.NotABackup -> "notbackup"
            is BackupError.NewerFormat -> "newer"
            is BackupError.WrongPassphraseOrDamaged -> "wrong"
        }

        /** Counts of what [opened] holds. Each file is read leniently: one it cannot read counts as empty. */
        fun summaryOf(opened: OpenedBackup, token: String): Summary {
            fun text(name: String) = opened.files[name]?.decodeToString()
            fun objectSize(name: String, field: String? = null): Int = text(name)?.let { t ->
                runCatching {
                    val o = json.parseToJsonElement(t).jsonObject
                    (if (field == null) o else (o[field] as? JsonObject) ?: JsonObject(emptyMap())).size
                }.getOrNull()
            } ?: 0
            val lineup = text("channels.json")?.let { runCatching { json.decodeFromString(ChannelList.serializer(), it) }.getOrNull() }
            val subs = text("providers.json")?.let { runCatching { json.decodeFromString(ProviderList.serializer(), it) }.getOrNull() }
            val secrets = text("secrets.json")?.let { runCatching { json.decodeFromString(SecretsStore.Secrets.serializer(), it) }.getOrNull() }
            return Summary(
                token = token,
                format = opened.info.format,
                appVersion = opened.info.appVersion,
                createdAt = opened.info.createdAtMillis,
                files = opened.files.keys.toList(),
                channels = lineup?.channels?.size ?: 0,
                filmChannels = lineup?.channels?.count { it.type == SourceType.FILMS || it.type == SourceType.SERIES } ?: 0,
                subscriptions = subs?.providers?.size ?: 0,
                filmResumePoints = objectSize("queue_progress.json", "byChannel"),
                youtubeResumePoints = objectSize("youtube_playlists.json"),
                guideMatches = objectSize("guide/overrides.json"),
                hasPin = !secrets?.pin.isNullOrEmpty(),
                expiresInSeconds = (PENDING_MS / 1000).toInt(),
            )
        }
    }
}
