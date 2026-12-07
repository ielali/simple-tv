package com.ielali.simpletv.config

import android.content.Context
import android.util.Log
import com.ielali.simpletv.SimpleTvApp
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.CategoryVisibility
import com.ielali.simpletv.data.FetchErrors
import com.ielali.simpletv.data.HttpFetcher
import com.ielali.simpletv.data.M3uParser
import com.ielali.simpletv.data.PreviewChecks
import com.ielali.simpletv.data.PreviewSessions
import com.ielali.simpletv.data.ProviderImport
import com.ielali.simpletv.data.ProviderLoader
import com.ielali.simpletv.data.SettingsMerge
import com.ielali.simpletv.data.ModeRules
import com.ielali.simpletv.data.TvMode
import com.ielali.simpletv.data.playsOnSimpleTv
import com.ielali.simpletv.guard.KeyLog
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * LAN-only HTTP server for the caregiver page (assets/config/index.html). Plain HTTP on the home
 * network; HTTPS is parked in the backlog.
 *
 * Rules (docs/design/handoff/README.md): no response carries a provider password or an IPTV address
 * (they embed the password), error messages never contain a URL, and once a PIN is set every /api
 * route except GET /api/auth and POST /api/auth/login needs the session token
 * (`Authorization: Bearer …`). Sessions live in memory and end when the TV restarts.
 *
 * This file holds the shell, sign-in, status, settings, the home guard and the key log. Lineup,
 * subscriptions, catalog, film channels, YouTube and "Play on TV" are in [ContentRoutes].
 */
class ConfigServer(
    private val appContext: Context,
    private val page: PageAddress,
) {
    private val app get() = appContext as SimpleTvApp
    private val settingsRepo get() = app.settings
    private var engine: ApplicationEngine? = null

    /** The TV's PIN rules, shared with the leave-PIN band so both count the same tries (ADR-033). */
    private val auth get() = app.pinAuth
    private val content = ContentRoutes(app)

    /** The preview player in the page's channel list and in a subscription's own list (ADR-029). */
    private val preview = PreviewRoutes(
        channels = { app.channels.current().channels },
        catalogChannel = { providerId, itemId ->
            app.providers.find(providerId)?.let { provider ->
                app.catalogs.item(providerId, CatalogType.LIVE, itemId)
                    ?.let { ProviderImport.tryOut(it, provider, "catalog:$providerId:$itemId") }
            }
        },
        // What Telly's own player holds: the channel on screen and, with the list open, the one in its window.
        onTv = {
            if (app.tv.appVisible.value) listOfNotNull(app.tv.current.value, app.tv.listChannel()).filter { it.playsOnSimpleTv }
            else emptyList()
        },
        streamLimit = { app.catalogs.status(it).maxConnections },
        minutes = { settingsRepo.current().previewMinutes },
        asset = { appContext.assets.open(it) },
        userAgent = ProviderLoader.DEFAULT_USER_AGENT,
        log = { Log.i(PLAYBACK_TAG, it) },
        // What each preview showed, kept across restarts; "Erase Telly" deletes it with the rest of the files.
        checks = PreviewChecks(java.io.File(appContext.filesDir, "preview_checks.json")),
    )
    private var tvWatch: Job? = null

    /** Taken by every change to the PIN, by export and by an import's commit, so none races another. */
    private val authLock = Mutex()

    private val pinRoutes = PinRoutes(
        auth = auth,
        pin = { app.secrets.current().pin },
        setPin = { app.secrets.setPin(it) },
        authLock = authLock,
        restorePending = { app.restoreJournal.pending() },
    )

    /**
     * Export and import (ADR-037). "Replace" stages the backup; Telly restarts at once when its screen is
     * in front, or else the next time it is opened, and the start puts the backup in place before any
     * store reads its file ([SimpleTvApp.onCreate]).
     */
    private val backup = BackupRoutes(
        files = listOf(
            app.channels.backup, app.providers.backup, app.settings.backup, app.queue.backup,
            app.watch.backup, app.ytProgress.backup, app.secrets.backup, app.guide.overridesBackup,
        ),
        pin = { app.secrets.current().pin },
        auth = auth,
        appVersion = ::appVersion,
        journal = app.restoreJournal,
        restart = { app.restartForRestore() },
        scope = app.appScope,
        authLock = authLock,
        exported = app.backupHistory::exported,
    )

    /** The phone's half of typing on the TV (M7, F1): the QR code's token is its only key. */
    private val formRoutes = TvFormRoutes { app.tvForm }

    /** This page on or off (M7): the answer goes out, then the server stops. */
    private val pageRoutes = PageRoutes(
        save = app::savePageServer,
        stopSoon = { app.appScope.launch(Dispatchers.IO) { kotlinx.coroutines.delay(500); app.stopPageServer() } },
    )

    @Serializable
    data class ErrorBody(val error: String, val code: String? = null)

    @Serializable
    data class EraseRequest(val confirm: String = "")

    @Serializable
    data class Done(val ok: Boolean = true)

    @Serializable
    data class ModeRequest(val mode: String = "")

    /** The TV's mode; after a switch, whether the home screen and the guard followed it. */
    @Serializable
    data class ModeView(
        val mode: String, val guardAvailable: Boolean,
        val homeOk: Boolean = true, val guardOk: Boolean = true, val serverOk: Boolean = true,
    )

    @Serializable
    data class Status(
        val appVersion: String,
        val channelCount: Int,
        val providerCount: Int,
        val configUrl: String,
        /** The page by name, such as http://telly.local:8080 (telly-debug.local:8081 on debug), while the TV answers to one. */
        val nameUrl: String? = null,
        val pinSet: Boolean,
        val hasYoutubeKey: Boolean,
        val hasTmdbKey: Boolean = false,
        /** Country whose official ratings apply, and the TV's own region (the default). */
        val ratingCountry: String = "",
        val tvRegion: String = "",
        /** Nothing set up yet: the page opens the three-step first run. */
        val firstRun: Boolean,
        val refreshTime: String,
        val nextRefresh: Long,
        val now: Long,
        /** An imported backup waits for Telly to restart on the TV (ADR-037); changes are refused until then. */
        val restorePending: Boolean = false,
        /** That restore's id, for the page to ask /api/backup/result about. */
        val restoreId: String? = null,
        /** The TV could not finish that restore (a full disk): it tries again at each start. */
        val restoreStuck: Boolean = false,
        /** Whether this page stays on in Full mode (M7); Simple mode always keeps it on. */
        val pageServer: Boolean = true,
        /** The TV's mode, for the page's "This setup page" screen. */
        val mode: String = "SIMPLE",
        /** When a backup was last downloaded, or null. */
        val lastBackupAt: Long? = null,
        /** Live categories shown on the TV, of all, over every subscription; null while any downloads. */
        val categoriesShown: Int? = null,
        val categoriesTotal: Int? = null,
    )

    @Serializable
    data class AuthState(
        val pinSet: Boolean,
        val signedIn: Boolean,
        val lockedUntil: Long,
        val now: Long,
        /** No PIN and first run is over (M7): the page shows Set a PIN before anything else. */
        val setPinFirst: Boolean = false,
    )

    @Serializable
    data class LoginRequest(val pin: String = "", val code: String = "")

    @Serializable
    data class LoginResponse(val token: String, val changePin: Boolean = false)

    /** "Forgot PIN?": whether the TV is showing a code, and for how long. */
    @Serializable
    data class ForgotResponse(val state: String, val expiresInSeconds: Long? = null, val retryAfterSeconds: Long? = null)

    @Serializable
    data class LoginProblem(val error: String, val code: String, val triesLeft: Int? = null, val retryAfterSeconds: Long? = null)

    @Serializable
    data class PinRequest(val pin: String = "")

    @Serializable
    data class PinResponse(val pinSet: Boolean, val token: String? = null)

    /** The config address as QR modules ("1" dark), drawn by the page as SVG. */
    @Serializable
    data class Qr(val text: String, val size: Int, val rows: List<String>)

    @Serializable
    data class ImportRequest(val url: String? = null, val text: String? = null)

    @Serializable
    data class ImportResult(val added: Int, val total: Int)

    private val guard get() = app.guard

    private fun keyRows() = GuardViews.keyRows(KeyLog.shared.entries(), settingsRepo.current(), guard.available)

    private fun tokenOf(header: String?): String? = PinGate.tokenOf(header)

    private fun pinSet() = !app.secrets.current().pin.isNullOrEmpty()

    private fun appVersion(): String = runCatching {
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
    }.getOrNull() ?: "dev"

    private suspend fun status(): Status {
        val cats = runCatching {
            val choices = settingsRepo.current().categoryChoices
            CategoryVisibility.totals(
                app.providers.current().providers.map { p ->
                    CategoryVisibility.view(app.catalogs.store().categories(p.id, CatalogType.LIVE), choices, p.id, CatalogType.LIVE)
                },
            )
        }.getOrNull()
        val version = appVersion()
        val channels = app.channels.current().channels.size
        val providers = app.providers.current().providers.size
        val time = settingsRepo.current().catalogRefreshTime
        return Status(
            appVersion = version,
            channelCount = channels,
            providerCount = providers,
            configUrl = NetworkAddress.configUrl(page),
            nameUrl = app.configNameUrl(),
            pinSet = pinSet(),
            hasYoutubeKey = !app.secrets.current().youtubeApiKey.isNullOrEmpty(),
            hasTmdbKey = app.meta.hasKey(),
            ratingCountry = app.meta.country(),
            tvRegion = app.meta.tvRegion(),
            firstRun = channels == 0 && providers == 0,
            refreshTime = time,
            nextRefresh = app.catalog.nextRefresh(),
            now = System.currentTimeMillis(),
            restorePending = app.restoreJournal.pending(),
            restoreId = app.restoreJournal.pendingId(),
            restoreStuck = app.restoreJournal.pending() && app.restoreJournal.result()?.done == false,
            pageServer = app.settings.current().pageServer,
            mode = app.settings.current().mode.name,
            lastBackupAt = app.backupHistory.lastBackupAt(),
            categoriesShown = cats?.first,
            categoriesTotal = cats?.second,
        )
    }

    /** Starts the page; false when it could not listen (the port is taken), so a later call tries again. */
    fun start(): Boolean {
        if (engine != null) return true
        engine = embeddedServer(CIO, port = page.port, host = "0.0.0.0") {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }) }
            routing {
                pinGate(auth, ::pinSet, setupDone = app::firstRunDone, restorePending = app.restoreJournal::pending)
                restoreGate(app.restoreJournal::pending)
                get("/") {
                    val html = withContext(Dispatchers.IO) { appContext.assets.open("config/index.html").bufferedReader().readText() }
                    call.response.header(HttpHeaders.CacheControl, "no-store")
                    call.respondText(html, ContentType.Text.Html)
                }
                authRoutes()
                get("/api/status") { call.respond(status()) }
                get("/api/qr") {
                    val url = NetworkAddress.configUrl(page)
                    val m = QrCode.encode(url)
                    call.respond(Qr(url, m.size, (0 until m.size).map { y -> (0 until m.size).joinToString("") { x -> if (m[x, y]) "1" else "0" } }))
                }
                get("/api/settings") { call.respond(settingsRepo.current()) }
                put("/api/settings") {
                    val patch = call.receive<JsonObject>()
                    // One locked step: a mode switch meanwhile keeps its mode (SettingsMerge never takes one).
                    var before = settingsRepo.current()
                    val saved = settingsRepo.update { now -> before = now; SettingsMerge.merge(now, patch) }
                    // In Full mode the choice is kept for the next switch to Simple, and the guard stays off (F5).
                    if (saved.guardEnabled != before.guardEnabled) app.modes.syncGuard()
                    if (saved.hideAdult != before.hideAdult || saved.ratingCountry != before.ratingCountry) {
                        app.appScope.launch { app.meta.checkChannels() }
                    }
                    call.respond(saved)
                }
                // Simple or Full (ADR-033). Only here, so the guard and the home screen always move with it.
                get("/api/mode") { call.respond(ModeView(settingsRepo.current().mode.name, guard.available)) }
                put("/api/mode") {
                    val target = runCatching { call.receive<ModeRequest>().mode }.getOrNull()
                        ?.let { name -> TvMode.entries.firstOrNull { it.name == name } }
                    if (target == null) {
                        call.respond(HttpStatusCode.BadRequest, ErrorBody("Choose Simple or Full."))
                        return@put
                    }
                    val r = app.modes.switchTo(target)
                    if (!r.saved) {
                        call.respond(HttpStatusCode.InternalServerError, ErrorBody("The TV could not save the mode. Try again."))
                        return@put
                    }
                    call.respond(ModeView(r.mode.name, guard.available, homeOk = r.homeOk, guardOk = r.guardOk, serverOk = r.serverOk))
                }
                // The guard's routes are the flavour's (ADR-033, S7): all of them in sideload, only
                // GET /api/guard, saying it is not available, in play.
                with(GuardRoutes) { install(GuardRouteContext(guard, settingsRepo::current, settingsRepo::update)) }
                get("/api/keys") { call.respond(keyRows()) }
                // "Erase Simple TV" (ADR-024): signs out of YouTube, deletes everything Simple TV keeps on the
                // box, then restarts the app so nothing in memory writes it back. The PIN guards this route.
                post("/api/erase") {
                    if (call.receive<EraseRequest>().confirm != "ERASE") {
                        call.respond(HttpStatusCode.BadRequest, ErrorBody("Confirm the erase first."))
                        return@post
                    }
                    runCatching { app.ytSuggestions.forgetClient() }
                    call.respond(Done())
                    app.appScope.launch(Dispatchers.IO) {
                        kotlinx.coroutines.delay(500)
                        appContext.filesDir.listFiles()?.forEach { it.deleteRecursively() }
                        java.io.File(appContext.applicationInfo.dataDir, "shared_prefs").listFiles()?.forEach { it.delete() }
                        appContext.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                        // "Telly then starts as new": first run again, though this install was once updated
                        // (which would otherwise mark it an existing install, FirstRun).
                        runCatching { java.io.File(appContext.filesDir, "settings.json").writeText(com.ielali.simpletv.data.FirstRun.ERASED_SETTINGS) }
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }
                }
                post("/api/keys/clear") {
                    KeyLog.shared.clear()
                    call.respond(keyRows())
                }
                post("/api/import/m3u") {
                    val req = call.receive<ImportRequest>()
                    val text = when {
                        !req.text.isNullOrBlank() -> req.text
                        !req.url.isNullOrBlank() -> {
                            val response = runCatching {
                                withContext(Dispatchers.IO) {
                                    HttpFetcher().get(req.url, mapOf("User-Agent" to ProviderLoader.DEFAULT_USER_AGENT))
                                }
                            }.getOrElse { e ->
                                val msg = (e as? java.io.IOException)?.let(FetchErrors::forNetwork) ?: "The playlist could not be downloaded."
                                call.respond(HttpStatusCode.BadGateway, ErrorBody(msg))
                                return@post
                            }
                            if (!response.ok) {
                                call.respond(HttpStatusCode.BadGateway, ErrorBody(FetchErrors.forHttp(response.code)))
                                return@post
                            }
                            response.body
                        }
                        else -> null
                    }
                    if (text == null) {
                        call.respond(HttpStatusCode.BadRequest, ErrorBody("Provide url or text"))
                        return@post
                    }
                    val parsed = M3uParser.parse(text)
                    val updated = app.channels.append(parsed)
                    call.respond(ImportResult(parsed.size, updated.channels.size))
                }
                with(content) { install() }
                with(preview) { install() }
                with(backup) { install() }
                with(pageRoutes) { install() }
                with(formRoutes) { install() }
            }
        }
        val started = runCatching { engine?.start(wait = false) }
            .onFailure { e -> Log.e(TAG, "Config server failed to start on port ${page.port}", e) }
            .isSuccess
        if (!started) { engine = null; return false }
        // The TV always wins: a preview ends the moment the TV's player needs its subscription.
        tvWatch = app.appScope.launch {
            // Letting go of the provider closes sockets, so that part runs off the main thread. Every few
            // seconds too: a preview whose browser has vanished must not keep its stream.
            launch(Dispatchers.IO) {
                while (true) {
                    delay(PREVIEW_SWEEP_MS)
                    runCatching { preview.sweep() }
                }
            }
            combine(app.tv.current, app.tv.appVisible, app.tv.listIndex) { _, _, _ -> }.collect {
                preview.tvChanged()
                launch(Dispatchers.IO) { runCatching { preview.sweep() } }
            }
        }
        Log.i(TAG, "Config server listening on ${NetworkAddress.configUrl(page)}")
        return true
    }

    private fun Route.authRoutes() {
        get("/api/auth") {
            val signedIn = !pinSet() || auth.isValid(tokenOf(call.request.headers[HttpHeaders.Authorization]))
            call.respond(AuthState(pinSet(), signedIn, auth.lockedUntil(), System.currentTimeMillis(), setPinFirst = !pinSet() && app.firstRunDone() && !app.restoreJournal.pending()))
        }
        // Signing in, and setting or changing the PIN, under the lock export and import take too.
        with(pinRoutes) { install() }
        post("/api/auth/logout") {
            auth.revoke(tokenOf(call.request.headers[HttpHeaders.Authorization]))
            call.respond(AuthState(pinSet(), false, auth.lockedUntil(), System.currentTimeMillis()))
        }
    }

    fun stop() {
        tvWatch?.cancel()
        tvWatch = null
        preview.sessions.end(PreviewSessions.Ended.CLOSED)
        engine?.stop(500, 1000)
        engine = null
    }

    private companion object {
        const val TAG = "ConfigServer"

        /** The playback log's tag (PlaybackEngine): `adb logcat -s SimpleTvPlayback` shows a preview's timings too. */
        const val PLAYBACK_TAG = "SimpleTvPlayback"
        const val PREVIEW_SWEEP_MS = 5_000L
    }
}
