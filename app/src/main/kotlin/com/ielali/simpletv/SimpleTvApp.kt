package com.ielali.simpletv

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Process
import com.ielali.simpletv.boot.AndroidDirSync
import com.ielali.simpletv.boot.RestoreRestarter
import com.ielali.simpletv.data.RestoreJournal
import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.ielali.simpletv.config.ConfigServer
import com.ielali.simpletv.config.MdnsResponder
import com.ielali.simpletv.config.NetworkAddress
import com.ielali.simpletv.config.PageAddress
import com.ielali.simpletv.data.CatalogRepository
import com.ielali.simpletv.data.db.openTellyDatabase
import com.ielali.simpletv.data.CatalogService
import com.ielali.simpletv.data.ChannelRepository
import com.ielali.simpletv.data.HttpFetcher
import com.ielali.simpletv.data.GuideService
import com.ielali.simpletv.data.MetadataService
import com.ielali.simpletv.data.YouTubeSuggestions
import com.ielali.simpletv.data.TmdbClient
import com.ielali.simpletv.data.ProviderLoader
import com.ielali.simpletv.data.QueuePlayback
import com.ielali.simpletv.data.SecretsStore
import com.ielali.simpletv.data.ProviderRepository
import com.ielali.simpletv.data.SettingsRepository
import com.ielali.simpletv.guard.Guard
import com.ielali.simpletv.guard.GuardFactory
import com.ielali.simpletv.guard.GuardState
import com.ielali.simpletv.guard.YieldingGuard
import com.ielali.simpletv.boot.BootTakeover
import com.ielali.simpletv.tv.ExternalPlayer
import com.ielali.simpletv.tv.PrefsLastChannelStore
import com.ielali.simpletv.tv.TvController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

class SimpleTvApp : Application() {

    lateinit var channels: ChannelRepository
        private set

    lateinit var settings: SettingsRepository
        private set

    lateinit var providers: ProviderRepository
        private set

    /** The home guard in the sideload build; NoGuard in the play build (ADR-033, S7). */
    lateinit var guard: Guard
        private set

    /** Switches between Simple and Full mode (ADR-033). */
    lateinit var modes: com.ielali.simpletv.data.ModeSwitcher
        private set

    /** The PIN's rules and the one-time code, shared by the page and the TV (ADR-033). */
    val pinAuth = com.ielali.simpletv.config.PinAuth()

    /**
     * Taken by every change to the PIN (the page's and the TV's), by export and by an import's commit,
     * so none races another.
     */
    val authLock = kotlinx.coroutines.sync.Mutex()

    /**
     * The PIN changed on the TV (Settings, M7 Q7): [current] is checked again under the lock, as the
     * page's change checks its sign-in, so a PIN changed on the page meanwhile is never overwritten.
     * Everyone signed in on the page is signed out, as after the page's own change.
     */
    suspend fun changePin(current: String, new: String): com.ielali.simpletv.tv.PinChange = authLock.withLock {
        // A restore would put the backup's PIN back: nothing is changed while one waits.
        if (restoreJournal.pending()) return@withLock com.ielali.simpletv.tv.PinChange.Restoring
        if (!com.ielali.simpletv.config.PinAuth.isValidPin(new)) return@withLock com.ielali.simpletv.tv.PinChange.Refused(com.ielali.simpletv.tv.PinVerdict.Wrong(0))
        when (val v = checkPin(current)) {
            com.ielali.simpletv.tv.PinVerdict.Ok -> {
                secrets.setPin(new)
                pinAuth.reset()
                com.ielali.simpletv.tv.PinChange.Done
            }
            else -> com.ielali.simpletv.tv.PinChange.Refused(v)
        }
    }

    /**
     * First run's PIN (M7 slice 5), under the lock every PIN change takes. A PIN the page set
     * meanwhile is kept: first run is then over with it, as if typed here.
     */
    suspend fun setFirstPin(pin: String): com.ielali.simpletv.tv.PinChange = authLock.withLock {
        if (restoreJournal.pending()) return@withLock com.ielali.simpletv.tv.PinChange.Restoring
        if (!secrets.current().pin.isNullOrEmpty()) return@withLock com.ielali.simpletv.tv.PinChange.Done
        if (!com.ielali.simpletv.config.PinAuth.isValidPin(pin)) return@withLock com.ielali.simpletv.tv.PinChange.Refused(com.ielali.simpletv.tv.PinVerdict.Wrong(0))
        secrets.setPin(pin)
        pinAuth.reset()
        com.ielali.simpletv.tv.PinChange.Done
    }

    /**
     * First run is over (Q8): the chosen mode, then done, its step and mode cleared. Done is saved
     * even when the switch could not be, so the TV never asks for first run again; the mode is
     * Settings' to change then. False when done could not be saved: first run says so and tries again.
     */
    suspend fun finishFirstRun(mode: com.ielali.simpletv.data.TvMode): Boolean {
        val r = runCatching { modes.switchTo(mode) }.getOrNull()
        if (r?.saved != true) Log.w("TellySetup", "First run could not switch to $mode")
        return runCatching { settings.update { it.copy(firstRunDone = true, firstRunStep = null, firstRunMode = null) } }
            .onFailure { Log.e("TellySetup", "Could not save that first run is over", it) }
            .isSuccess
    }

    /** Hidden categories shown for the session by the PIN (F4, ADR-036). */
    val reveal = com.ielali.simpletv.tv.HiddenReveal()

    /** A PIN typed on the TV, checked as the page's sign-in is: one count of tries, one lock (A8). */
    fun checkPin(entered: String): com.ielali.simpletv.tv.PinVerdict =
        when (val r = pinAuth.check(entered, secrets.current().pin)) {
            is com.ielali.simpletv.config.PinAuth.LoginResult.Ok -> com.ielali.simpletv.tv.PinVerdict.Ok
            is com.ielali.simpletv.config.PinAuth.LoginResult.Wrong -> com.ielali.simpletv.tv.PinVerdict.Wrong(r.triesLeft)
            is com.ielali.simpletv.config.PinAuth.LoginResult.Locked ->
                com.ielali.simpletv.tv.PinVerdict.Locked(System.currentTimeMillis() + r.retryAfterSeconds * 1000)
            com.ielali.simpletv.config.PinAuth.LoginResult.NoPin -> com.ielali.simpletv.tv.PinVerdict.NoPin
        }

    /** Holding MENU and typing the PIN to leave Simple mode (S6); driven by the screen and the guard. */
    lateinit var leave: com.ielali.simpletv.tv.LeaveSimple
        private set

    /** The TV's channel state; app-scoped so it keeps working while the YouTube app is in front. */
    lateinit var tv: TvController
        private set

    lateinit var secrets: SecretsStore
        private set

    lateinit var loader: ProviderLoader
        private set

    lateinit var catalogs: CatalogRepository
        private set

    /** Cached subscription catalogs and the daily refresh. */
    lateinit var catalog: CatalogService
        private set

    /** Film and series details, official ratings and the rating checks of film channels. */
    lateinit var meta: MetadataService
        private set

    /** YouTube suggestions from the household's subscriptions. */
    lateinit var ytSuggestions: YouTubeSuggestions
        private set

    /** The TV guide: now and next on live channels. */
    lateinit var guide: GuideService
        private set

    /** Logos found for channels the provider gave none (ADR-027). */
    lateinit var logos: com.ielali.simpletv.data.LogoService
        private set

    /** Film and series channels: what plays next and where each stopped. */
    lateinit var queue: QueuePlayback
        private set

    /** Subtitles and soundtracks of the film or episode on screen, by channel id (set by the player). */
    /** Where YouTube playlist channels stopped (ADR-023). */
    lateinit var ytProgress: com.ielali.simpletv.data.YouTubeProgress
    /** Where films stopped in Full mode (M5 slice 3). */
    lateinit var watch: com.ielali.simpletv.data.WatchStore
    val nowTracks = kotlinx.coroutines.flow.MutableStateFlow<Pair<String, com.ielali.simpletv.player.TrackPicker.Report>?>(null)

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** This build's page port and name: 8080 and telly.local, or 8081 and telly-debug.local on debug. */
    val page = PageAddress.BUILD

    /** Answers for telly.local (telly-debug.local on debug) on the home network (ADR-032). */
    val localName = MdnsResponder(page.claim(), NetworkAddress::lanIp) { Log.i("SimpleTvName", it) }

    /** The config page by name, or null while the TV has none. */
    fun configNameUrl(): String? = localName.name?.let(page::url)

    private var multicastLock: WifiManager.MulticastLock? = null

    private var configServer: ConfigServer? = null

    /** Whether this was an existing install when this process started (M7, FirstRun). */
    private var householdAtStart = true

    /** Whether first run is over: the saved answer, or until it is saved, what this start found. */
    fun firstRunDone(): Boolean = com.ielali.simpletv.data.FirstRun.isDone(settings.current().firstRunDone, householdAtStart)

    /** Imported backups: staged by the page, put in place at the start of the process (ADR-037). */
    val restoreJournal by lazy { RestoreJournal(filesDir, dirSync = AndroidDirSync) }

    /** The activity in front, if Telly's is: a restore restarts its task from there. */
    @Volatile private var resumed: java.lang.ref.WeakReference<Activity>? = null

    /**
     * Restarts Telly's task for a staged restore, only while its screen is in front (RestoreRestarter
     * checks again right before each step), so a viewer elsewhere is never pulled back and the page
     * stays up until Telly is next opened.
     */
    private val restarter by lazy {
        RestoreRestarter<Activity>(
            scope = appScope,
            pending = { restoreJournal.pending() },
            isResumed = { a -> resumed?.get() === a && !a.isFinishing },
            start = { a -> a.startActivity(Intent.makeRestartActivityTask(a.componentName)) },
            exit = { Process.killProcess(Process.myPid()) },
        )
    }

    /** After "Replace" staged an import: true when Telly restarts now (its screen is in front). */
    fun restartForRestore(): Boolean = resumed?.get()?.let(restarter::request) ?: false

    /**
     * Starts the setup page's server if it is not running. Simple mode always runs it (S6); in Full mode
     * the household may turn it off (M7, [savePageServer]).
     */
    fun ensurePageServer(): Boolean = synchronized(pageLock) {
        localName.paused = false
        runCatching {
            val server = configServer ?: ConfigServer(this, page).also { configServer = it }
            server.start()
        }.getOrElse { Log.e("SimpleTvPage", "Could not start the page", it); false }
    }

    /**
     * Stops the setup page's server and its .local name, unless it was turned on again meanwhile,
     * Simple mode needs it, or a restore waits (its progress and Cancel are on the page). Under the
     * same lock as [ensurePageServer], so a switch to Simple mid-stop always ends with the page on.
     */
    fun stopPageServer(): Boolean = synchronized(pageLock) {
        if (com.ielali.simpletv.data.ModeRules.pageRuns(settings.current()) || restoreJournal.pending()) return@synchronized false
        localName.paused = true
        runCatching { configServer?.stop() }
        true
    }

    private val pageLock = Any()

    /**
     * Typing on the TV (M7, F1): the one form open on the screen, and its phone half through the page
     * (config/TvFormRoutes). Its token is the QR code's, 128 random bits.
     */
    val tvForm: com.ielali.simpletv.tv.TvForm by lazy {
        val random = java.security.SecureRandom()
        com.ielali.simpletv.tv.TvForm(
            appScope,
            newToken = { ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) } },
            submit = ::submitTvForm,
        )
    }

    /** The address a phone opens to fill the TV's open form: the page at that form, with its token. */
    fun formUrl(token: String): String = com.ielali.simpletv.config.NetworkAddress.configUrl(page).trimEnd('/') + "/#/tv-form?t=" + token

    /** What Connect does with a form typed on the TV; null when it worked. */
    private suspend fun submitTvForm(
        kind: com.ielali.simpletv.tv.FormKind,
        values: Map<com.ielali.simpletv.tv.FormField, String>,
    ): com.ielali.simpletv.tv.FormProblem? {
        if (kind != com.ielali.simpletv.tv.FormKind.ADD_SUBSCRIPTION) return null
        // A restore would put back the subscriptions it found: nothing is added while one waits.
        if (restoreJournal.pending()) return com.ielali.simpletv.tv.FormProblem.RESTORING
        fun v(f: com.ielali.simpletv.tv.FormField) = values[f].orEmpty()
        val d = when (
            val c = com.ielali.simpletv.data.SubscriptionForm.check(
                v(com.ielali.simpletv.tv.FormField.ADDRESS), v(com.ielali.simpletv.tv.FormField.USERNAME), v(com.ielali.simpletv.tv.FormField.PASSWORD),
            )
        ) {
            is com.ielali.simpletv.data.SubscriptionForm.Check.Problem -> return c.problem
            is com.ielali.simpletv.data.SubscriptionForm.Check.Ok -> c.details
        }
        val provider = com.ielali.simpletv.data.Provider(
            id = java.util.UUID.randomUUID().toString(), name = d.name, kind = d.kind, url = d.url, username = d.username, password = d.password,
        )
        val tried = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { loader.test(provider) }
        if (tried is ProviderLoader.Result.Failed) return com.ielali.simpletv.data.SubscriptionForm.problemOf(tried.message)
        // A restore staged while the details were tried would put its own list back: nothing is added.
        if (restoreJournal.pending()) return com.ielali.simpletv.tv.FormProblem.RESTORING
        // Added to the list as it is when saved, under the store's lock: a subscription the page saved
        // meanwhile stays.
        providers.add(provider)
        catalog.refreshAsync(provider.id)
        return null
    }

    /** When a backup was last downloaded (M7). */
    val backupHistory by lazy { com.ielali.simpletv.data.BackupHistory(java.io.File(filesDir, "backup_info.json")) }

    /**
     * Saves whether the page runs, from the page or Settings on the TV (M7); false when refused:
     * Simple mode keeps it on. Turning it on starts it at once; turning it off is the caller's to
     * finish, after its answer has gone ([stopPageServer]).
     */
    suspend fun savePageServer(on: Boolean): com.ielali.simpletv.data.PageRefusal? {
        var refused: com.ielali.simpletv.data.PageRefusal? = null
        settings.update { s ->
            refused = com.ielali.simpletv.data.ModeRules.pageSwitch(s.mode, on, restoreJournal.pending())
            if (refused != null) s else s.copy(pageServer = on)
        }
        if (refused != null) return refused
        // A page that would not start (its port taken) is not said to be on: Full mode's switch goes back off.
        if (on && !ensurePageServer()) {
            settings.update { s -> if (s.mode == com.ielali.simpletv.data.TvMode.FULL) s.copy(pageServer = false) else s }
            return com.ielali.simpletv.data.PageRefusal.FAILED
        }
        return null
    }

    /**
     * Settings' switch for the setup page (M7 slice 4), off the main thread: saved, then started or
     * stopped. A restore staged between the save and the stop keeps the page on (its progress and
     * Cancel are there), and the switch goes back on to say so.
     */
    suspend fun setPageFromTv(on: Boolean): com.ielali.simpletv.data.PageRefusal? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val refused = savePageServer(on)
        if (refused != null || on) return@withContext refused
        if (stopPageServer() || !restoreJournal.pending()) return@withContext null
        settings.update { it.copy(pageServer = true) }
        com.ielali.simpletv.data.PageRefusal.RESTORING
    }

    override fun onCreate() {
        super.onCreate()
        // An import staged before this start goes in place first, before any store reads its file.
        // If it cannot be finished (a full disk), it stays staged for the next start; this process runs
        // on (the TV is never left blank), says so on the page, refuses changes, and does not restart
        // itself into a loop.
        runCatching { restoreJournal.complete() }
            .onSuccess { o ->
                if (o != null && !o.done) restarter.blocked = true
                if (o != null) Log.i("SimpleTvBackup", if (o.ok) "Restored a backup" else "A restore did not complete: ${o.reason}")
            }
            .onFailure { e ->
                restarter.blocked = true
                Log.e("SimpleTvBackup", "Could not finish a restore", e)
            }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                resumed = java.lang.ref.WeakReference(activity)
                // A restore staged while Telly was not in front takes effect now that it is.
                if (restoreJournal.pending()) restarter.request(activity)
            }
            override fun onActivityPaused(activity: Activity) { if (resumed?.get() === activity) resumed = null }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        // Before any store opens its file: an install that has the household's files never sees first
        // run (S8). A restore just put in place counts as one.
        householdAtStart = com.ielali.simpletv.data.FirstRun.existingInstall(
            householdFound = com.ielali.simpletv.data.FirstRun.householdFound { java.io.File(filesDir, it).exists() },
            updated = runCatching { packageManager.getPackageInfo(packageName, 0).let { it.firstInstallTime != it.lastUpdateTime } }.getOrDefault(true),
        )
        channels = ChannelRepository(this)
        settings = SettingsRepository(this)
        com.ielali.simpletv.data.FirstRun.decide(settings.current().firstRunDone, householdAtStart)?.let { done ->
            // Saved before anything else runs, once in the install's life, so a restart decides nothing again.
            // A write that fails (a full disk) never stops the TV starting: this start goes on with the
            // answer in memory, and the next start decides again from the same files.
            runCatching { kotlinx.coroutines.runBlocking { settings.update { if (it.firstRunDone == null) it.copy(firstRunDone = done) else it } } }
                .onFailure { Log.e("TellySetup", "Could not save whether first run is over", it) }
        }
        providers = ProviderRepository(this)
        // A debug build beside the release app never turns its own guard on (S8, BootTakeover).
        guard = YieldingGuard(GuardFactory.create(this)) {
            BootTakeover.yieldsToRelease(packageName) { pkg -> runCatching { packageManager.getPackageInfo(pkg, 0) }.isSuccess }
        }
        val external = ExternalPlayer(this)
        modes = com.ielali.simpletv.data.ModeSwitcher(
            com.ielali.simpletv.boot.AndroidModeEffects(this, settings, guard, serverOn = ::ensurePageServer, bringForward = external::bringAppToFront)
        )
        // The home screen offer and the guard follow the saved mode (a switch cut short, a restored backup).
        modes.reconcile(settings.current())
        tv = TvController(appScope, channels.channels, settings.settings, external, PrefsLastChannelStore(this), GuardState,
            clock = System::currentTimeMillis)
        secrets = SecretsStore(this)
        leave = com.ielali.simpletv.tv.LeaveSimple(
            scope = appScope,
            clock = System::currentTimeMillis,
            pinSet = { !secrets.current().pin.isNullOrEmpty() },
            lockedUntil = pinAuth::lockedUntil,
            verify = ::checkPin,
            onUnlock = {
                val r = modes.switchTo(com.ielali.simpletv.data.TvMode.FULL)
                Log.i("TellyMode", "Left Simple mode from the remote: ${if (r.saved) "done" else "not saved"}")
            },
        )
        tv.reopensOnWake = { com.ielali.simpletv.guard.GuardPause.shownUntil(settings.current(), guard.available) <= System.currentTimeMillis() }
        // While the leave-PIN band or a sign-in code is on Telly's screen, a YouTube channel waits.
        tv.holdsScreen = { leave.isOpen || pinAuth.code.value?.let { it.expiresAt > System.currentTimeMillis() } == true }
        // A code that runs out leaves the screen by itself.
        appScope.launch {
            pinAuth.code.collectLatest { c ->
                if (c != null) { kotlinx.coroutines.delay((c.expiresAt - System.currentTimeMillis()).coerceAtLeast(0)); pinAuth.expire(c) }
            }
        }
        // Over the YouTube app (Simple mode), the band or a code brings Telly's screen forward; once
        // both are gone, a channel that lives in the YouTube app goes back there.
        appScope.launch {
            kotlinx.coroutines.flow.combine(leave.band, pinAuth.code) { b, c -> b != null || c != null }
                .distinctUntilChanged().drop(1).collect { held ->
                    if (!held) tv.resumeExternal()
                    else if (settings.current().mode == com.ielali.simpletv.data.TvMode.SIMPLE && !tv.appVisible.value) external.bringAppToFront()
                }
        }
        // A TV woken straight back into the YouTube app leaves its live video stalled: retune it.
        // Only with the guard: its service keeps Telly's process awake to hear the wake and lets it
        // start YouTube from the background; a play build relies on being the home app (Later).
        if (guard.available) androidx.core.content.ContextCompat.registerReceiver(
            this,
            object : android.content.BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) { tv.onWake() }
            },
            android.content.IntentFilter(Intent.ACTION_SCREEN_ON),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // Hidden categories hide again when the TV's screen turns off (ADR-036) and when Simple mode starts.
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            object : android.content.BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) { reveal.hide(); tv.onSleep() }
            },
            android.content.IntentFilter(Intent.ACTION_SCREEN_OFF),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        appScope.launch {
            settings.settings.map { it.mode }.distinctUntilChanged().collect {
                // Simple mode has no form: one left open in Full mode closes, and its QR code's token with it.
                if (it == com.ielali.simpletv.data.TvMode.SIMPLE) { reveal.hide(); tvForm.close() }
            }
        }
        appScope.launch {
            secrets.secrets.map { it.pin }.distinctUntilChanged().drop(1).collect { reveal.pinChanged() }
        }
        loader = ProviderLoader(HttpFetcher())
        val db = openTellyDatabase(this)
        catalogs = CatalogRepository(
            this, db, appScope,
            knownProviders = { providers.current().providers.map { it.id }.toSet() },
            lineupSeries = {
                channels.current().channels.mapNotNull { it.playlist }.filter { it.seriesId != null }
                    .groupBy({ it.providerId }, { it.seriesId!! }).mapValues { it.value.toSet() }
            },
            // A restore still unfinished may roll back to the old subscriptions: keep their catalogs.
            sweepStale = { !restarter.blocked },
        )
        catalog = CatalogService(appScope, providers, channels, settings, catalogs, loader)
        meta = MetadataService(this, appScope, providers, catalogs, channels, settings, secrets, loader, TmdbClient(HttpFetcher(readTimeoutMs = 15_000)))
        queue = QueuePlayback(this, catalog, catalogs, providers, meta, settings)
        tv.skipWhenZapping = { ch -> catalog.recentlyFailed(ch.id) }
        ytProgress = com.ielali.simpletv.data.YouTubeProgress(this)
        watch = com.ielali.simpletv.data.WatchStore(
            java.io.File(filesDir, "watch_progress.json"), appScope, known = { providers.find(it) != null }, prune = !restarter.blocked,
        )
        meta.start()
        guide = GuideService(this, appScope, providers, channels, catalogs, settings, HttpFetcher(readTimeoutMs = 15_000), db)
        guide.start()
        val http = HttpFetcher(readTimeoutMs = 20_000)
        ytSuggestions = YouTubeSuggestions(this, appScope, secrets, com.ielali.simpletv.youtube.YouTubeAccount(http, http))
        logos = com.ielali.simpletv.data.LogoService(this, appScope, channels, guide, secrets, ytSuggestions, HttpFetcher(readTimeoutMs = 15_000))
        logos.start()
        catalog.startScheduler(afterRefill = { guide.refresh() })
        // Simple mode always runs the page; Full mode as the household chose (M7), and so does its name.
        if (com.ielali.simpletv.data.ModeRules.pageRuns(settings.current())) ensurePageServer() else localName.paused = true
        // Without the lock some Wi-Fi drivers drop multicast, and questions never arrive.
        multicastLock = runCatching {
            (getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("telly-name").apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
        localName.start()
    }
}
