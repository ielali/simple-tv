package com.ielali.simpletv

import android.app.Application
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
import kotlinx.coroutines.launch
import com.ielali.simpletv.data.AppSettings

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

    /**
     * After an import wrote its files (each store already reads its new file, and the TV follows the
     * lineup by itself): turn the guard on or off as the backup says, drop YouTube's token for the old
     * sign-in, and fetch the subscriptions' lists, the guide and the film checks again, as saving
     * subscriptions does. Caches stay as they are; these refreshes replace them.
     */
    suspend fun afterRestore(restored: Set<String>, settingsBefore: AppSettings) {
        val now = settings.current()
        if (now.guardEnabled != settingsBefore.guardEnabled) guard.apply(now.guardEnabled)
        if ("secrets.json" in restored) ytSuggestions.forgetSession()
        if ("providers.json" in restored) providers.current().providers.forEach { catalog.refreshAsync(it.id) }
        appScope.launch {
            runCatching { guide.refresh(force = true) }
            runCatching { meta.checkChannels() }
        }
    }

    override fun onCreate() {
        super.onCreate()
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
}
