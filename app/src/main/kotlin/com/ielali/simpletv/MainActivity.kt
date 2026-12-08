package com.ielali.simpletv

import android.content.Context
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withResumed
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import com.ielali.simpletv.guard.KeyLog
import com.ielali.simpletv.guard.KeyLogEntry
import com.ielali.simpletv.data.TvMode
import com.ielali.simpletv.tv.FilmStage
import com.ielali.simpletv.tv.ForgotPinDialog
import com.ielali.simpletv.full.PinPadView
import com.ielali.simpletv.full.SearchTaps
import com.ielali.simpletv.full.SearchView
import com.ielali.simpletv.tv.ShellFocus
import com.ielali.simpletv.config.NetworkAddress
import com.ielali.simpletv.data.SourceType
import com.ielali.simpletv.youtube.YouTubeEmbed
import com.ielali.simpletv.data.playsOnSimpleTv
import com.ielali.simpletv.tv.QueueEmpty
import com.ielali.simpletv.full.Digits
import com.ielali.simpletv.full.FilmDetailsView
import com.ielali.simpletv.full.FilmPlayerView
import com.ielali.simpletv.full.SeriesTaps
import com.ielali.simpletv.full.SeriesView
import com.ielali.simpletv.full.FullPlayer
import com.ielali.simpletv.full.FullYouTubeSession
import com.ielali.simpletv.full.FullYouTubeView
import com.ielali.simpletv.full.TrailerView
import com.ielali.simpletv.youtube.YouTubeEmbed
import com.ielali.simpletv.full.PlayerCover
import com.ielali.simpletv.tv.FullPlayKey
import com.ielali.simpletv.data.YouTubePlayback
import com.ielali.simpletv.full.FullShell
import com.ielali.simpletv.full.Library
import com.ielali.simpletv.full.LibraryTaps
import com.ielali.simpletv.full.LiveTv
import com.ielali.simpletv.full.MineEditView
import com.ielali.simpletv.full.WindowVideo
import com.ielali.simpletv.full.FormTaps
import com.ielali.simpletv.full.PhoneLink
import com.ielali.simpletv.full.TypingForm
import com.ielali.simpletv.tv.FormKind
import com.ielali.simpletv.player.PlaybackState
import com.ielali.simpletv.tv.LibraryItem
import com.ielali.simpletv.tv.LiveChannel
import com.ielali.simpletv.tv.LiveScreen
import com.ielali.simpletv.tv.playKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import com.ielali.simpletv.tv.Tab
import com.ielali.simpletv.full.GuideView
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import com.ielali.simpletv.full.ShellViewModel
import com.ielali.simpletv.tv.ShellAction
import com.ielali.simpletv.tv.LocaleSupport
import com.ielali.simpletv.tv.PlayerScreen
import com.ielali.simpletv.tv.RemoteKey
import com.ielali.simpletv.tv.RemoteKeys
import com.ielali.simpletv.tv.ScreenKeys
import com.ielali.simpletv.tv.TvViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@UnstableApi
class MainActivity : ComponentActivity() {

    private val vm: TvViewModel by viewModels()

    private fun app() = application as SimpleTvApp

    /** Full mode's shell (M3): the tab row, Settings and the TV mode dialog. */
    private val shellVm: ShellViewModel by viewModels()

    /** Taps and TalkBack's activate on Live TV: focus moves into its content first. */
    private val liveActions by lazy {
        val live = shellVm.live
        com.ielali.simpletv.full.LiveActions(
            home = { shellVm.shell.focusLive(); live.chooseHome(it) },
            source = { shellVm.shell.focusLive(); live.chooseSource(it) },
            category = { shellVm.shell.focusLive(); live.chooseCategoryAt(it) },
            channel = { shellVm.shell.focusLive(); live.chooseChannel(it) },
            editFilter = { shellVm.shell.focusLive(); live.editFilter() },
            filter = live::setFilter,
            typing = live::typeFilter,
            hero = { shellVm.shell.focusLive(); live.chooseHero(it) },
            retry = { shellVm.shell.focusLive(); live.chooseRetry() },
            ended = { shellVm.shell.focusLive(); live.chooseEnded(it) },
            emptyBack = { shellVm.shell.focusLive(); live.chooseEmptyBack() },
        )
    }

    /** Taps on a form typed on the TV, and the system keyboard's text and Done. */
    private val formTaps by lazy {
        val form = app().tvForm
        FormTaps(field = form::tapField, connect = form::tapConnect, type = form::type, done = form::doneTyping)
    }

    /** Keys whose press Full mode's shell took, so their release is not passed on either. */
    private val shellKeys = HashSet<Int>()

    private fun rightToLeft() = resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL

    /** What Full mode's Settings shows (M7 slice 4): read only while Settings is the open tab. */
    private fun settingsInfo(
        settings: com.ielali.simpletv.data.AppSettings,
        list: com.ielali.simpletv.data.ProviderList,
        statuses: Map<String, com.ielali.simpletv.data.CatalogStatus>,
    ): com.ielali.simpletv.full.SettingsInfo {
        val app = app()
        val pageOn = com.ielali.simpletv.data.ModeRules.pageRuns(settings)
        val ip = NetworkAddress.lanIp()
        val url = NetworkAddress.configUrl(app.page)
        return com.ielali.simpletv.full.SettingsInfo(
            subscriptions = list.providers.map { p ->
                val status = statuses[p.id] ?: com.ielali.simpletv.data.CatalogStatus()
                com.ielali.simpletv.full.SubscriptionRow(p.name, status.counts[com.ielali.simpletv.data.CatalogType.LIVE], status.lastGood)
            },
            languages = shellVm.settings.languages,
            language = settings.language,
            pageOn = pageOn,
            address = url.removePrefix("http://").trimEnd('/'),
            pageUrl = if (pageOn && ip != null) url else null,
            online = ip != null,
            version = version,
        )
    }

    /** This build's version, for Settings' About. */
    private val version by lazy { runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty() }

    /** Why the PIN pad's panels have no address to give (Q6): no network, or the page is off. */
    private fun padNote(settings: com.ielali.simpletv.data.AppSettings): Int? = when {
        NetworkAddress.lanIp() == null -> R.string.form_offline
        !com.ielali.simpletv.data.ModeRules.pageRuns(settings) -> R.string.settings_phone_off
        else -> null
    }

    /** The TV language from the config page applies to this screen without touching the system language. */
    override fun attachBaseContext(newBase: Context) {
        val language = (newBase.applicationContext as SimpleTvApp).settings.current().language
        super.attachBaseContext(LocaleSupport.wrap(newBase, language))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val app = application as SimpleTvApp
        val mode = app.settings.settings.map { it.mode }.distinctUntilChanged()
            .stateIn(lifecycleScope, SharingStarted.Eagerly, app.settings.current().mode)
        // First run (M7 slice 5) has the screen and the keys on a new TV until it is over.
        val running = app.settings.settings.map { !app.firstRunDone() }.distinctUntilChanged()
            .stateIn(lifecycleScope, SharingStarted.Eagerly, !app.firstRunDone())
        this.running = running
        if (running.value) shellVm.firstRun
        lifecycleScope.launch {
            running.drop(1).collect { r ->
                // First run ended in the mode it already had: that mode's screen is in front now.
                if (!r && mode.value == TvMode.FULL) { shellVm.shell.reset(); shellVm.live.startOn(vm.controller.current.value?.id) }
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) vm.controller.onAppVisible(!r && mode.value == TvMode.SIMPLE)
            }
        }
        // Only Simple mode's screen counts as visible to the channel controller: in Full mode it must not
        // reopen a YouTube channel in the YouTube app over Full mode's screen.
        lifecycleScope.launch {
            mode.drop(1).collect { m ->
                // Full mode opens again on Live TV, not where it was left before Simple mode, with Simple
                // mode's channel in the window.
                if (m == TvMode.FULL) {
                    shellVm.shell.reset(); shellVm.live.startOn(vm.controller.current.value?.id)
                    // What Simple mode played and Live TV does not show (a page preview, say) stops here;
                    // a channel it does show is taken over by the observer below.
                    if (shellVm.live.state.value.playing == null) vm.fullPlay(null)
                } else {
                    // Simple mode has the engine now: no film or series is left open behind it.
                    shellVm.film.close(); shellVm.details.close(); shellVm.show.close()
                    // Nor a PIN half typed: what was typed leaves memory.
                    shellVm.pad.close()
                }
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) vm.controller.onAppVisible(m == TvMode.SIMPLE && !running.value)
            }
        }
        setContent {
            val tvMode by mode.collectAsStateWithLifecycle()
            val firstRun by running.collectAsStateWithLifecycle()
            if (firstRun) {
                FirstRunScreen()
            } else if (tvMode == TvMode.FULL) {
                val code by app.pinAuth.code.collectAsStateWithLifecycle()
                val shellState by shellVm.shell.state.collectAsStateWithLifecycle()
                val liveState by shellVm.live.state.collectAsStateWithLifecycle()
                val playback by vm.engine.state.collectAsStateWithLifecycle()
                val unplayable by shellVm.unplayable.collectAsStateWithLifecycle()
                val guideVersion by shellVm.guideVersion.collectAsStateWithLifecycle()
                val player by shellVm.live.player.state.collectAsStateWithLifecycle()
                val guideState by shellVm.guide.state.collectAsStateWithLifecycle()
                val digits by shellVm.live.player.digits.collectAsStateWithLifecycle()
                val miniList by shellVm.live.player.miniList.state.collectAsStateWithLifecycle()
                val editState by shellVm.live.editor.state.collectAsStateWithLifecycle()
                val ytChannel by shellVm.youtube.channel.collectAsStateWithLifecycle()
                // YouTube's player plays only while Telly is on screen: away, it is let go and its sound stops.
                val lifeState by lifecycle.currentStateAsState()
                val padState by shellVm.pad.state.collectAsStateWithLifecycle()
                val searchState by shellVm.search.state.collectAsStateWithLifecycle()
                val filmsState by shellVm.films.state.collectAsStateWithLifecycle()
                val seriesState by shellVm.series.state.collectAsStateWithLifecycle()
                val filmTaps = remember(shellVm) { libraryTaps(Tab.FILMS) }
                val seriesTaps = remember(shellVm) { libraryTaps(Tab.SERIES) }
                val searchTaps = remember(shellVm) { SearchTaps(shellVm.search::tapKey, shellVm.search::tapFilter, shellVm.shell::tapSearchResult) }
                val hiddenShown by app.reveal.shown.collectAsStateWithLifecycle()
                val filmState by shellVm.film.state.collectAsStateWithLifecycle()
                val detailsState by shellVm.details.state.collectAsStateWithLifecycle()
                val trailerState by shellVm.trailer.state.collectAsStateWithLifecycle()
                val showTitle by shellVm.show.details.collectAsStateWithLifecycle()
                val showState by shellVm.show.state.collectAsStateWithLifecycle()
                val formState by app.tvForm.state.collectAsStateWithLifecycle()
                val settingsPanel by shellVm.settings.state.collectAsStateWithLifecycle()
                val providerList by app.providers.providers.collectAsStateWithLifecycle()
                val statuses by app.catalogs.statuses.collectAsStateWithLifecycle(emptyMap())
                val settingsTaps = remember(shellVm) {
                    com.ielali.simpletv.full.SettingsTaps(
                        section = shellVm.shell::openSettingsItem, list = shellVm.shell::tapSettingsList, confirm = shellVm.settings::tapConfirm,
                    )
                }
                val appSettings by app.settings.settings.collectAsStateWithLifecycle()
                // The phone's way in to the open form: its QR code, or where to turn the page on (Q6).
                // Without a network address there is no QR code to give: the panel says so instead.
                val phone = formState?.let { f ->
                    val online = NetworkAddress.lanIp() != null
                    PhoneLink(
                        url = if (online && com.ielali.simpletv.data.ModeRules.pageRuns(appSettings)) app.formUrl(f.token) else null,
                        address = NetworkAddress.configUrl(app.page).removePrefix("http://").trimEnd('/'),
                        offline = !online,
                    )
                }
                val live = player
                val film = filmState
                val details = detailsState
                val showOpen = showTitle
                val episodes = showState
                // A film playing covers its details, which cover the tab they were opened from.
                val trailer = trailerState
                if (film != null) {
                    FilmPlayerView(film, stalled = playback == PlaybackState.REBUFFERING, tapTrack = shellVm.film::tapTrack, video = { WindowVideo(vm.engine.player, subtitles = true) })
                } else if (trailer != null) {
                    // A film's trailer over its details (M7b slice 5): YouTube's player, nothing over it.
                    TrailerView(
                        trailer, inFront = lifeState.isAtLeast(Lifecycle.State.STARTED),
                        report = { st -> lifecycleScope.launch { shellVm.trailer.report(st) } },
                        watch = shellVm.trailer::tapWatch,
                    )
                } else if (live != null) {
                    FullPlayer(
                        live, digits, nowNext = guideVersion.let { shellVm.nowNext(live.channel) },
                        list = miniList, tapList = shellVm.live.player::tapList,
                        youtube = { m ->
                            val yt = ytChannel
                            // A subscription's entry plays under its catalog key, one of My channels under its lineup id.
                            val mine = yt != null && (yt.id == live.channel.lineupId || yt.id == live.channel.key)
                            if (mine && lifeState.isAtLeast(Lifecycle.State.STARTED)) {
                                FullYouTubeView(yt, live.attempt, shellVm.youtube, m)
                            }
                        },
                        // Anything over full screen: YouTube's player stops rather than be covered (ADR-024, ADR-036).
                        covered = PlayerCover(
                            options = editState.options != null, reorder = editState.reorder != null, signInCode = code != null,
                            pinPad = padState != null, modeDialog = shellState.modeDialog != null,
                            form = formState?.let { it.kind != FormKind.FILTER } == true,
                        ).covered,
                        video = { WindowVideo(vm.engine.player, subtitles = live.channel.queue) },
                    )
                    // Options over full screen (board Options, M7b), and Move's list from them.
                    MineEditView(editState, choose = shellVm.live.editor::chooseAt)
                } else if (details != null) {
                    FilmDetailsView(
                        details, back = if (shellState.tab == Tab.SEARCH) R.string.tab_search else R.string.tab_films,
                        play = shellVm.shell::tapPlay,
                    )
                } else if (showOpen != null && episodes != null) {
                    SeriesView(
                        showOpen, episodes, back = if (shellState.tab == Tab.SEARCH) R.string.tab_search else R.string.tab_series,
                        taps = SeriesTaps(button = { shellVm.shell.tapSeries() }, episode = { shellVm.shell.tapSeries(it) }, season = shellVm.shell::tapSeason),
                    )
                } else FullShell(
                    shellState,
                    onTab = shellVm.shell::selectTab,
                    onSettingsItem = shellVm.shell::openSettingsItem,
                    onMode = { act(shellVm.shell.chooseMode(it).action) },
                    settingsItems = shellVm.shell.settingsItems,
                    hiddenShown = hiddenShown,
                    settingsPanel = settingsPanel,
                    settingsInfo = if (shellState.tab == Tab.SETTINGS) settingsInfo(appSettings, providerList, statuses) else com.ielali.simpletv.full.SettingsInfo(),
                    settingsTaps = settingsTaps,
                    live = {
                        LiveTv(
                            liveState, playback,
                            noSignal = unplayable != null && unplayable == liveState.playing?.key,
                            nowNext = { ch -> guideVersion.let { shellVm.nowNext(ch) } },
                            actions = liveActions,
                            filterPhone = phone.takeIf { formState?.kind == FormKind.FILTER },
                            video = { WindowVideo(vm.engine.player) },
                        )
                    },
                    search = { SearchView(searchState, active = shellState.focus == ShellFocus.CONTENT, taps = searchTaps) },
                    films = { Library(filmsState, filmTaps) },
                    series = { Library(seriesState, seriesTaps) },
                    guide = {
                        GuideView(
                            guideState, onCell = shellVm.guide::chooseCell, onPill = shellVm.guide::tapPill,
                            onCategory = shellVm.guide::chooseCategoryAt, onDismiss = shellVm.guide::closeSwitcher,
                        )
                    },
                    overlay = {
                        MineEditView(editState, choose = shellVm.live.editor::chooseAt)
                        padState?.let { PinPadView(it, address = { NetworkAddress.configUrl(app.page) }, press = shellVm.pad::press, back = shellVm.pad::back, offNote = padNote(appSettings)) }
                    },
                )
                // A form typed on the TV covers the shell (Add subscription, M7).
                formState?.takeIf { it.kind != FormKind.FILTER }?.let { f ->
                    TypingForm(f, phone!!, formTaps)
                }
                if (player == null && digits.isNotEmpty()) {
                    Box(Modifier.fillMaxSize()) { Digits(digits, Modifier.align(Alignment.TopEnd)) }
                }
                code?.let { ForgotPinDialog(it) }
            } else {
                val state by vm.uiState.collectAsStateWithLifecycle()
                PlayerScreen(state = state, vm = vm)
            }
        }
        // Full mode plays the film that is open, else the full-screen channel, else what Live TV's Home
        // shows in its window, and only while one of them is on screen: nothing plays unseen behind a
        // film's details, Sources, Categories or another tab. Nor behind another app or in standby
        // (ADR-028): reading what to play takes a moment, and HOME may come in it. A film or channel
        // asked for just before then starts when Telly is in front again, read anew if Telly was
        // away meanwhile (startInFront), unless something else has been asked for first; stopping
        // never waits. What was read while the PIN showed hidden categories is let go of when
        // they hide again (TvViewModel.fullRevealEnded) and read again here, under the rules as
        // they are then.
        lifecycleScope.launch {
            val titles = combine(
                // A film that cannot be played has nothing for the engine: its screen says so, and
                // nothing starts behind it when the screen is built again for a new language.
                // Nor while "Next" waits between two episodes: the one that ended has nothing more to play.
                shellVm.film.state.map { p -> p?.takeIf { it.stage != FilmStage.UNAVAILABLE && it.stage != FilmStage.NEXT }?.let { FilmPlay(it.film, it.session, it.startMs) } }
                    .distinctUntilChanged { a, b -> a?.key == b?.key },
                combine(shellVm.details.state, shellVm.show.details) { film, show -> film != null || show != null }.distinctUntilChanged(),
                vm.fullRereads,
            ) { film, details, reread -> Triple(film, details, reread) }
            // Nothing of Full mode's plays behind first run either.
            val fullOn = combine(mode, running) { m, r -> m == TvMode.FULL && !r }.distinctUntilChanged()
            combine(fullOn, shellVm.shell.state, shellVm.live.state, shellVm.live.player.state, titles) { on, shell, live, full, (film, details, reread) ->
                val play = when {
                    !on || shell.modeDialog != null -> null
                    film != null -> film
                    full != null -> LivePlay(full.channel, full = true)
                    details -> null
                    shell.tab == Tab.LIVE && live.screen == LiveScreen.HOME -> live.playing?.let(::LivePlay)
                    else -> null
                }
                play to reread
            }.distinctUntilChanged { a, b -> a.first?.key == b.first?.key && a.second == b.second }.collectLatest { (play, _) ->
                if (play is FilmPlay) {
                    shellVm.unplayable.value = null
                    // The film's address is built here, now that Play was pressed, and goes to the engine only.
                    startInFront({
                        try {
                            shellVm.playable(play.film)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }) { playable, revealed ->
                        if (playable == null) {
                            shellVm.film.cannotPlay(play.film.playKey)
                            vm.fullPlay(null)
                        } else {
                            vm.fullPlayFilm(playable, play.startMs, play.session, revealed)
                        }
                    }
                    return@collectLatest
                }
                val ch = (play as? LivePlay)?.channel
                shellVm.touchGuide(ch)
                // Full screen's YouTube player is for full screen's YouTube channel only.
                if (ch == null || !(play as LivePlay).full) shellVm.youtube.clear()
                if (ch == null) {
                    shellVm.unplayable.value = null
                    vm.fullPlay(null)
                    return@collectLatest
                }
                startInFront({ shellVm.catalog.playable(ch) }) { playable, revealed ->
                    shellVm.unplayable.value = ch.key.takeIf { playable == null }
                    // A film or series channel (Q9): full screen plays its queue; Home's window shows its
                    // tile, so resting on its card never moves its place.
                    if (playable != null && playable.playlist != null && playable.playsOnSimpleTv) {
                        shellVm.live.player.canPlay(ch.key)
                        if ((play as LivePlay).full) vm.fullPlayQueue(playable) else vm.fullPlay(null)
                        return@startInFront
                    }
                    // A subscription's YouTube entry (lists carry no address): flagged from its address, so it
                    // plays in YouTube's own player, and a playlist keeps its arrows (ADR-023).
                    if (playable != null && playable.type == SourceType.YOUTUBE) {
                        shellVm.live.player.youtube(ch.key, YouTubeEmbed.isPlaylist(playable.url))
                    }
                    if (playable == null) shellVm.live.player.cannotPlay(ch.key) else shellVm.live.player.canPlay(ch.key)
                    // A YouTube channel full screen plays in its own player (M7b slice 4); the engine stops.
                    if (playable != null && playable.type == SourceType.YOUTUBE && (play as LivePlay).full) shellVm.youtube.show(playable)
                    else shellVm.youtube.clear()
                    vm.fullPlay(playable, revealed)
                }
            }
        }
        // Full screen's Loading, playing and No signal follow the engine, for the channel or film it is on.
        lifecycleScope.launch {
            combine(vm.engine.state, vm.fullPlaying) { st, id -> id to st }.collect { (id, st) ->
                shellVm.live.player.onStream(id, st)
                shellVm.film.onStream(id, st)
            }
        }
        // A film or series channel full screen (Q9): its keys go to its queue, and what it plays comes back.
        // A YouTube playlist's go to its page (ADR-023).
        shellVm.live.player.queueKey = { a ->
            if (shellVm.live.player.state.value?.channel?.playlist == true) shellVm.youtube.move(a) else vm.fullQueueAction(a)
        }
        shellVm.live.player.position = {
            if (shellVm.live.player.state.value?.channel?.playlist == true) shellVm.youtube.positionMs else vm.engine.positionMs()
        }
        // A trailer YouTube will not play here opens in the YouTube app, never a browser (ADR-031, A4).
        shellVm.trailer.openApp = { id -> FullYouTubeSession.openInApp(this, YouTubeEmbed.Target.Video(id)) }
        // YouTube channels go to the YouTube app when the household chose it (M7b slice 4), once per tune.
        shellVm.live.player.youtubeApp = { app.settings.current().youtubePlayback == YouTubePlayback.YOUTUBE_APP }
        lifecycleScope.launch {
            combine(shellVm.live.player.handOff, shellVm.youtube.channel) { h, ch -> h to ch }.collect { (h, ch) ->
                if (h == null || ch == null || (ch.id != h.channel.lineupId && ch.id != h.channel.key)) return@collect
                shellVm.live.player.handedOff(h.token, FullYouTubeSession.openInApp(this@MainActivity, ch))
            }
        }
        lifecycleScope.launch {
            vm.fullQueueView.collect { q ->
                if (q == null) return@collect
                shellVm.live.player.queueEmpty(q.channelId, q.empty?.let { it == QueueEmpty.CHECKING })
                shellVm.live.player.queueState(q.channelId, q.title, q.paused)
            }
        }
        // The film player's pause and skips go to the engine; the view model outlives this screen.
        val tv = vm
        shellVm.film.pause = { tv.fullPause(it) }
        shellVm.film.seek = { tv.fullSeek(it) }
        // Subtitles and soundtrack (plan Q6): the panel's choice is the household's; what the film carries comes back.
        shellVm.film.chooseTrack = { kind, language -> tv.fullChooseTrack(kind, language) }
        lifecycleScope.launch { vm.engine.tracks.collect { shellVm.film.onTracks(vm.engine.playingId, it) } }
        // Where the film is and how long it is, for its banner, while the film is open and Telly is on screen.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                shellVm.film.state.map { it?.film?.playKey }.distinctUntilChanged().collectLatest { key ->
                    while (key != null) {
                        if (vm.fullPlaying.value == key) {
                            val length = vm.engine.player.duration
                            shellVm.film.onProgress(key, vm.engine.positionMs(), if (length == C.TIME_UNSET) 0L else length)
                        }
                        delay(FILM_PROGRESS_MS)
                    }
                }
            }
        }
        // A film's place is read from the engine at the moment it is kept (slice 3).
        shellVm.film.reading = { key ->
            if (vm.fullPlaying.value == key) {
                val length = vm.engine.player.duration
                vm.engine.positionMs() to (if (length == C.TIME_UNSET) 0L else length)
            } else {
                null
            }
        }
        // The film ran to its end: its player closes, and its details show again.
        lifecycleScope.launch { vm.engine.ended.collect { shellVm.film.onEnded(vm.fullPlaying.value) } }
        // Language changed on the config page: rebuild the screen in the new language. The view model,
        // and with it the playing channel, survives the recreation.
        lifecycleScope.launch {
            (application as SimpleTvApp).settings.settings
                .map { it.language }.distinctUntilChanged().drop(1)
                .collect { recreate() }
        }
    }

    /** What Full mode's engine should be on: a live channel, or a film from a place. */
    private sealed interface FullPlay { val key: String }
    /** [full]: full screen, where a film or series channel plays; Home's window shows its tile instead (Q9). */
    private class LivePlay(val channel: LiveChannel, val full: Boolean = false) : FullPlay {
        override val key get() = FullPlayKey.of(channel, full)
    }
    /** [session] tells the same film opened again from the one that was open. */
    private class FilmPlay(val film: LibraryItem, val session: Int, val startMs: Long) : FullPlay {
        override val key get() = "${film.playKey}#$session"
    }

    /** A touch in Films or Series: the shell lets it through on the open tab and focus follows it. */
    private fun libraryTaps(tab: Tab) = LibraryTaps(
        poster = { row, index -> shellVm.shell.touchLibrary(tab) { choose(row, index) } },
        source = { i -> shellVm.shell.touchLibrary(tab) { chooseSource(i) } },
        retry = { shellVm.shell.touchLibrary(tab) { retry() } },
        ended = { button -> shellVm.shell.touchLibrary(tab) { chooseEnded(button) } },
    )

    /** Every remote key comes through here first so nothing in the view tree can steal focus. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Telly's own name for the key (RemoteKeys); the code still finds a caregiver's button.
        val key = RemoteKeys.of(event.keyCode)
        // First run has every named key; nothing typed there reaches the key log (the PIN, a password).
        if (running?.value == true) return firstRunKey(key, event)
        if (app().settings.current().mode == TvMode.FULL) {
            // The sign-in code's dialog keeps every named key; its Done (OK) or BACK closes it, and Full
            // mode's screen stays.
            val code = app().pinAuth.code.value
            if (code != null && code.expiresAt > System.currentTimeMillis() && key != null) {
                // An OK pressed before the code appeared must not act once it is gone.
                shellVm.shell.onOkCancel()
                if (event.action == KeyEvent.ACTION_UP && (key == RemoteKey.OK || key == RemoteKey.BACK)) app().pinAuth.dismissCode()
                return true
            }
            // The page's Remote buttons card finds a spare button in Full mode too; never while the PIN
            // pad is open (what is typed there is the PIN), nor a form (a password, a playlist link).
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && shellVm.pad.state.value == null && !app().tvForm.isOpen) {
                KeyLog.shared.record(
                    KeyLogEntry(System.currentTimeMillis(), event.keyCode, KeyEvent.keyCodeToString(event.keyCode), "app", "HANDLED")
                )
            }
            return fullKey(key, event)
        }
        // Nothing typed into the leave-PIN band reaches the key log: it would be the PIN.
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !app().leave.isOpen) {
            val handled = vm.handles(key, event.keyCode)
            KeyLog.shared.record(
                KeyLogEntry(
                    System.currentTimeMillis(), event.keyCode, KeyEvent.keyCodeToString(event.keyCode),
                    "app", if (handled) "HANDLED" else "SYSTEM",
                )
            )
        }
        // Every release ends the hold its button started, even if its job changed mid-press and the
        // screen no longer keeps it.
        if (event.action == KeyEvent.ACTION_UP) vm.onKeyUp(event.keyCode, if (event.isCanceled) 0L else event.eventTime - event.downTime)
        if (!vm.handles(key, event.keyCode)) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount == 0) vm.onKeyDown(key, event.keyCode) else vm.onKeyRepeat(key)
        }
        return true
    }

    /** A key first run leaves to the system (volume, the keyboard's own): one call, as lint flags each. */
    private fun system(event: KeyEvent): Boolean = super.dispatchKeyEvent(event)

    /** Whether first run is on screen (set in onCreate). */
    private var running: kotlinx.coroutines.flow.StateFlow<Boolean>? = null

    /**
     * First run's keys (M7 slice 5): the TV's form while one is open, else first run's step. OK acts on
     * its press here: nothing in first run is held. While a field is typed OK is the system keyboard's.
     */
    private fun firstRunKey(key: RemoteKey?, event: KeyEvent): Boolean {
        val form = app().tvForm
        if (key == RemoteKey.OK && form.typing) return system(event)
        if (event.action == KeyEvent.ACTION_UP) return shellKeys.remove(event.keyCode) || system(event)
        if (event.action != KeyEvent.ACTION_DOWN) return system(event)
        val repeat = event.repeatCount > 0
        val handled = if (form.hasKeys) form.onKey(key, repeat) else shellVm.firstRun.onKey(key, rightToLeft(), repeat)
        if (!handled) return system(event)
        shellKeys += event.keyCode
        return true
    }

    /** First run's screen: its step, the PIN pad at the PIN step, the TV's form over it while open. */
    @androidx.compose.runtime.Composable
    private fun FirstRunScreen() {
        val app = app()
        val run by shellVm.firstRun.state.collectAsStateWithLifecycle()
        val pad by shellVm.firstRun.pad.state.collectAsStateWithLifecycle()
        val formState by app.tvForm.state.collectAsStateWithLifecycle()
        val providerList by app.providers.providers.collectAsStateWithLifecycle()
        val appSettings by app.settings.settings.collectAsStateWithLifecycle()
        val taps = remember(shellVm) {
            val r = shellVm.firstRun
            com.ielali.simpletv.full.FirstRunTaps(
                language = r::tapLanguage, subscription = r::tapSubscription, who = r::tapWho,
                category = r::tapCategory, channel = r::tapChannel, button = r::tapPickButton,
            )
        }
        val online = NetworkAddress.lanIp() != null
        val pageOn = com.ielali.simpletv.data.ModeRules.pageRuns(appSettings)
        val address = NetworkAddress.configUrl(app.page).removePrefix("http://").trimEnd('/')
        com.ielali.simpletv.full.FirstRunView(
            run, com.ielali.simpletv.data.TvLanguage.SUPPORTED.keys.toList(), providerList.providers.size,
            PhoneLink(url = if (online && pageOn) NetworkAddress.configUrl(app.page) else null, address = address, offline = !online),
            taps,
        )
        if (run.step == com.ielali.simpletv.tv.RunStep.PIN) pad?.let {
            PinPadView(it, address = { NetworkAddress.configUrl(app.page) }, press = shellVm.firstRun.pad::press, back = shellVm.firstRun.pad::back, offNote = padNote(appSettings), firstRun = true)
        }
        formState?.takeIf { it.kind != FormKind.FILTER }?.let { f ->
            TypingForm(f, PhoneLink(url = if (online && pageOn) app.formUrl(f.token) else null, address = address, offline = !online), formTaps)
        }
    }

    /** Full mode: every key the shell has a use for is its; the rest (volume, power...) are the system's. */
    private fun fullKey(named: RemoteKey?, event: KeyEvent): Boolean {
        // A caregiver's Menu button is MENU here too, for remotes without one (ADR-039).
        val key = ScreenKeys.named(named, vm.controller.roleOf(event.keyCode))
        // OK acts on release, so a long press can open a channel's options (ADR-039).
        if (key == RemoteKey.OK) fullOk(event)?.let { return it }
        if (event.action == KeyEvent.ACTION_UP) return shellKeys.remove(event.keyCode) || super.dispatchKeyEvent(event)
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        val r = shellVm.shell.onKey(key, rightToLeft(), repeat = event.repeatCount > 0)
        if (!r.handled) return super.dispatchKeyEvent(event)
        shellKeys += event.keyCode
        act(r.action)
        return true
    }

    /**
     * Full mode's OK: nothing on the press, options on Android's long press, OK on release. Null when
     * the shell did not take it (a release whose press was Simple mode's), for [fullKey] to carry on.
     */
    private fun fullOk(event: KeyEvent): Boolean? {
        val shell = shellVm.shell
        val r = when {
            // Not while the filter's field has the keys: OK is the system keyboard's and the field's.
            event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 -> return if (shell.onOkDown()) true else null
            // A cancelled release: dropped if the shell had the press, else the field's (the filter).
            event.action == KeyEvent.ACTION_UP && event.isCanceled -> return if (shell.onOkCancel()) true else null
            // Android's first repeat comes at its long-press time (and carries FLAG_LONG_PRESS).
            event.action == KeyEvent.ACTION_DOWN -> shell.onOkHeld(rightToLeft())
            event.action == KeyEvent.ACTION_UP -> shell.onOkUp(rightToLeft())
            else -> return null
        }
        if (!r.handled) return null
        act(r.action)
        return true
    }

    /** What the shell asked for, by key or by a tap or TalkBack's activate. */
    private fun act(action: ShellAction?) {
        when (action) {
            // BACK on Live TV's tab: back to the TV's home, as an ordinary app (F5, Q1).
            ShellAction.EXIT -> moveTaskToBack(true)
            ShellAction.SWITCH_TO_SIMPLE -> lifecycleScope.launch {
                if (!app().modes.switchTo(TvMode.SIMPLE).saved) shellVm.shell.switchFailed()
            }
            null -> Unit
        }
    }

    override fun onStart() {
        super.onStart()
        vm.controller.onAppVisible(app().settings.current().mode == TvMode.SIMPLE && app().firstRunDone())
        shellVm.film.screenBack()
    }

    override fun onStop() {
        vm.controller.onAppVisible(false)
        // A number typed just before HOME must not start a stream behind another app.
        shellVm.live.player.cancelDigits()
        // The film playing keeps its place (slice 3), read from the engine before it lets go; nothing
        // more is kept until Telly is back.
        shellVm.film.screenGone()
        // Standby, or another app in front: a live channel gives up its stream until Telly is back.
        vm.engine.onScreenGone()
        // Counted before anything below asks for what to play again: that read is made with Telly gone.
        stops++
        // Telly closed, or another app in front: hidden categories hide again (ADR-036), the pad goes.
        if (!isChangingConfigurations) {
            app().reveal.hide(); shellVm.pad.close()
            // First run's PIN half typed leaves memory too; its pad starts again when Telly is back.
            if (running?.value == true) shellVm.firstRun.screenGone()
            // What the PIN's reveal allowed ends here, not when word of it gets round: Telly may be
            // back in front before a read of the database answers (F4). A channel tuned under it
            // leaves Live TV's screens; a film's details opened under it close, the film with them,
            // and an adult title loses Play; the engine lets go of whatever it was given under it,
            // and what to play is read again when Telly is back.
            shellVm.live.hiddenHid()
            shellVm.recheckTitles()
            vm.fullRevealEnded()
        }
        super.onStop()
    }

    /** Counts the times Telly left the screen. */
    private var stops = 0

    /**
     * Reads what to play and starts it, only while Telly is in front (nothing starts unseen, ADR-028)
     * and only with what was read under the rules as they are: a read Telly left during, or one
     * made while the PIN showed hidden categories that have hidden since (the TV's screen turning off
     * hides them before Telly is told it left), is made again, so what the PIN allowed is not played
     * once they have hidden (F4, ADR-036). A read made before Telly was first in front stands.
     * [start] hears whether hidden categories were shown for the read.
     */
    private suspend fun <T> startInFront(read: suspend () -> T, start: (T, revealed: Boolean) -> Unit) {
        while (true) {
            val before = stops
            val revealed = app().reveal.shown.value
            val got = read()
            val started = withResumed {
                val stands = before == stops && (!revealed || app().reveal.shown.value)
                if (stands) start(got, revealed)
                stands
            }
            if (started) return
        }
    }

    override fun onResume() {
        super.onResume()
        vm.onScreenResumed()
    }

    private companion object {
        /** How often the film's banner hears where the film is. */
        const val FILM_PROGRESS_MS = 500L
    }

    override fun onPause() {
        // Keep audio running only while visible; a set-top box going to standby should go quiet.
        vm.engine.player.playWhenReady = false
        super.onPause()
    }
}
