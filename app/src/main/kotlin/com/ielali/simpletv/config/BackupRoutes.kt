package com.ielali.simpletv.config

import com.ielali.simpletv.data.BackedUpFile
import com.ielali.simpletv.data.Backup
import com.ielali.simpletv.data.BackupError
import com.ielali.simpletv.data.OpenedBackup
import com.ielali.simpletv.data.RestoreJournal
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
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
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
 *   set: the file carries the subscriptions' passwords. A passphrase over [MAX_EXPORT_PASSPHRASE]
 *   characters is refused, so it always fits the import's header.
 * - `POST /api/backup/inspect`: the file as the raw body, the passphrase percent-encoded (UTF-8) in
 *   [PASSPHRASE_HEADER]. Read up to [Backup.MAX_FILE_BYTES] and no further (413 beyond). Opened,
 *   checked and cleaned as each store would ([BackupContents]); answers a [Summary] of counts only
 *   and keeps the cleaned files in memory under a one-time token for [pendingMs]. One check at a time
 *   (409 while another runs), one pending import at a time, dropped when its time is up.
 * - `POST /api/backup/apply` `{"token"}`: stages the files in the [journal] under a new restore id and
 *   asks the app to [restart]: at once when Telly's screen is in front, or else the next time it is
 *   opened. The start puts the files in place before any store reads its file. A file the backup
 *   lacks is left as it is. Nothing running can write the old state back over the import.
 * - `GET /api/backup/result?id=`: `pending`, `ok` or `failed` for that restore id, and nothing more.
 *   Open: the page reads it after the restart that ended its session.
 *
 * While a restore is staged, export, inspect and apply answer 409 (as every write route does,
 * [restoreGate]). Sign-in is the PIN gate's ([pinGate]): with a PIN set, every route needs the
 * session; with none (a fresh install, as when moving to the release key), inspect and apply are as
 * open as the rest of the page. Export and apply check again under [authLock], the lock every change
 * of the PIN takes, so a PIN saved while they wait cannot be slipped past.
 */
class BackupRoutes(
    private val files: List<BackedUpFile>,
    private val pin: () -> String?,
    private val auth: PinAuth,
    private val appVersion: () -> String,
    private val journal: RestoreJournal,
    /**
     * Restarts Telly (once the answer is on its way) if its screen is in front, and says whether it
     * does; otherwise the restore waits until Telly is next opened.
     */
    private val restart: () -> Boolean,
    private val scope: CoroutineScope,
    /** Shared with the PIN's route ([PinRoutes]). */
    private val authLock: Mutex,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: TimeZone = TimeZone.getDefault(),
    private val pendingMs: Long = PENDING_MS,
    private val open: (ByteArray, String) -> OpenedBackup = Backup::open,
    private val seal: (Map<String, ByteArray>, String, String, Long) -> ByteArray = Backup::seal,
    private val random: SecureRandom = SecureRandom(),
    /** For tests: runs just before export or apply waits for [authLock], to order a race on purpose. */
    private val beforeAuthLock: suspend () -> Unit = {},
    /** Told when a backup has been made, for Settings' "Last backup" (M7). */
    private val exported: suspend (Long) -> Unit = {},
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
        val filmPlaces: Int = 0,
        val seriesPlaces: Int = 0,
        val youtubeResumePoints: Int,
        val guideMatches: Int,
        val hasPin: Boolean,
        val expiresInSeconds: Int,
        /** The same counts for what the TV holds now, for the page's Now / Backup comparison. */
        val now: Now? = null,
    )

    /** What the TV holds now, counted as a backup's are. Counts only. */
    @Serializable data class Now(
        val channels: Int,
        val filmChannels: Int,
        val subscriptions: Int,
        val filmPlaces: Int,
        val seriesPlaces: Int,
        val guideMatches: Int,
    )

    /**
     * [restoreId]: what to ask `/api/backup/result` about. [restartsNow]: Telly is restarting on the TV;
     * otherwise the restore takes effect when Telly is next opened. [signIn]: the TV will have a PIN
     * when it is back, so the page signs in again.
     */
    @Serializable data class Applied(
        val ok: Boolean = true,
        val restoreId: String,
        val restartsNow: Boolean,
        val restored: List<String>,
        val signIn: Boolean,
    )

    /**
     * `pending` (not finished, or not this TV's latest), `ok`, `failed`, or `stuck` (the TV could not
     * finish it: a full disk; it tries again at each start). `cancelled` answers a cancel.
     */
    @Serializable data class Result(val state: String)

    private class Pending(val token: String, val files: Map<String, ByteArray>, val hasPin: Boolean, val until: Long)

    private val lock = Any()
    private var pending: Pending? = null
    private var expiry: Job? = null

    /** One export and one check at a time: each holds up to a whole backup in memory and runs PBKDF2. */
    private val exporting = Mutex()
    private val inspecting = Mutex()

    /** True while a checked backup waits for "Replace". */
    fun hasPending(): Boolean = synchronized(lock) { pending != null }

    /** True while a file is being checked. */
    fun busy(): Boolean = inspecting.isLocked

    fun Route.install() {
        post("/api/backup/export") {
            if (journal.pending()) return@post call.problem(HttpStatusCode.Conflict, RESTORE_WAITING, "restoring")
            // Whether a PIN is set is decided under the lock below, where a PIN being saved cannot change it.
            val session = PinGate.tokenOf(call.request.headers[HttpHeaders.Authorization])
            val req = call.receive<ExportRequest>()
            if (req.passphrase != req.confirm) {
                return@post call.problem(HttpStatusCode.BadRequest, "The two passphrases are not the same.", "mismatch")
            }
            if (Backup.passphraseLength(req.passphrase) > MAX_EXPORT_PASSPHRASE) {
                return@post call.problem(HttpStatusCode.BadRequest, "The passphrase can have at most $MAX_EXPORT_PASSPHRASE characters.", "passphrase")
            }
            if (!exporting.tryLock()) return@post call.problem(HttpStatusCode.Conflict, "A backup is already being made. Try again in a moment.", "busy")
            val sealed = try {
                val now = clock()
                beforeAuthLock()
                // Checked again under the lock every PIN change takes: a PIN set since the gate, a
                // session ended since, and the files are read as of that one moment.
                val contents: Map<String, ByteArray> = authLock.withLock {
                    if (journal.pending()) return@post call.problem(HttpStatusCode.Conflict, RESTORE_WAITING, "restoring")
                    if (pin().isNullOrEmpty()) return@post call.problem(HttpStatusCode.Forbidden, "Set a PIN first", "nopin")
                    if (!auth.isValid(session)) return@post call.signIn()
                    val read = LinkedHashMap<String, ByteArray>()
                    for (slot in files) if (slot.name in Backup.FILES) slot.snapshot()?.let { read[slot.name] = it }
                    read
                }
                BackupContents.unreadable(contents)?.let { what ->
                    return@post call.problem(HttpStatusCode.InternalServerError, "Telly could not read its own $what, so no backup was made.", "damaged")
                }
                try {
                    // PBKDF2 takes a moment on the TV: never on the thread that serves requests.
                    withContext(Dispatchers.Default) { seal(contents, req.passphrase, appVersion(), now) }
                        .also { call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"${fileName(now)}\"") }
                } catch (e: BackupError) {
                    return@post call.problem(statusOf(e), messageOf(e), codeOf(e))
                }
            } finally {
                exporting.unlock()
            }
            runCatching { exported(clock()) }
            call.respondBytes(sealed, ContentType.Application.OctetStream)
        }

        post("/api/backup/inspect") {
            if (journal.pending()) return@post call.problem(HttpStatusCode.Conflict, RESTORE_WAITING, "restoring")
            val stated = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
            if (stated != null && stated > Backup.MAX_FILE_BYTES) return@post call.tooLarge()
            if (!inspecting.tryLock()) {
                return@post call.problem(HttpStatusCode.Conflict, "Another file is being checked. Try again in a moment.", "busy")
            }
            // The answer goes once the lock is let go, so a check sent the moment it arrives is not
            // turned away as busy.
            val reply: suspend () -> Unit = try {
                run {
                    val passphrase = call.request.headers[PASSPHRASE_HEADER]?.let { runCatching { it.decodeURLPart() }.getOrNull() }
                    val bytes = readCapped(call.receiveChannel(), Backup.MAX_FILE_BYTES) ?: return@run suspend { call.tooLarge() }
                    if (passphrase.isNullOrEmpty()) {
                        return@run suspend { call.problem(HttpStatusCode.BadRequest, "Type the passphrase the backup was made with.", "passphrase") }
                    }
                    val opened = try {
                        withContext(Dispatchers.Default) { open(bytes, passphrase) }
                    } catch (e: BackupError) {
                        return@run suspend { call.problem(statusOf(e), messageOf(e), codeOf(e)) }
                    }
                    val ready = when (val p = BackupContents.prepare(opened.files)) {
                        is BackupContents.Prepared.Damaged -> return@run suspend { call.problem(HttpStatusCode.BadRequest, p.message, "damaged") }
                        is BackupContents.Prepared.Ready -> p.files
                    }
                    val counts = BackupContents.counts(ready)
                    val own = HashMap<String, ByteArray>()
                    for (slot in files) if (slot.name in Backup.FILES) slot.snapshot()?.let { own[slot.name] = it }
                    val mine = BackupContents.counts(own)
                    val token = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
                    hold(Pending(token, ready, counts.hasPin, clock() + pendingMs))
                    val summary = Summary(
                        token = token, format = opened.info.format, appVersion = opened.info.appVersion,
                        createdAt = opened.info.createdAtMillis, files = ready.keys.toList(),
                        channels = counts.channels, filmChannels = counts.filmChannels, subscriptions = counts.subscriptions,
                        filmResumePoints = counts.filmResumePoints, filmPlaces = counts.filmPlaces, seriesPlaces = counts.seriesPlaces, youtubeResumePoints = counts.youtubeResumePoints,
                        guideMatches = counts.guideMatches, hasPin = counts.hasPin, expiresInSeconds = (pendingMs / 1000).toInt(),
                        now = Now(mine.channels, mine.filmChannels, mine.subscriptions, mine.filmPlaces, mine.seriesPlaces, mine.guideMatches),
                    )
                    suspend { call.respond(summary) }
                }
            } finally {
                inspecting.unlock()
            }
            reply()
        }

        post("/api/backup/apply") {
            if (journal.pending()) return@post call.problem(HttpStatusCode.Conflict, RESTORE_WAITING, "restoring")
            val token = call.receive<ApplyRequest>().token
            val session = PinGate.tokenOf(call.request.headers[HttpHeaders.Authorization])
            beforeAuthLock()
            val applied: Applied = authLock.withLock {
                // The gate let this request in; a PIN may have been set since. Check again, now.
                if (!pin().isNullOrEmpty() && !auth.isValid(session)) return@post call.signIn()
                val p = take(token)
                    ?: return@post call.problem(HttpStatusCode.BadRequest, "This check has run out. Check the file again.", "expired")
                val id = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
                try {
                    withContext(Dispatchers.IO) {
                        val own = files.firstOrNull { it.name == "settings.json" }?.snapshot()
                        journal.stage(id, BackupContents.withSettings(BackupContents.keepPin(p.files, pin()), own))
                    }
                } catch (e: IllegalStateException) {
                    return@post call.problem(HttpStatusCode.Conflict, RESTORE_WAITING, "restoring")
                } catch (e: Exception) {
                    return@post call.problem(HttpStatusCode.InternalServerError, "The TV could not save the backup. Nothing was changed.", "write")
                }
                Applied(
                    restoreId = id,
                    restartsNow = false,
                    restored = p.files.keys.toList(),
                    // The TV's PIN stays when it has one (keepPin); otherwise the backup brings its own.
                    signIn = !pin().isNullOrEmpty() || ("secrets.json" in p.files && p.hasPin),
                )
            }
            // Asked before answering; the restart itself waits until the answer has gone. Every session
            // ends with it. A restore that waits for Telly to be opened keeps them: nothing can be
            // changed meanwhile anyway (restoreGate), and the page can still be read.
            val now = restart()
            if (now) auth.reset()
            call.respond(applied.copy(restartsNow = now))
        }

        get("/api/backup/result") {
            val id = call.request.queryParameters["id"].orEmpty()
            val outcome = journal.result()?.takeIf { id.isNotEmpty() && it.id == id }
            val state = when {
                outcome == null -> "pending"
                !outcome.done -> "stuck"
                outcome.ok -> "ok"
                else -> "failed"
            }
            call.respond(Result(state))
        }

        // Throws away a restore that waits for Telly and has not started: nothing has been touched.
        post("/api/backup/cancel") {
            val session = PinGate.tokenOf(call.request.headers[HttpHeaders.Authorization])
            beforeAuthLock()
            val done = authLock.withLock {
                if (!pin().isNullOrEmpty() && !auth.isValid(session)) return@post call.signIn()
                journal.cancel()
            }
            when (done) {
                RestoreJournal.Cancel.CANCELLED -> call.respond(Result("cancelled"))
                RestoreJournal.Cancel.STARTED ->
                    call.problem(HttpStatusCode.Conflict, "The restore has already started on the TV; it finishes when Telly next starts.", "started")
                RestoreJournal.Cancel.NONE -> call.problem(HttpStatusCode.NotFound, "No restore is waiting.", "none")
            }
        }
    }

    /** Keeps [p] as the one pending import, and drops its files from memory when its time is up. */
    private fun hold(p: Pending) {
        synchronized(lock) {
            pending = p
            expiry?.cancel()
            expiry = scope.launch {
                delay(pendingMs)
                synchronized(lock) { if (pending === p) pending = null }
            }
        }
    }

    /** The pending import for [token], once: it is gone from memory after this. */
    private fun take(token: String): Pending? = synchronized(lock) {
        val p = pending
        if (p == null || token.isEmpty() || p.token != token) return null
        pending = null
        expiry?.cancel()
        p.takeIf { clock() <= it.until }
    }

    private fun fileName(now: Long): String =
        "telly-" + SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = zone }.format(Date(now)) + ".tellybackup"

    private suspend fun ApplicationCall.problem(status: HttpStatusCode, message: String, code: String? = null) =
        respond(status, Problem(message, code))

    private suspend fun ApplicationCall.signIn() =
        respond(HttpStatusCode.Unauthorized, ConfigServer.ErrorBody("Sign in with the PIN first.", "signin"))

    private suspend fun ApplicationCall.tooLarge() =
        problem(HttpStatusCode.PayloadTooLarge, messageOf(BackupError.TooLarge(Backup.MAX_FILE_BYTES)), "large")

    companion object {
        const val PASSPHRASE_HEADER = "X-Telly-Passphrase"

        /** How long a checked backup waits for "Replace". */
        const val PENDING_MS = 5 * 60_000L

        /**
         * The longest passphrase export takes, in characters. Percent-encoded, a 4-byte character takes
         * 12 bytes, so 256 of them fit easily in CIO's 8 KiB header line at import.
         */
        const val MAX_EXPORT_PASSPHRASE = 256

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
    }
}
