package com.ielali.simpletv

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import com.ielali.simpletv.boot.RestartReceiver
import com.ielali.simpletv.data.RestoreJournal
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.ielali.simpletv.config.ConfigServer
import com.ielali.simpletv.config.MdnsResponder
import com.ielali.simpletv.config.NetworkAddress
import com.ielali.simpletv.config.PageAddress
import com.ielali.simpletv.data.CatalogRepository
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

    /** The activity in front, if Telly's is: a restore restarts its task from there. */
    @Volatile private var resumed: java.lang.ref.WeakReference<Activity>? = null

    /**
     * After "Replace" staged an import (ADR-037): ends this process so the next start puts the backup in
     * place before anything reads the files. With Telly's screen in front, its task is restarted from
     * the activity (a foreground start, allowed in both flavours), so the screen comes straight back.
     * Otherwise (the YouTube app in front, or the TV asleep) an alarm a second later wakes Telly's own
     * receiver, which starts the process, and with it the page and, in sideload, the guard; whatever
     * was in front stays there. The short delay lets the page's answer leave first.
     */
    fun restartForRestore() {
        appScope.launch {
            delay(RESTART_DELAY_MS)
            val activity = resumed?.get()?.takeIf { !it.isFinishing }
            if (activity != null) {
                runCatching { activity.startActivity(Intent.makeRestartActivityTask(activity.componentName)) }
                    .onFailure { scheduleRestart() }
            } else {
                scheduleRestart()
            }
            Process.killProcess(Process.myPid())
        }
    }

    // Exact only where it needs no permission (below Android 12) or the TV granted it; otherwise an
    // inexact alarm, which Android delivers a few seconds late on a TV that is awake.
    @SuppressLint("MissingPermission")
    private fun scheduleRestart() {
        val am = getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            this, 0, Intent(this, RestartReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val at = SystemClock.elapsedRealtime() + 1_000L
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
        } else {
            am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // An import staged before the restart goes in place first, before any store reads its file.
        runCatching { RestoreJournal(filesDir).complete() }
            .onSuccess { if (it.isNotEmpty()) Log.i("SimpleTvBackup", "Restored ${it.size} files from a backup") }
            .onFailure { Log.e("SimpleTvBackup", "Could not finish a restore", it) }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) { resumed = java.lang.ref.WeakReference(activity) }
            override fun onActivityPaused(activity: Activity) { if (resumed?.get() === activity) resumed = null }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        channels = ChannelRepository(this)
        settings = SettingsRepository(this)
        providers = ProviderRepository(this)
        // A debug build beside the release app never turns its own guard on (S8, BootTakeover).
        guard = YieldingGuard(GuardFactory.create(this)) {
            BootTakeover.yieldsToRelease(packageName) { pkg -> runCatching { packageManager.getPackageInfo(pkg, 0) }.isSuccess }
        }
        guard.ensureEnabledIfWanted(settings.current().guardEnabled)
        tv = TvController(appScope, channels.channels, settings.settings, ExternalPlayer(this), PrefsLastChannelStore(this), GuardState,
            clock = System::currentTimeMillis)
        secrets = SecretsStore(this)
        loader = ProviderLoader(HttpFetcher())
        catalogs = CatalogRepository(this)
        catalog = CatalogService(appScope, providers, channels, settings, catalogs, loader)
        meta = MetadataService(this, appScope, providers, catalogs, channels, settings, secrets, loader, TmdbClient(HttpFetcher(readTimeoutMs = 15_000)))
        queue = QueuePlayback(this, catalog, catalogs, providers, meta, settings)
        tv.skipWhenZapping = { ch -> catalog.recentlyFailed(ch.id) }
        ytProgress = com.ielali.simpletv.data.YouTubeProgress(this)
        meta.start()
        guide = GuideService(this, appScope, providers, channels, catalogs, settings, HttpFetcher(readTimeoutMs = 15_000))
        guide.start()
        val http = HttpFetcher(readTimeoutMs = 20_000)
        ytSuggestions = YouTubeSuggestions(this, appScope, secrets, com.ielali.simpletv.youtube.YouTubeAccount(http, http))
        logos = com.ielali.simpletv.data.LogoService(this, appScope, channels, guide, secrets, ytSuggestions, HttpFetcher(readTimeoutMs = 15_000))
        logos.start()
        catalog.startScheduler()
        configServer = ConfigServer(this, page).also { it.start() }
        // Without the lock some Wi-Fi drivers drop multicast, and questions never arrive.
        multicastLock = runCatching {
            (getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("telly-name").apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
        localName.start()
    }

    private companion object {
        /** Long enough for the page's answer to "Replace" to leave the TV. */
        const val RESTART_DELAY_MS = 800L
    }
}
