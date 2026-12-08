package com.ielali.simpletv.tv

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.ielali.simpletv.SimpleTvApp
import com.ielali.simpletv.config.NetworkAddress
import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.data.ChannelList
import com.ielali.simpletv.data.NowNext
import com.ielali.simpletv.data.SettingsMerge
import com.ielali.simpletv.data.QueuePlayback
import com.ielali.simpletv.data.SourceType
import com.ielali.simpletv.data.playsOnSimpleTv
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import com.ielali.simpletv.player.PlaybackEngine
import com.ielali.simpletv.player.PlaybackState
import com.ielali.simpletv.player.QueueKeys
import com.ielali.simpletv.player.TrackPicker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TvUiState(
    val channels: List<Channel> = emptyList(),
    val current: Channel? = null,
    val pendingDigits: String = "",
    val bannerVisible: Boolean = false,
    val settingsVisible: Boolean = false,
    val playback: PlaybackState = PlaybackState.IDLE,
    val configUrl: String = "",
    /** The current YouTube channel plays in the YouTube app; this screen only shows a holding card. */
    val youtubeInApp: Boolean = false,
    /** Film or episode now playing on a film/series channel. */
    val nowTitle: String? = null,
    /** Holding MENU to leave Simple mode: the PIN band (S6). The TV never shows the PIN itself (A8). */
    val leaveBand: LeaveBand? = null,
    /** The one-time sign-in code the page asked for (ADR-033). */
    val signInCode: com.ielali.simpletv.config.PinAuth.OneTimeCode? = null,
    /** A film or episode paused with OK. */
    val paused: Boolean = false,
    /** Live channels: what is on now and next, from the TV guide. */
    val guide: NowNext? = null,
    /** The channel list (ADR-022): the highlighted row while it is open, and that channel's guide. */
    val listIndex: Int? = null,
    val listGuide: NowNext? = null,
    /** The list's preview window shows the highlighted channel's picture (the player is playing it). */
    val previewOn: Boolean = false,
    /** A one-line hint under the banner: how the remote works on this channel, or how to undo a skip. */
    val hint: TvHint? = null,
    /** The YouTube playlist on screen has stopped playing (errors one after another). */
    val ytProblem: Boolean = false,
    /** A film or series channel with nothing to play: still checking its films, or none at all. */
    val queueEmpty: QueueEmpty? = null,
    /** Until when the home guard is paused (0 = not paused). */
    val guardPausedUntil: Long = 0L,
    val showClock: Boolean = true,
    val clockSize: com.ielali.simpletv.data.ClockSize = com.ielali.simpletv.data.ClockSize.SMALL,
)

enum class TvHint { CONTROLS, SKIPPED }
enum class QueueEmpty { CHECKING, NOTHING }

/** Full mode's film or series channel ([TvViewModel.fullQueueView]): what plays, paused, or nothing yet. */
data class FullQueueView(val channelId: String, val title: String?, val paused: Boolean, val empty: QueueEmpty?)

/** Screen adapter: video surface and the settings overlay. Channel state lives in [TvController]. */
@UnstableApi
class TvViewModel(app: Application) : AndroidViewModel(app) {

    private val simpleTv = app as SimpleTvApp
    val controller: TvController = simpleTv.tv
    val engine = PlaybackEngine(app)

    private val settingsVisible = MutableStateFlow(false)
    private val paused = MutableStateFlow(false)

    /**
     * The channel the player is playing: the current one, or one previewed in the channel list. There
     * is one player, so a preview replaces the channel (most IPTV accounts allow a single stream).
     */
    private val playing = MutableStateFlow<String?>(null)
    /** A live channel playing in the preview window; OK on it carries on without tuning again. */
    private var previewedId: String? = null

    private val hint = MutableStateFlow<TvHint?>(null)
    private var hintJob: kotlinx.coroutines.Job? = null
    private val ytProblem = MutableStateFlow<String?>(null)
    private val queueEmpty = MutableStateFlow<QueueEmpty?>(null)
    private var emptyRetry: kotlinx.coroutines.Job? = null
    /** Right on a film, series or playlist: what was skipped and where, so Left can bring it back for 5 s. */
    private var skipped: Skip? = null

    /** What Right skipped on [channelId]: [itemId] at [positionMs], at [at] (wall clock). */
    private data class Skip(val channelId: String, val itemId: String, val positionMs: Long, val at: Long)

    /** YouTube playlist channels (ADR-023): the video playing (channel id to title), where, and commands. */
    private val ytNow = MutableStateFlow<Pair<String, String>?>(null)
    @Volatile private var ytPositionMs = 0L
    @Volatile private var ytPauseAsked = false
    private val _ytCommands = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)
    val ytCommands: kotlinx.coroutines.flow.SharedFlow<String> = _ytCommands

    val uiState: StateFlow<TvUiState> = combine(
        simpleTv.channels.channels, controller.current, controller.tuner.pendingDigits, controller.bannerVisible,
        settingsVisible, engine.state, simpleTv.settings.settings, controller.externalUnavailable,
        simpleTv.queue.nowTitle, simpleTv.leave.band, paused, simpleTv.guide.version, controller.listIndex,
        playing, ytNow, hint, ytProblem, queueEmpty, simpleTv.pinAuth.code,
    ) { values ->
        val current = values[1] as Channel?
        @Suppress("UNCHECKED_CAST")
        val now = values[8] as Pair<String, String>?
        val sorted = (values[0] as ChannelList).sorted()
        val listIndex = (values[12] as Int?)?.takeIf { it in sorted.indices }
        TvUiState(
            channels = sorted,
            current = current,
            pendingDigits = values[2] as String,
            bannerVisible = values[3] as Boolean,
            settingsVisible = values[4] as Boolean,
            playback = values[5] as PlaybackState,
            configUrl = NetworkAddress.configUrl(simpleTv.page),
            youtubeInApp = controller.usesExternalPlayer(current),
            nowTitle = now?.takeIf { it.first == current?.id && current.playlist != null }?.second
                ?: (values[14] as Pair<*, *>?)?.takeIf { it.first == current?.id }?.second as String?,
            leaveBand = values[9] as LeaveBand?,
            signInCode = values[18] as com.ielali.simpletv.config.PinAuth.OneTimeCode?,
            paused = values[10] as Boolean,
            guide = current?.let { simpleTv.guide.nowNext(it) },
            listIndex = listIndex,
            listGuide = listIndex?.let { simpleTv.guide.nowNext(sorted[it]) },
            previewOn = listIndex != null && sorted[listIndex].playsOnSimpleTv && values[13] == sorted[listIndex].id,
            hint = values[15] as TvHint?,
            ytProblem = values[16] != null && values[16] == current?.id,
            queueEmpty = values[17] as QueueEmpty?,
            guardPausedUntil = com.ielali.simpletv.guard.GuardPause.shownUntil(values[6] as com.ielali.simpletv.data.AppSettings, simpleTv.guard.available),
            showClock = (values[6] as com.ielali.simpletv.data.AppSettings).showClock,
            clockSize = (values[6] as com.ielali.simpletv.data.AppSettings).clockSize,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, TvUiState())

    /** Logos the TV found for channels without one (ADR-027), by channel id. */
    val foundLogos: StateFlow<Map<String, String>> = simpleTv.logos.found
        .map { m -> m.mapNotNull { (id, f) -> f.url?.takeIf { !f.off }?.let { id to it } }.toMap() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** The film/series channel and item playing now, so progress is saved against the right one. */
    private var queueItem: Pair<Channel, String>? = null

    init {
        // Hidden categories hide again: Full mode's engine lets go of what the PIN's reveal allowed.
        viewModelScope.launch { simpleTv.reveal.shown.collect { shown -> if (!shown) fullRevealEnded() } }
        // The leave-PIN band replaces the settings card and the channel list.
        viewModelScope.launch {
            simpleTv.leave.band.collect { b -> if (b != null) { settingsVisible.value = false; controller.closeList() } }
        }
        // A sign-in code replaces the channel list, which would otherwise time out under it and reopen YouTube.
        viewModelScope.launch {
            simpleTv.pinAuth.code.collect { c -> if (c != null) { settingsVisible.value = false; controller.closeList() } }
        }
        // Streams and film/series channels play on this screen; YouTube uses the WebView or the YouTube app.
        viewModelScope.launch {
            // Only Simple mode plays its channel on this screen: in Full mode the channel waits, and Full
            // mode's video window has the engine (fullPlay).
            // Nor behind first run (M7 slice 5): a new TV plays nothing until it is over.
            combine(controller.current, simpleTv.settings.settings.map { it.mode == com.ielali.simpletv.data.TvMode.SIMPLE && simpleTv.firstRunDone() }.distinctUntilChanged()) { ch, simple ->
                ch to simple
            }.collectLatest { (ch, simple) ->
                // Simple mode takes the engine: Full mode's item goes before anything is read here.
                if (simple) fullHandsOver()
                // In Full mode a lineup edit moves Simple's channel too: Full mode's film channel keeps its queue.
                if (!simple && fullQueue != null) return@collectLatest
                saveQueueProgress()
                if (!simple) { leaveQueueItem(); return@collectLatest }
                ch?.let { c -> viewModelScope.launch { runCatching { simpleTv.guide.touch(c) } } }
                // OK on a live channel already playing in the list's preview window: no new tuning.
                if (ch != null && ch.type == SourceType.STREAM && ch.id == previewedId && ch.id == playing.value) {
                    previewedId = null
                    return@collectLatest
                }
                previewedId = null
                ytPositionMs = 0L; ytPauseAsked = false
                ytProblem.value = null; skipped = null
                playChannel(ch)
                ch?.let(::maybeTeach)
            }
        }
        // The channel list: it replaces the settings card. Once the viewer rests on a channel for a moment,
        // the preview window plays it and the guide is asked about it. Closed without choosing, the channel
        // that was on comes back.
        viewModelScope.launch {
            var open = false
            var openedOn: String? = null
            controller.listIndex.collectLatest { i ->
                if (i == null) {
                    if (!open) return@collectLatest
                    open = false
                    val cur = controller.current.value
                    if (cur?.id == openedOn && playing.value != expected(cur) && simpleMode()) {
                        previewedId = null
                        playChannel(cur)
                    }
                    return@collectLatest
                }
                if (!open) {
                    open = true
                    openedOn = controller.current.value?.id
                    settingsVisible.value = false
                }
                delay(PREVIEW_DELAY_MS)
                val ch = controller.listChannel() ?: return@collectLatest
                viewModelScope.launch { runCatching { simpleTv.guide.touch(ch) } }
                preview(ch)
            }
        }
        // Tell the config page what subtitles and soundtracks the film on screen has, under what the
        // engine plays: a film channel's id, or a Full-mode film's play key, which no channel has.
        viewModelScope.launch {
            engine.tracks.collect { r ->
                val id = engine.playingId
                simpleTv.nowTracks.value = if (r != null && id != null) id to r else null
            }
        }
        // The household's subtitles and soundtrack changed (Full mode's panel, or the page): the film
        // or episode playing in Full mode takes them at once. Film channels keep their own (plan Q6).
        viewModelScope.launch {
            simpleTv.settings.settings.map { it.filmTracks }.distinctUntilChanged().drop(1).collect { wish ->
                if (!simpleMode() && fullFilmId != null && engine.playingId == fullFilmId) engine.retrack(wish)
            }
        }
        // Moves asked for on the config page (next, back to the start, pause, a chosen item).
        viewModelScope.launch {
            simpleTv.queue.commands.collect { c ->
                val ch = queueOwner() ?: return@collect
                if (ch.id != c.channelId || ch.playlist == null) return@collect
                if (c.reload) playQueued(ch, simpleTv.queue.current(ch), banner = true)
                else c.action?.let { queueAction(ch, it) }
            }
        }
        // The page edits Full mode's film or series channel: its queue follows the rules as saved.
        viewModelScope.launch { simpleTv.channels.channels.collect { l -> if (!simpleMode()) fullQueueEdited(l.channels) } }
        // A film or episode finished: move to the next one in the queue.
        viewModelScope.launch {
            engine.ended.collect {
                val ch = queueOwner() ?: return@collect
                if (ch.playlist == null || playing.value != ch.id) return@collect
                val next = simpleTv.queue.advance(ch)
                if (owns(ch)) playQueued(ch, next)
            }
        }
        // Remember where a film or episode stopped, so the channel resumes there.
        viewModelScope.launch {
            while (true) {
                delay(15_000)
                if (engine.state.value == PlaybackState.PLAYING) saveQueueProgress()
            }
        }
        // Flag channels that keep failing for the lineup page; clear the flag once they play.
        viewModelScope.launch {
            engine.state.collectLatest { st ->
                // Only lineup channels carry the flag; Full mode's catalog channels are not on that page.
                val id = playing.value?.takeIf { !it.startsWith("item:") } ?: return@collectLatest
                when (st) {
                    PlaybackState.PLAYING -> simpleTv.catalog.reportPlayed(id)
                    PlaybackState.ERROR -> {
                        delay(20_000)
                        if (playing.value == id) simpleTv.catalog.reportFailed(id)
                    }
                    else -> Unit
                }
            }
        }
    }

    /** A YouTube playlist channel on this screen: Right, Left and OK move through it like a series. */
    private fun ytPlaylistChannel(): Channel? = controller.current.value?.takeIf {
        it.type == SourceType.YOUTUBE && com.ielali.simpletv.youtube.YouTubeEmbed.isPlaylist(it.url) && !controller.usesExternalPlayer(it)
    }

    /** Where a playlist channel left off, for its player page. */
    fun ytStart(ch: Channel): com.ielali.simpletv.youtube.YouTubeEmbed.Resume? =
        simpleTv.ytProgress.get(ch.id)?.let { com.ielali.simpletv.youtube.YouTubeEmbed.Resume(it.index, it.videoId, it.seconds) }

    /** The playlist page reports what plays (from the WebView's thread). */
    fun onYtReport(channelId: String, index: Int, videoId: String, title: String, seconds: Int, state: Int) {
        viewModelScope.launch {
            if (controller.current.value?.id != channelId) return@launch
            ytPositionMs = seconds * 1000L
            if (title.isNotBlank()) ytNow.value = channelId to title
            if (state == YT_STUCK) { ytProblem.value = channelId; return@launch }
            if (state == YT_PLAYING) { ytPauseAsked = false; paused.value = false; ytProblem.value = null } else if (state == YT_PAUSED && ytPauseAsked) paused.value = true
            if (videoId.isNotBlank() && index >= 0) {
                runCatching { simpleTv.ytProgress.save(channelId, com.ielali.simpletv.data.YouTubeProgress.Spot(index, videoId, seconds, System.currentTimeMillis())) }
            }
        }
    }

    private fun ytAction(a: QueueKeys.Action) {
        val id = controller.current.value?.id
        val undo = a == QueueKeys.Action.PREVIOUS && skipped?.let { it.channelId == id && System.currentTimeMillis() - it.at < UNDO_MS } == true
        val cmd = when {
            undo -> "undo"
            else -> ytCmd(a)
        }
        skipped = if (a == QueueKeys.Action.NEXT && id != null) Skip(id, "", 0L, System.currentTimeMillis()) else null
        when (cmd) {
            "pause" -> { ytPauseAsked = true; paused.value = true }
            "play" -> { ytPauseAsked = false; paused.value = false }
            "next" -> { ytPauseAsked = false; paused.value = false; teach(TvHint.SKIPPED, UNDO_MS) }
            "prev", "restart", "undo" -> { ytPauseAsked = false; paused.value = false; controller.showBanner() }
        }
        _ytCommands.tryEmit(cmd)
    }

    private fun ytCmd(a: QueueKeys.Action): String {
        return when (a) {
            QueueKeys.Action.NEXT -> "next"
            QueueKeys.Action.PREVIOUS -> "prev"
            QueueKeys.Action.RESTART -> "restart"
            QueueKeys.Action.TOGGLE_PAUSE -> if (paused.value) "play" else "pause"
            QueueKeys.Action.PAUSE -> "pause"
            QueueKeys.Action.PLAY -> "play"
            QueueKeys.Action.FORWARD -> "fwd"
            QueueKeys.Action.BACK -> "back"
        }
    }

    /** Shows a hint line under the banner for [ms]. */
    private fun teach(h: TvHint, ms: Long) {
        hint.value = h
        controller.showBanner(ms)
        hintJob?.cancel()
        hintJob = viewModelScope.launch { delay(ms); hint.value = null }
    }

    /** Once a day, a film, series or playlist channel says how the remote works on it. */
    private fun maybeTeach(ch: Channel) {
        val moves = ch.playlist != null || (ch.type == SourceType.YOUTUBE && com.ielali.simpletv.youtube.YouTubeEmbed.isPlaylist(ch.url))
        if (!moves) { hint.value = null; return }
        val prefs = getApplication<Application>().getSharedPreferences("hints", android.content.Context.MODE_PRIVATE)
        val today = (System.currentTimeMillis() / 86_400_000L).toInt()
        if (prefs.getInt("controls_day", -1) == today) return
        prefs.edit().putInt("controls_day", today).apply()
        teach(TvHint.CONTROLS, 10_000L)
    }

    /**
     * Full mode's video window (M3 slice 4): plays [ch] on the same engine, or nothing. Only in Full
     * mode; Simple mode's channel, and the switch back to it, are left to the collector above.
     * [revealed]: [ch] was read while the PIN showed hidden categories (see [fullRevealEnded]).
     */
    fun fullPlay(ch: Channel?, revealed: Boolean = false) {
        if (simpleMode()) return
        viewModelScope.launch {
            if (simpleMode()) return@launch
            leaveFullQueue()
            previewedId = null
            if (ch != null && ch.type == SourceType.STREAM) {
                if (playing.value == ch.id && engine.state.value != PlaybackState.IDLE) {
                    fullRevealed = fullRevealed || revealed
                    _fullPlaying.value = ch.id
                    return@launch
                }
                playing.value = ch.id
                fullRevealed = revealed
                engine.play(ch)
                _fullPlaying.value = ch.id
            } else {
                playing.value = null
                fullRevealed = false
                engine.stop()
                _fullPlaying.value = null
            }
        }
    }

    /**
     * Full mode's film player (M5 slice 2): plays [ch], a film read with its address, from [startMs] on
     * the same engine. Only in Full mode, as [fullPlay]; closing the film is fullPlay(null). [session]
     * tells this opening of the film from the last: asked again for the one already playing (the
     * screen was rebuilt for a new language), the film carries on where it is. [revealed] as in
     * [fullPlay].
     */
    fun fullPlayFilm(ch: Channel, startMs: Long, session: Int, revealed: Boolean = false) {
        if (simpleMode()) return
        viewModelScope.launch {
            if (simpleMode()) return@launch
            if (playing.value == ch.id && filmSession == session && engine.state.value != PlaybackState.IDLE) {
                fullRevealed = fullRevealed || revealed
                _fullPlaying.value = ch.id
                return@launch
            }
            leaveFullQueue()
            previewedId = null
            playing.value = ch.id
            filmSession = session
            fullFilmId = ch.id
            fullRevealed = revealed
            engine.play(ch, ch.url, ch.headers, startMs, live = false, tracks = simpleTv.settings.current().filmTracks)
            _fullPlaying.value = ch.id
        }
    }

    /**
     * Full mode's full screen on a film or series channel of My channels (M5 slice 5, Q9): its queue
     * plays from where it stopped, as in Simple mode, with the same place, rules and keys
     * ([fullQueueAction]). Asked again for the channel already playing (the screen was rebuilt), it
     * carries on. Only in Full mode; closing it is fullPlay(null).
     */
    fun fullPlayQueue(ch: Channel) {
        if (simpleMode()) return
        viewModelScope.launch {
            if (simpleMode()) return@launch
            if (fullQueue?.id == ch.id && playing.value == ch.id) {
                _fullPlaying.value = ch.id
                return@launch
            }
            leaveFullQueue()
            previewedId = null
            filmSession = null
            fullRevealed = false
            fullQueue = ch
            playing.value = ch.id
            _fullPlaying.value = ch.id
            val item = simpleTv.queue.current(ch)
            // Simple mode or Home may have taken the engine while the episodes were read.
            if (owns(ch)) playQueued(ch, item)
        }
    }

    /** [ch] still has the engine: Simple mode's channel, or Full mode's film or series channel. */
    private fun owns(ch: Channel): Boolean = queueOwner()?.id == ch.id && playing.value == ch.id

    /** Right, Left, OK and the media keys on Full mode's film or series channel (ADR-019). */
    fun fullQueueAction(a: QueueKeys.Action) {
        if (simpleMode()) return
        fullQueue?.let { queueAction(it, a) }
    }

    /**
     * The page changed Full mode's film or series channel while it plays (its rules, its name): the
     * queue goes on under the rules as saved, from where it stopped, as Simple mode's does.
     */
    private fun fullQueueEdited(list: List<Channel>) {
        val was = fullQueue ?: return
        val now = list.firstOrNull { it.id == was.id } ?: return
        if (now == was || now.playlist == null || !now.playsOnSimpleTv) return
        fullQueue = now
        viewModelScope.launch {
            saveQueueProgress()
            leaveQueueItem()
            val item = simpleTv.queue.current(now)
            if (fullQueue === now && owns(now)) playQueued(now, item)
        }
    }

    /** Full mode's film or series channel leaves the engine: where it stopped is kept first. */
    private suspend fun leaveFullQueue() {
        if (fullQueue != null) saveQueueProgress()
        fullQueue = null
        leaveQueueItem()
    }

    /** The film or series channel Full mode's full screen plays, if any. */
    private var fullQueue: Channel? = null

    /** Whose queue plays: Simple mode's channel, or Full mode's film or series channel. */
    private fun queueOwner(): Channel? = if (simpleMode()) controller.current.value else fullQueue

    /** What Full mode's film or series channel shows: the film or episode, paused, or nothing to play yet. */
    val fullQueueView: StateFlow<FullQueueView?> by lazy {
        combine(_fullPlaying, simpleTv.queue.nowTitle, paused, queueEmpty) { id, now, p, empty ->
            val ch = fullQueue?.takeIf { it.id == id } ?: return@combine null
            FullQueueView(ch.id, now?.takeIf { it.first == ch.id }?.second, p, empty)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    }

    /**
     * Hidden categories have hidden again (ADR-036): Telly left the screen, the TV's screen turned
     * off, the page changed the PIN, or the household hid them. Full mode's engine lets go, here and
     * now, of a channel or film it was given while the PIN showed them, so it does not carry on with
     * it for a moment, or when Telly is back (F4), whatever a read of the database says later. The
     * screen then reads what to play again, under the rules as they are ([fullRereads]). Called as
     * the reveal ends wherever that happens (init), and by the screen as it leaves.
     *
     * It ends too when the page switches the TV to Simple mode, and word of that may get here before
     * Simple mode has taken the engine: the engine lets go all the same, since Simple mode's own
     * channel may come only after a read (a film channel's place). Simple mode's channel is never
     * touched: [fullRevealed] is true only while Full mode's item has the engine ([fullHandsOver]).
     */
    fun fullRevealEnded() {
        if (!fullRevealed) return
        fullRevealed = false
        playing.value = null
        engine.stop()
        _fullPlaying.value = null
        _fullRereads.value++
    }

    /**
     * Simple mode takes the engine (the page switched the mode): what Full mode's engine had is no
     * longer Full mode's. One given while the PIN showed hidden categories stops here, not when
     * Simple mode's channel has been read, and not when word that they hid gets round.
     */
    private fun fullHandsOver() {
        // Simple mode's collector keeps where Full mode's film stopped (saveQueueProgress) before it reads its own.
        fullQueue = null
        if (fullRevealed) {
            playing.value = null
            engine.stop()
        }
        fullRevealed = false
        _fullPlaying.value = null
    }

    private val _fullRereads = MutableStateFlow(0)
    /** Bumped when Full mode's engine let go of what it had ([fullRevealEnded]): the screen reads what to play again. */
    val fullRereads: StateFlow<Int> = _fullRereads

    /**
     * What Full mode's engine has was read while the PIN showed hidden categories. Kept here with the
     * engine: the screen may be built again while it plays. Never true once Simple mode has the engine.
     */
    private var fullRevealed = false

    /** Which opening of a film Full mode's engine is on (see [fullPlayFilm]). */
    private var filmSession: Int? = null

    /** The film or episode Full mode last put on the engine; it is still there while engine.playingId is this. */
    private var fullFilmId: String? = null

    /**
     * The viewer chose subtitles or a soundtrack in the film player's panel (plan Q6): the household's
     * choice for every film and series, kept in settings.json; the collector above applies it.
     */
    fun fullChooseTrack(kind: TrackKind, language: String?) {
        viewModelScope.launch {
            try {
                simpleTv.settings.update { s ->
                    SettingsMerge.sanitize(if (kind == TrackKind.SUBTITLES) s.copy(filmSubtitles = language) else s.copy(filmAudio = language))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // settings.json could not be written (a full disk): the film playing still takes the
                // choice, which lasts until it closes, and playback never stops for it (A2).
                android.util.Log.w("SimpleTvPlayback", "film tracks not saved: ${e.javaClass.simpleName}")
                val now = simpleTv.settings.current()
                val wish = if (kind == TrackKind.SUBTITLES) now.filmTracks.copy(subtitles = language) else now.filmTracks.copy(audio = language)
                if (!simpleMode() && fullFilmId != null && engine.playingId == fullFilmId) engine.retrack(wish)
            }
        }
    }

    /** The film player's pause and carry on. A paused film stays paused when the TV comes back from standby. */
    fun fullPause(pause: Boolean) {
        if (simpleMode()) return
        paused.value = pause
        engine.player.playWhenReady = !pause
    }

    /** The film player's skip: the picture jumps to [positionMs]. */
    fun fullSeek(positionMs: Long) {
        if (!simpleMode()) engine.seekTo(positionMs)
    }

    private val _fullPlaying = MutableStateFlow<String?>(null)
    /**
     * The channel Full mode's engine is on (a lineup id, or a catalog channel's key), set once the
     * engine has it, so [PlaybackEngine.state] always describes this channel and not the last one.
     */
    val fullPlaying: StateFlow<String?> = _fullPlaying.asStateFlow()

    /** Only Simple mode plays on this screen for now; Full mode's screens come with their own player. */
    private fun simpleMode() = simpleTv.settings.current().mode == com.ielali.simpletv.data.TvMode.SIMPLE

    /** What the player should be playing for [ch]: its id when it plays on this screen. */
    private fun expected(ch: Channel?): String? = if (ch != null && ch.playsOnSimpleTv) ch.id else null

    private fun leaveQueueItem() {
        queueEmpty.value = null
        emptyRetry?.cancel()
        queueItem = null
        paused.value = false
        simpleTv.queue.report(null)
    }

    /** Plays [ch] as the channel being watched: a stream, or a film/series channel where it left off. */
    private suspend fun playChannel(ch: Channel?) {
        leaveQueueItem()
        playing.value = expected(ch)
        when {
            ch == null -> engine.stop()
            ch.type == SourceType.STREAM -> engine.play(ch)
            ch.playlist != null && ch.playsOnSimpleTv -> playQueued(ch, simpleTv.queue.current(ch))
            else -> engine.stop()
        }
    }

    /**
     * The list's preview window: a live channel plays in it; resting on the channel being watched brings
     * it back; YouTube, film and series channels show their logo instead (nothing plays).
     */
    private suspend fun preview(ch: Channel) {
        if (!simpleMode()) return
        val cur = controller.current.value
        if (ch.id == cur?.id) {
            if (playing.value != expected(cur)) { previewedId = null; playChannel(cur) }
            return
        }
        if (ch.type == SourceType.STREAM) {
            if (playing.value == ch.id) return
            saveQueueProgress()
            leaveQueueItem()
            previewedId = ch.id
            playing.value = ch.id
            engine.play(ch)
        } else if (playing.value != null) {
            saveQueueProgress()
            leaveQueueItem()
            previewedId = null
            playing.value = null
            engine.stop()
        }
    }

    private fun playQueued(ch: Channel, item: QueuePlayback.Playable?, banner: Boolean = false) {
        setPaused(false)
        emptyRetry?.cancel()
        if (item == null) {
            engine.stop()
            simpleTv.queue.report(null)
            val spec = ch.playlist
            queueEmpty.value = if (spec != null && (com.ielali.simpletv.data.RatingRules.hasRules(spec) || spec.skipNoYear))
                QueueEmpty.CHECKING else QueueEmpty.NOTHING
            // Films get checked in the background: look again every minute while this channel is on.
            emptyRetry = viewModelScope.launch {
                while (true) {
                    delay(60_000)
                    val now = queueOwner()?.takeIf { it.id == ch.id } ?: return@launch
                    val item = simpleTv.queue.current(now) ?: continue
                    if (owns(now)) playQueued(now, item)
                    return@launch
                }
            }
            return
        }
        queueEmpty.value = null
        queueItem = ch to item.itemId
        simpleTv.queue.report(QueuePlayback.State(ch.id, item.itemId, paused = false))
        if (banner && simpleMode()) controller.showBanner()
        val spec = ch.playlist
        engine.play(ch, item.url, item.headers, item.startPositionMs, live = false,
            tracks = spec?.let { TrackPicker.Wish(it.subtitles, it.audio) })
    }

    private suspend fun saveQueueProgress() {
        val (ch, itemId) = queueItem ?: return
        val pos = engine.positionMs()
        if (pos > 0) simpleTv.queue.save(ch.id, itemId, pos)
    }

    /** A film or series channel playing on this screen (where Left, Right and OK move within it). */
    private fun queueChannel(): Channel? = controller.current.value?.takeIf { it.playlist != null && it.playsOnSimpleTv }

    private fun setPaused(p: Boolean) {
        paused.value = p
        queueItem?.let { (ch, item) -> simpleTv.queue.report(QueuePlayback.State(ch.id, item, p)) }
    }

    /** Right, Left, OK (and media keys) on a film or series channel. */
    private fun queueAction(ch: Channel, a: QueueKeys.Action) {
        when (a) {
            QueueKeys.Action.NEXT -> viewModelScope.launch {
                queueItem?.second?.let { skipped = Skip(ch.id, it, engine.positionMs(), System.currentTimeMillis()) }
                val next = simpleTv.queue.advance(ch)
                if (!owns(ch)) return@launch
                playQueued(ch, next)
                if (simpleMode()) teach(TvHint.SKIPPED, UNDO_MS)
            }
            QueueKeys.Action.PREVIOUS -> viewModelScope.launch {
                // Only this channel's own skip comes back: another channel's has nothing to do with it.
                val s = skipped?.takeIf { it.channelId == ch.id && System.currentTimeMillis() - it.at < UNDO_MS && it.itemId.isNotEmpty() }
                skipped = null
                val item = if (s != null) {
                    simpleTv.queue.save(ch.id, s.itemId, s.positionMs)
                    simpleTv.queue.current(ch)
                } else {
                    simpleTv.queue.back(ch)
                }
                if (owns(ch)) playQueued(ch, item, banner = true)
            }
            QueueKeys.Action.RESTART -> { engine.seekTo(0); setPaused(false); engine.player.play(); if (simpleMode()) controller.showBanner() }
            QueueKeys.Action.TOGGLE_PAUSE -> if (paused.value) queueAction(ch, QueueKeys.Action.PLAY) else queueAction(ch, QueueKeys.Action.PAUSE)
            QueueKeys.Action.PAUSE -> { engine.player.pause(); setPaused(true); viewModelScope.launch { saveQueueProgress() } }
            QueueKeys.Action.PLAY -> { setPaused(false); engine.player.play() }
            QueueKeys.Action.FORWARD -> engine.seekTo(engine.positionMs() + QueueKeys.JUMP_MS)
            QueueKeys.Action.BACK -> engine.seekTo(engine.positionMs() - QueueKeys.JUMP_MS)
        }
    }

    /** Back on screen (standby, another app): a live channel tunes again; a film carries on unless paused. */
    fun onScreenResumed() = engine.onScreenBack(viewerPaused = paused.value)

    /**
     * Keys the TV owns. Everything else (volume, power, mute) must reach the system untouched. [key] is
     * the button's name in Telly (RemoteKeys), null when it has none; [keyCode] finds a caregiver's button.
     */
    fun handles(key: RemoteKey?, keyCode: Int): Boolean =
        (simpleTv.leave.isOpen && key != null) || (key == RemoteKey.BACK && codeShowing()) || ScreenKeys.handles(
        key,
        hasRole = controller.roleOf(keyCode) != null,
        listOpen = controller.isListOpen(),
        movesWithin = queueChannel() != null || ytPlaylistChannel() != null,
    )

    /** Central remote handler for the first DOWN of a handled key. Returns true when consumed. */
    fun onKeyDown(key: RemoteKey?, keyCode: Int): Boolean {
        // The leave-PIN band takes every key while it is open; BACK closes a sign-in code early.
        if (simpleTv.leave.onKey(key)) return true
        if (key == RemoteKey.BACK && codeShowing()) { simpleTv.pinAuth.dismissCode(); return true }
        // The caregiver's buttons first, as before: a settings save on the server's thread can change
        // them mid-press. Everything else read here only changes on this (the main) thread.
        val role = controller.roleOf(keyCode)
        // Holding OK or MENU (or a caregiver's Menu button) for 4 s asks for the PIN (S6, ADR-039).
        if (LeaveSimple.holdKey(ScreenKeys.named(key, role))) simpleTv.leave.onMenuDown(keyCode)
        val q = queueChannel()
        val decision = ScreenKeys.onKeyDown(
            key,
            role = role,
            listOpen = controller.isListOpen(),
            settingsVisible = settingsVisible.value,
            digitsPending = controller.tuner.pendingDigits.value.isNotEmpty(),
            filmChannel = q != null,
            playlistChannel = ytPlaylistChannel() != null,
            filmPositionMs = { engine.positionMs() },
            playlistPositionMs = { ytPositionMs },
        )
        return when (decision) {
            ScreenKeys.KeyDown.ToggleList -> { settingsVisible.value = false; controller.toggleList(); true }
            ScreenKeys.KeyDown.PreviousChannel -> { settingsVisible.value = false; controller.previousChannel(); true }
            ScreenKeys.KeyDown.ListToSettings -> { controller.closeList(); settingsVisible.value = true; true }
            ScreenKeys.KeyDown.ListKey -> controller.onListKey(key)
            ScreenKeys.KeyDown.CloseSettings -> { settingsVisible.value = false; true }
            ScreenKeys.KeyDown.Swallow -> true
            is ScreenKeys.KeyDown.Film -> { queueAction(q!!, decision.action); true }
            is ScreenKeys.KeyDown.Playlist -> { ytAction(decision.action); true }
            ScreenKeys.KeyDown.OpenSettings -> { settingsVisible.value = true; true }
            ScreenKeys.KeyDown.Remote -> controller.onRemoteKey(key)
        }
    }

    /** A held arrow or channel key keeps moving through the list. */
    fun onKeyRepeat(key: RemoteKey?) {
        // A hold starts on the first press only: repeats of a press that began in Full mode (the OK that
        // confirmed Simple) must not start one here.
        if (ScreenKeys.repeatsInList(key, controller.isListOpen())) controller.onListKey(key)
    }

    /** A button let go: it ends the hold it started (whatever its job is now); shorter than 4 s opens nothing. */
    fun onKeyUp(keyCode: Int, heldMs: Long) {
        simpleTv.leave.onMenuUp(heldMs, keyCode)
    }

    private fun codeShowing() = simpleTv.pinAuth.code.value?.let { it.expiresAt > System.currentTimeMillis() } == true

    private companion object {
        /** YouTube player states the playlist page reports. */
        const val YT_PLAYING = 1
        const val YT_PAUSED = 2
        /** Sent by the playlist page when videos fail one after another. */
        const val YT_STUCK = -2
        /** How long Left brings back what Right just skipped. */
        const val UNDO_MS = 5_000L
        /** How long the highlight rests on a channel before the preview window tunes it. */
        const val PREVIEW_DELAY_MS = 1_500L
    }

    override fun onCleared() {
        queueItem?.let { (ch, itemId) ->
            val pos = engine.positionMs()
            if (pos > 0) simpleTv.appScope.launch { simpleTv.queue.save(ch.id, itemId, pos) }
        }
        engine.release()
    }
}
