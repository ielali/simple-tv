package com.ielali.simpletv.tv

import com.ielali.simpletv.data.TvMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** First run's steps, in order (boards Run-language to Run-pin2, M7 slice 5). */
enum class RunStep { LANGUAGE, SUBSCRIPTION, DOWNLOAD, PICK, WHO, PIN }

/** Run-pick's columns, and its two buttons beside them on the end side (Done above Skip for now). */
enum class PickColumn { CATEGORIES, CHANNELS, BUTTONS }

/**
 * Picking My channels (Run-pick, Q4): a subscription's categories and the open one's channels, paged by
 * [FirstRunController.PAGE]. [picked] maps a channel's key to the number it got, in pick order.
 */
data class PickState(
    val categories: List<LiveCategory> = emptyList(),
    val category: Int = 0,
    val channels: List<LiveChannel> = emptyList(),
    val total: Int = 0,
    val offset: Int = 0,
    val channel: Int = 0,
    val column: PickColumn = PickColumn.CATEGORIES,
    /** 0 Done, 1 Skip for now. */
    val button: Int = 0,
    val picked: Map<String, Int> = emptyMap(),
    val loading: Boolean = true,
)

/**
 * First run on screen. [focus] is the focused language (LANGUAGE). [downloadFailed]: the subscription's
 * channels did not come (DOWNLOAD). [who] is the focused card (WHO). [failed]: the end could not be
 * saved, OK on a card tries again. The PIN step draws [FirstRunController.pad].
 */
data class FirstRunState(
    val step: RunStep = RunStep.LANGUAGE,
    val focus: Int = 0,
    val downloading: String? = null,
    val downloadFailed: Boolean = false,
    val pick: PickState? = null,
    val who: TvMode = TvMode.FULL,
    val failed: Boolean = false,
)

/** What first run reads from and does to the TV; the app answers. */
interface FirstRunHost {
    val languages: List<String>
    fun language(): String
    fun setLanguage(tag: String)
    /** How many subscriptions there are, and the name of the one being downloaded. */
    fun subscriptions(): Int
    fun downloadingName(): String?
    /** Some subscription's channels are in (true), the last try failed (false), or still coming (null). */
    fun downloaded(): Boolean?
    fun retryDownload()
    fun hasLineup(): Boolean
    fun pinSet(): Boolean
    /** Opens the TV's Add subscription form (slice 3), and closes it once the phone did the step. */
    fun openForm()
    fun closeForm()
    /** Saves where first run is, so a restart resumes there; [mode] once chosen. */
    suspend fun save(step: RunStep, mode: TvMode?)
    /** Saves the first PIN: Done, or Restoring while a restore waits. A PIN set on the page meanwhile is kept. */
    suspend fun setPin(pin: String): PinChange
    /** First run is over: the chosen mode, then done (Q8). False when that could not be saved. */
    suspend fun finish(mode: TvMode): Boolean
}

/**
 * First run (M7 slice 5, boards Run-language, First-run, Run-wrong, Run-download, Run-pick, Run-who,
 * Run-pin, Run-pin2): language, the subscription (from the phone's page or the TV's form), its
 * download, picking My channels or skipping (Q4), who the TV is for, then the PIN twice with no skip.
 * Steps the phone does are skipped, on the way in and while the TV waits on them (a subscription, its
 * channels, channels picked, the PIN); BACK goes to the previous step. Each step is saved, so a
 * restart resumes there. The mode is switched only once the PIN is saved (Q8).
 * App-scoped: a language change rebuilds the screen, not this. Pure: the screen draws [state].
 */
class FirstRunController(
    private val scope: CoroutineScope,
    private val host: FirstRunHost,
    /** Live TV's data: the subscription's categories and channels, and adding to My channels. */
    private val data: LiveData,
    saved: RunStep?,
    private var mode: TvMode?,
) {
    private val _state = MutableStateFlow(FirstRunState(step = saved ?: RunStep.LANGUAGE))
    val state: StateFlow<FirstRunState> = _state.asStateFlow()

    /** The PIN step's pad: the new PIN twice, mismatch starts it again (PinPad's set mode). */
    val pad = PinPad(
        scope, clock = { 0L }, pinSet = { true }, lockedUntil = { 0L }, verify = { PinVerdict.Ok }, onUnlock = {},
        change = { _, new -> host.setPin(new).also { if (it == PinChange.Done) end() } },
    )

    /** Subscriptions when the subscription step was entered: one more means the phone (or the form) added one. */
    private var subsAtEntry = 0
    private var loading: Job? = null
    private var ended = false
    /** Channels picked here, by key: any other in My channels was picked on the phone. */
    private val pickedHere = mutableSetOf<String>()

    /** Where first run starts or resumes: the saved step, past whatever the phone did meanwhile. */
    fun start() {
        val saved = _state.value.step
        // A restart on Run-pick stays there: the channels in My channels may be the ones picked here.
        go(saved, skip = true, keepPick = saved == RunStep.PICK)
    }

    private fun go(step: RunStep, skip: Boolean, keepPick: Boolean = false) {
        var s = step
        if (skip) {
            if (s == RunStep.SUBSCRIPTION && host.subscriptions() > 0) s = RunStep.DOWNLOAD
            // Only YouTube channels, from the phone's wizard: nothing to download or pick.
            if (s == RunStep.SUBSCRIPTION && host.hasLineup()) s = RunStep.WHO
            if (s == RunStep.DOWNLOAD && host.subscriptions() == 0 && host.hasLineup()) s = RunStep.WHO
            if (s == RunStep.DOWNLOAD && host.downloaded() == true) s = RunStep.PICK
            if (s == RunStep.PICK && !keepPick && host.hasLineup()) s = RunStep.WHO
            if (s == RunStep.WHO && mode != null) s = RunStep.PIN
        }
        if (s == RunStep.PIN && host.pinSet()) { end(); return }
        // The phone did the subscription step: the TV's form for it goes.
        if (s != RunStep.SUBSCRIPTION) host.closeForm()
        subsAtEntry = host.subscriptions()
        loading?.cancel()
        pad.close()
        _state.value = FirstRunState(
            step = s,
            focus = host.languages.indexOf(host.language()).coerceAtLeast(0),
            downloading = host.downloadingName(),
            downloadFailed = host.downloaded() == false,
            who = mode ?: _state.value.who,
        )
        when (s) {
            RunStep.PICK -> openPick()
            RunStep.PIN -> pad.openSet()
            else -> Unit
        }
        val m = mode
        scope.launch { host.save(s, m) }
    }

    /**
     * Something the phone or the TV did: a subscription added (the subscription step moves on), its
     * channels in or failed (the download step moves on or says so), channels picked on the phone
     * (Run-pick moves on), the PIN set on the page (first run ends).
     */
    fun changed() {
        if (ended) return
        val s = _state.value
        when (s.step) {
            RunStep.SUBSCRIPTION -> if (host.subscriptions() > subsAtEntry || host.hasLineup()) go(RunStep.DOWNLOAD, skip = true)
            RunStep.DOWNLOAD -> when (host.downloaded()) {
                true -> go(RunStep.PICK, skip = true)
                false -> _state.value = s.copy(downloadFailed = true, downloading = host.downloadingName())
                null -> _state.value = s.copy(downloadFailed = false, downloading = host.downloadingName())
            }
            RunStep.PICK -> scope.launch {
                val mine = safe { data.mine() } ?: return@launch
                if (_state.value.step == RunStep.PICK && mine.any { pickKeyOf(it) !in pickedHere }) go(RunStep.WHO, skip = true)
            }
            RunStep.PIN -> if (host.pinSet()) end()
            else -> Unit
        }
    }

    /** Telly left the screen: a PIN half typed leaves memory, and the pad starts again when it is back. */
    fun screenGone() {
        if (_state.value.step == RunStep.PIN && !ended && pad.isOpen) pad.openSet()
    }

    /** Every named key is first run's; keys Telly has no name for (volume) go on to the system (A1). */
    fun onKey(key: RemoteKey?, rtl: Boolean, repeat: Boolean = false): Boolean {
        if (key == null || ended) return false
        val s = _state.value
        if (s.step == RunStep.PIN) {
            val handled = pad.onKey(key, repeat)
            // BACK closed the pad: back to who the TV is for, to choose again.
            if (!pad.isOpen && !ended) { mode = null; go(RunStep.WHO, skip = false) }
            return handled || key == RemoteKey.BACK
        }
        if (repeat && key !in ARROWS) return true
        val back = key == RemoteKey.BACK || key == RemoteKey.ESCAPE
        val toEnd = if (rtl) RemoteKey.LEFT else RemoteKey.RIGHT
        val toStart = if (rtl) RemoteKey.RIGHT else RemoteKey.LEFT
        when (s.step) {
            RunStep.LANGUAGE -> when (key) {
                RemoteKey.UP, toStart -> _state.value = s.copy(focus = (s.focus - 1).coerceAtLeast(0))
                RemoteKey.DOWN, toEnd -> _state.value = s.copy(focus = (s.focus + 1).coerceAtMost(host.languages.lastIndex))
                RemoteKey.OK -> chooseLanguage(s.focus)
                // The first step: BACK has nowhere to go, and never leaves Telly.
                else -> Unit
            }
            RunStep.SUBSCRIPTION -> when {
                key == RemoteKey.OK -> okOnSubscription()
                back -> go(RunStep.LANGUAGE, skip = false)
            }
            RunStep.DOWNLOAD -> when {
                key == RemoteKey.OK && s.downloadFailed -> { host.retryDownload(); _state.value = s.copy(downloadFailed = false) }
                back -> go(RunStep.SUBSCRIPTION, skip = false)
            }
            RunStep.PICK -> if (back) go(RunStep.SUBSCRIPTION, skip = false) else onPickKey(key, toEnd, toStart)
            RunStep.WHO -> when {
                // The cards sit side by side, Full at the start: the arrows mirror right to left.
                key == RemoteKey.UP || key == toStart -> _state.value = s.copy(who = TvMode.FULL)
                key == RemoteKey.DOWN || key == toEnd -> _state.value = s.copy(who = TvMode.SIMPLE)
                key == RemoteKey.OK -> chooseWho(s.who)
                back -> go(RunStep.PICK, skip = false)
            }
            RunStep.PIN -> Unit
        }
        return true
    }

    private fun chooseLanguage(i: Int) {
        val tag = host.languages.getOrNull(i) ?: return
        if (tag != host.language()) host.setLanguage(tag)
        go(RunStep.SUBSCRIPTION, skip = true)
    }

    /**
     * "Come back here and press OK": on with a subscription the phone added, else the TV's own form.
     * After a download that failed, OK opens the form for a better one (Run-wrong).
     */
    private fun okOnSubscription() {
        when {
            host.subscriptions() > 0 && host.downloaded() != false -> go(RunStep.DOWNLOAD, skip = true)
            host.subscriptions() == 0 && host.hasLineup() -> go(RunStep.WHO, skip = true)
            else -> host.openForm()
        }
    }

    private fun chooseWho(m: TvMode) {
        mode = m
        if (_state.value.failed && host.pinSet()) { _state.value = _state.value.copy(failed = false); end(); return }
        go(RunStep.PIN, skip = false)
    }

    /** The PIN saved (or one already set on the page): the chosen mode, then done. */
    private fun end() {
        if (ended) return
        ended = true
        val m = mode ?: TvMode.FULL
        scope.launch {
            if (safe { host.finish(m) } == true) return@launch
            // Not saved (a full disk): back to who the TV is for, saying so; OK there tries again.
            ended = false
            mode = m
            pad.close()
            _state.value = FirstRunState(step = RunStep.WHO, who = m, failed = true)
        }
    }

    /** A call to the TV's data that failed (a database error) leaves the screen up: null instead. */
    private suspend fun <T> safe(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    // Run-pick (Q4).

    private fun openPick() {
        _state.update { it.copy(pick = PickState()) }
        loading = scope.launch {
            // The subscription whose channels came: the first with categories to pick from. Only the
            // provider's groups: My channels and Search are not Run-pick's, nor a category with no
            // channels (M7b): there is nothing to pick there.
            var source: LiveSource? = null
            var cats = emptyList<LiveCategory>()
            for (src in safe { data.sources() }.orEmpty().filter { it.kind == SourceKind.SUBSCRIPTION }) {
                val groups = safe { data.categories(src) }.orEmpty().filter { it.kind == CategoryKind.GROUP && it.count > 0 }
                if (groups.isNotEmpty()) { source = src; cats = groups; break }
            }
            val mine = safe { data.mine() }.orEmpty()
            // Channels already picked (a restart mid-pick) keep their numbers.
            val picked = mine.mapNotNull { m -> m.number?.let { n -> pickKeyOf(m) to n } }.toMap()
            pickedHere += picked.keys
            pickSource = source
            _state.update { s -> s.copy(pick = PickState(categories = cats, picked = picked, loading = cats.isNotEmpty())) }
            if (cats.isNotEmpty()) loadPage(0, 0)
            else _state.update { s -> s.copy(pick = s.pick?.copy(column = PickColumn.BUTTONS, loading = false)) }
        }
    }

    private var pickSource: LiveSource? = null

    private fun loadPage(category: Int, offset: Int, focus: Int = 0) {
        val source = pickSource ?: return
        val cat = _state.value.pick?.categories?.getOrNull(category) ?: return
        loading?.cancel()
        loading = scope.launch {
            val page = safe { data.channels(source, cat, "", offset, PAGE) } ?: LivePage(0, offset, emptyList())
            _state.update { s ->
                val p = s.pick ?: return@update s
                if (p.category != category) s
                else s.copy(pick = p.copy(channels = page.items, total = page.total, offset = page.offset, channel = focus.coerceIn(0, (page.items.size - 1).coerceAtLeast(0)), loading = false))
            }
        }
    }

    private fun onPickKey(key: RemoteKey, toEnd: RemoteKey, toStart: RemoteKey) {
        val p = _state.value.pick ?: return
        fun set(np: PickState) = _state.update { it.copy(pick = np) }
        when (p.column) {
            PickColumn.CATEGORIES -> when (key) {
                RemoteKey.UP -> if (p.category > 0) { set(p.copy(category = p.category - 1, channels = emptyList(), loading = true)); loadPage(p.category - 1, 0) }
                RemoteKey.DOWN -> if (p.category < p.categories.lastIndex) { set(p.copy(category = p.category + 1, channels = emptyList(), loading = true)); loadPage(p.category + 1, 0) }
                // Toward the end side: the channels, or with none, the buttons.
                toEnd, RemoteKey.OK -> set(p.copy(column = if (p.channels.isNotEmpty()) PickColumn.CHANNELS else PickColumn.BUTTONS))
                RemoteKey.CHANNEL_DOWN -> set(p.copy(column = PickColumn.BUTTONS))
                else -> Unit
            }
            PickColumn.CHANNELS -> when (key) {
                RemoteKey.UP -> when {
                    p.channel > 0 -> set(p.copy(channel = p.channel - 1))
                    p.offset > 0 -> loadPage(p.category, (p.offset - PAGE).coerceAtLeast(0), focus = PAGE - 1)
                }
                RemoteKey.DOWN -> when {
                    p.channel < p.channels.lastIndex -> set(p.copy(channel = p.channel + 1))
                    p.offset + p.channels.size < p.total -> loadPage(p.category, p.offset + PAGE)
                }
                RemoteKey.CHANNEL_DOWN -> if (p.offset + p.channels.size < p.total) loadPage(p.category, p.offset + PAGE)
                RemoteKey.CHANNEL_UP -> if (p.offset > 0) loadPage(p.category, (p.offset - PAGE).coerceAtLeast(0))
                toStart -> set(p.copy(column = PickColumn.CATEGORIES))
                // The buttons are one step away from any channel, so Done never needs a long walk.
                toEnd -> set(p.copy(column = PickColumn.BUTTONS))
                RemoteKey.OK -> p.channels.getOrNull(p.channel)?.let(::togglePick)
                else -> Unit
            }
            PickColumn.BUTTONS -> when (key) {
                RemoteKey.UP -> set(p.copy(button = 0))
                RemoteKey.DOWN -> set(p.copy(button = 1))
                toStart -> if (p.categories.isNotEmpty()) set(p.copy(column = if (p.channels.isNotEmpty()) PickColumn.CHANNELS else PickColumn.CATEGORIES))
                RemoteKey.OK -> go(RunStep.WHO, skip = false)
                else -> Unit
            }
        }
    }

    /** OK on a channel: it joins My channels with the next number, or leaves them (its number stays free). */
    private fun togglePick(ch: LiveChannel) {
        val key = pickKeyOf(ch)
        scope.launch {
            val p = _state.value.pick ?: return@launch
            if (key in p.picked) {
                // By what the channel is, never by its number: the phone may have renumbered them.
                val entry = safe { data.mine() }?.firstOrNull { pickKeyOf(it) == key } ?: return@launch
                safe { data.remove(entry) } ?: return@launch
                pickedHere -= key
                _state.update { s -> s.copy(pick = s.pick?.copy(picked = s.pick.picked - key)) }
            } else {
                // A channel listed while it was in My channels carries that entry's id: added afresh.
                val n = safe { data.add(ch.copy(lineupId = null, number = null)) } ?: return@launch
                pickedHere += key
                _state.update { s -> s.copy(pick = s.pick?.copy(picked = s.pick.picked + (key to n))) }
            }
        }
    }

    // Touch and accessibility actions (ADR-035).

    /** A tap on language [i]. */
    fun tapLanguage(i: Int) { if (_state.value.step == RunStep.LANGUAGE) chooseLanguage(i) }

    /** A tap on the subscription step's button. */
    fun tapSubscription() { if (_state.value.step == RunStep.SUBSCRIPTION) okOnSubscription() }

    /** A tap on a who card. */
    fun tapWho(m: TvMode) { if (_state.value.step == RunStep.WHO) chooseWho(m) }

    /** A tap on Run-pick's category [i], channel [i], or button (0 Done, 1 Skip). */
    fun tapCategory(i: Int) {
        val p = _state.value.pick ?: return
        if (i !in p.categories.indices) return
        _state.update { it.copy(pick = p.copy(category = i, column = PickColumn.CATEGORIES, channels = emptyList(), loading = true)) }
        loadPage(i, 0)
    }

    fun tapChannel(i: Int) {
        val p = _state.value.pick ?: return
        val ch = p.channels.getOrNull(i) ?: return
        _state.update { it.copy(pick = p.copy(channel = i, column = PickColumn.CHANNELS)) }
        togglePick(ch)
    }

    fun tapPickButton() { if (_state.value.step == RunStep.PICK) go(RunStep.WHO, skip = false) }

    companion object {
        const val PAGE = 50

        /** How Run-pick keys a channel in [PickState.picked]: its subscription and id, or its own key. */
        fun pickKeyOf(ch: LiveChannel): String = if (ch.providerId != null && ch.itemId != null) "${ch.providerId}/${ch.itemId}" else ch.key
        private val ARROWS = setOf(RemoteKey.UP, RemoteKey.DOWN, RemoteKey.LEFT, RemoteKey.RIGHT)
    }
}
