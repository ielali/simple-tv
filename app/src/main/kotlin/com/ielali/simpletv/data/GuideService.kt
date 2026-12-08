package com.ielali.simpletv.data

import android.content.Context
import android.util.Log
import android.util.Xml
import com.ielali.simpletv.data.db.GuideImport
import com.ielali.simpletv.data.db.TellyDatabase
import com.ielali.simpletv.tv.GuideRows
import com.ielali.simpletv.tv.LiveChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

/**
 * The TV guide (ADR-020, ADR-038). Live channels from an Xtream provider get now/next from the
 * provider's per-channel guide, fetched when tuned and swept every few minutes for the lineup. XMLTV
 * guides (each provider's own and the free guides the caregiver picked) are downloaded at most twice
 * a day and streamed into the cache database for every channel, from an hour ago to 24 hours ahead.
 * A guide too big for the TV is kept for My channels only (GuideImport, plan Q2).
 *
 * In memory: each guide's channel list (for matching and the page's search), and the programmes of
 * My channels' matched guide channels, so the banner's now/next is read as it always was.
 */
class GuideService(
    context: Context,
    private val scope: CoroutineScope,
    private val providers: ProviderRepository,
    private val channels: ChannelRepository,
    private val catalogs: CatalogRepository,
    private val settings: SettingsRepository,
    private val fetcher: TextFetcher,
    db: TellyDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
    private val limits: GuideImport.Limits = GuideImport.Limits(),
) {
    /** How one guide source went last time, for the page; its channels and programmes are in the database. */
    @Serializable
    data class SourceStatus(
        val id: String,
        val label: String,
        val fetchedAt: Long = 0L,
        val ok: Boolean = true,
        val error: String? = null,
        val channels: Int = 0,
        val programmes: Int = 0,
        /** Too big for the TV: programmes are kept for My channels only. */
        val limited: Boolean = false,
    )

    @Serializable
    data class StatusFile(val sources: Map<String, SourceStatus> = emptyMap())

    /** One guide source as the caregiver sees it: a free guide, a guide link they added, or a playlist's own guide. */
    data class Source(val id: String, val label: String, val url: String, val headers: Map<String, String> = emptyMap(), val provider: Boolean = false)

    /** Where a channel's now/next comes from, for the page. */
    @Serializable
    data class Match(val key: String? = null, val name: String? = null, val source: String? = null, val how: String = "none")

    private val dir = File(context.filesDir, "guide").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true }
    private val dao = db.guide()
    private val import = GuideImport(db, clock)
    private val statuses = JsonStore(File(dir, "sources.json"), StatusFile.serializer()) { StatusFile() }
    /** Each source's guide channels, by source id. */
    private val guideChannels = ConcurrentHashMap<String, List<GuideChannel>>()
    /** Programmes of My channels' matched guide channels, by guide key. */
    @Volatile private var lineupProgrammes: Map<String, List<Programme>> = emptyMap()
    /** The provider's short guide per lineup channel id: when it was fetched, and what it said. */
    private val short = ConcurrentHashMap<String, Pair<Long, List<Programme>>>()
    /**
     * The provider's short guide for subscription channels outside My channels the Guide showed (M6
     * slice 5), by GuidePlan.shortKey over the channel's key: when it was fetched, and what it said.
     * Kept in memory only, the most recent [ITEM_SHORTS].
     */
    private val itemShort = object : LinkedHashMap<String, Pair<Long, List<Programme>>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<Programme>>>) = size > ITEM_SHORTS
    }
    /** One request per stream, the Guide's one at a time, backing off on failures (shared with the sweep). */
    private val shortGate = ShortGuideGate(clock)
    /** Stream ids read off the addresses of playlist-loaded subscription rows, by row key. */
    private val itemStreams = ConcurrentHashMap<String, String>()
    private val overrides = ConcurrentHashMap<String, String>()
    private val refreshLock = Mutex()
    private val overridesLock = Mutex()
    private val lineupLock = Mutex()
    @Volatile private var index: GuideMatch.Index? = null
    /** The same guide channels by source, for the Guide grid's subscription channels (M6). */
    @Volatile private var scoped: GuideMatch.Scoped? = null
    @Volatile var refreshing = false
        private set

    /** Bumped whenever guide data changes, so the TV screen redraws the banner. */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()

    init {
        // Before M2 each guide was a JSON file of the lineup's channels; the database starts empty
        // and fills at the next refresh (plan Q3). Manual matches stay in overrides.json.
        dir.listFiles { f -> f.name.startsWith("src_") && f.name.endsWith(".json") }?.forEach { it.delete() }
        loadOverrides()
        scope.launch(Dispatchers.IO) {
            runCatching {
                dao.channels().groupBy { it.source }.forEach { (s, list) -> guideChannels[s] = list }
                // Short guides fetched before this start, from the same server, account and stream:
                // shown until they are fetched again.
                val lineup = channels.current().channels.associateBy { it.id }
                dao.programmesByChannel(SHORT).forEach { (k, list) ->
                    val id = k.removePrefix(SHORT).substringBeforeLast('|')
                    val ch = lineup[id] ?: return@forEach
                    if (k == shortKeyFor(ch)) short.putIfAbsent(id, 0L to list)
                }
                rebuildIndex()
            }.onFailure { Log.w(TAG, "Guide load failed: ${FetchErrors.redact(it.toString())}") }
            // Now, and whenever My channels change: load the programmes their matches need.
            channels.channels.collect { runCatching { reloadLineup() } }
        }
    }

    private val overridesFile get() = File(dir, "overrides.json")

    private fun loadOverrides() {
        runCatching { json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), overridesFile.readText()) }
            .getOrNull()?.let(overrides::putAll)
    }

    /** guide/overrides.json in a backup (ADR-037): the guide channels matched by hand. */
    val overridesBackup: BackedUpFile = object : BackedUpFile {
        override val name = "guide/overrides.json"
        override suspend fun snapshot(): ByteArray? = overridesLock.withLock {
            withContext(Dispatchers.IO) { overridesFile.takeIf { it.isFile }?.readBytes() }
        }
    }

    fun region(): String = Locale.getDefault().country.uppercase()

    /** The free guides chosen in TV settings (null = the default for the TV's region), then custom links. */
    fun chosenIds(): List<String> = settings.current().guideSources ?: GuidePresets.defaultFor(region())

    /** Every source in use: each M3U playlist's own guide, then the chosen free guides and links. */
    suspend fun sources(): List<Source> {
        val out = ArrayList<Source>()
        for (p in providers.current().providers) {
            val ua = "User-Agent" to ProviderLoader.agentsFor(p).first()
            // Xtream providers publish their whole guide; it names channels by the ids their streams carry.
            val user = p.username; val pass = p.password
            if (p.kind == ProviderKind.XTREAM && !user.isNullOrBlank() && !pass.isNullOrEmpty()) {
                out += Source("xt:${p.id}", "${p.name}'s guide", XtreamApi.xmltvUrl(p.url, user, pass), mapOf(ua), provider = true)
                continue
            }
            val url = catalogs.guideUrl(p.id) ?: continue
            out += Source("m3u:${p.id}", "${p.name}'s guide", url, p.authHeaders() + ua, provider = true)
        }
        for (id in chosenIds()) {
            val preset = GuidePresets.find(id)
            out += when {
                preset != null -> Source(preset.id, preset.label, preset.url)
                id.startsWith("http://", true) || id.startsWith("https://", true) -> Source("url:" + id.hashCode().toUInt().toString(16), hostOf(id), id)
                else -> continue
            }
        }
        return out
    }

    private fun hostOf(url: String) = runCatching { URL(url).host }.getOrNull()?.removePrefix("www.") ?: "Guide link"

    fun status(id: String): SourceStatus? = statuses.current().sources[id]

    /**
     * Free guides and links: at most twice a day, or when asked. Never throws: it runs from the page
     * and the scheduler in the app's scope, and a full disk must not take the TV down (A2).
     */
    suspend fun refresh(force: Boolean = false) = refreshLock.withLock {
        refreshing = true
        try {
            val srcs = sources()
            // Forget sources no longer chosen, at once: their titles leave the banner before any download.
            val gone = (statuses.current().sources.keys + guideChannels.keys).filter { k -> srcs.none { it.id == k } }.toSet()
            if (gone.isNotEmpty()) {
                gone.forEach(guideChannels::remove)
                rebuildIndex()
                reloadLineup()
                for (k in gone) dao.clearSource(k)
                saveStatuses { it - gone }
            }
            for (s in srcs) {
                val old = status(s.id)
                val last = old?.let { GuidePlan.GuideRead(it.ok, it.fetchedAt, it.channels) }
                if (!GuidePlan.guideDue(last, runCatching { dao.channelCount(s.id) }.getOrDefault(0), clock(), force)) continue
                val st = withContext(Dispatchers.IO) { download(s, old) }
                saveStatuses { it + (s.id to st) }
                if (st.ok) runCatching { rebuildScoped() }
            }
            dao.prune(before = clock() - HOUR)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Guide refresh failed: ${FetchErrors.redact(e.toString())}")
        } finally {
            refreshing = false
            runCatching { rebuildIndex(); reloadLineup() }
        }
    }

    private suspend fun saveStatuses(change: (Map<String, SourceStatus>) -> Map<String, SourceStatus>) {
        runCatching { statuses.replace(statuses.current().let { f -> f.copy(sources = change(f.sources)) }) }
            .onFailure { Log.w(TAG, "Guide status not saved: ${FetchErrors.redact(it.toString())}") }
    }

    /** Lineup channels by guide id and tidied name, for a guide kept for My channels only. */
    private fun wanted(): Pair<Set<String>, Set<String>> {
        val live = channels.current().channels.filter { it.type == SourceType.STREAM }
        return live.mapNotNull { it.epgId?.lowercase() }.toSet() to live.map { GuideMatch.normalise(it.name) }.filter { it.isNotEmpty() }.toSet()
    }

    private suspend fun download(s: Source, old: SourceStatus?): SourceStatus {
        val now = clock()
        return try {
            val counts = import.replaceOrLimit(s.id, limits) { sink, limited -> read(s, now, limited, sink) }
            guideChannels[s.id] = counts.channels
            Log.i(TAG, "Guide ${s.id}: ${counts.channels.size} channels, ${counts.programmes} programmes in ${clock() - now} ms" +
                if (counts.limited) ", too big: kept for My channels only" else "")
            SourceStatus(s.id, s.label, now, true, null, counts.channels.size, counts.programmes, counts.limited)
        } catch (e: HttpFailure) {
            failed(s, old, FetchErrors.forHttp(e.code))
        } catch (e: GuideImport.Empty) {
            failed(s, old, "That guide had no channels in it.")
        } catch (e: GuideImport.TooBig) {
            failed(s, old, "That guide is too big for this TV.")
        } catch (e: Exception) {
            Log.w(TAG, "Guide ${s.id} failed: ${FetchErrors.redact(e.toString())}")
            failed(s, old, if (e is java.io.IOException) FetchErrors.forNetwork(e) else "The guide could not be read.")
        }
    }

    private class HttpFailure(val code: Int) : Exception("HTTP $code")

    /**
     * Downloads [s] and hands every channel and its programmes inside the window to [sink]; with
     * [limited], only the programmes of My channels' guide channels (and those matched by hand).
     */
    private suspend fun read(s: Source, now: Long, limited: Boolean, sink: GuideImport.Sink) {
        val (ids, names) = wanted()
        val pinned = overrides.values.filter { it.startsWith(s.id + "|") }.map { it.substringAfter('|') }.toSet()
        val conn = (URL(s.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000; readTimeout = 120_000
            setRequestProperty("Accept-Encoding", "gzip")
            (mapOf("User-Agent" to "SimpleTV/0.1 (Android TV)") + s.headers).forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw HttpFailure(code)
            val seen = ArrayList<GuideChannel>()
            val icons = HashMap<String, String>()
            val keepIds = HashSet<String>()
            openStream(conn).use { input ->
                val parser = Xml.newPullParser()
                parser.setInput(input, null)
                val (from, to) = GuidePlan.window(now)
                XmltvReader.read(
                    AndroidXmlPull(parser), from, to,
                    // Asked of every programme, kept or skipped: the limits and cancellation are checked as it reads.
                    keep = { id -> sink.check(); !limited || id in keepIds },
                    onChannel = { id, n ->
                        seen += GuideChannel(s.id + "|" + id, id, n, s.id)
                        if (limited && GuidePlan.keepLimited(id, n, ids, names, pinned)) keepIds += id
                    },
                    onProgramme = { id, p -> sink.programme(s.id + "|" + id, p) },
                    onIcon = { id, url -> icons[id] = url },
                )
            }
            // A guide kept for My channels only keeps logos only for them too.
            for (c in seen) sink.channel(if (!limited || c.id in keepIds) c.copy(icon = icons[c.id]) else c)
        } finally {
            conn.disconnect()
        }
    }

    private fun failed(s: Source, old: SourceStatus?, message: String) =
        (old ?: SourceStatus(s.id, s.label)).copy(label = s.label, ok = false, error = message.replace(Regex("""https?://\S+"""), "the guide"))

    private fun openStream(conn: HttpURLConnection): InputStream {
        val raw = BufferedInputStream(conn.inputStream)
        raw.mark(2)
        val b1 = raw.read(); val b2 = raw.read()
        raw.reset()
        return if (b1 == 0x1f && b2 == 0x8b) GZIPInputStream(raw, 64 * 1024) else raw
    }

    private fun rebuildIndex() {
        val all = guideChannels.entries.sortedBy { (id, _) -> if (id.startsWith("m3u:") || id.startsWith("xt:")) 0 else 1 }.flatMap { it.value }
        index = GuideMatch.Index(all)
        rebuildScoped()
    }

    /**
     * Only the Guide grid's index: rebuilt after each source is swapped in, so the grid follows a new
     * guide at once. The banner's index above keeps its old timing (rebuilt when a refresh ends).
     */
    private fun rebuildScoped() {
        // Subscriptions' own guides, then the free guides in the order chosen (ADR-020).
        val chosen = chosenIds().map { id -> if (id.startsWith("http://", true) || id.startsWith("https://", true)) "url:" + id.hashCode().toUInt().toString(16) else id }
        val order = guideChannels.keys.sortedWith(compareBy({ if (GuidePlan.isProviderSource(it)) 0 else 1 }, { chosen.indexOf(it).let { i -> if (i < 0) Int.MAX_VALUE else i } }))
        scoped = GuideMatch.Scoped(guideChannels.values.flatten(), order)
    }

    /**
     * Loads the programmes My channels' guide channels have from the database, then redraws. Every
     * channel's guide match is loaded, also where the provider's short guide comes first: when that
     * turns out empty, the banner falls back to it at once, as it did when guides were in memory.
     */
    private suspend fun reloadLineup() = lineupLock.withLock {
        val keys = channels.current().channels.filter { it.type == SourceType.STREAM }.mapNotNull { guideKey(it) }.toSet()
        lineupProgrammes = keys.associateWith { dao.programmes(it) }
        _version.value++
    }

    private fun channelNamed(key: String): GuideChannel? = guideChannels[key.substringBefore('|')]?.firstOrNull { it.key == key }

    private fun labelOf(sourceId: String): String? = status(sourceId)?.label

    /** The guide channel matched to [ch] by hand or by its id or name, leaving the provider's short guide aside. */
    private fun guideKey(ch: Channel): String? {
        overrides[ch.id]?.let { return it.ifEmpty { null } }
        return index?.let { GuideMatch.match(ch, it) }
    }

    /** Which guide channel feeds [ch], and how it was chosen. */
    fun match(ch: Channel): Match {
        overrides[ch.id]?.let { k ->
            if (k.isEmpty()) return Match(how = "off")
            val gc = channelNamed(k)
            return Match(k, gc?.names?.firstOrNull() ?: gc?.id, gc?.let { labelOf(it.source) }, "override")
        }
        val provider = ch.providerId?.let(providers::find)
        if (provider?.kind == ProviderKind.XTREAM && XtreamGuide.streamId(ch.sourceId, ch.url) != null && short[ch.id]?.second?.isNotEmpty() != false) {
            return Match(null, null, "${provider.name}'s guide", "provider")
        }
        val idx = index ?: return Match()
        val k = GuideMatch.match(ch, idx) ?: return Match()
        val gc = channelNamed(k)
        return Match(k, gc?.names?.firstOrNull() ?: gc?.id, gc?.let { labelOf(it.source) }, if (ch.epgId?.let { idx.byId[it.lowercase()] } == k) "id" else "name")
    }

    /** The logo the TV guide gives the guide channel matched to [ch], if any (ADR-027). */
    fun iconFor(ch: Channel): String? {
        if (ch.type != SourceType.STREAM) return null
        val k = match(ch).key ?: return null
        return channelNamed(k)?.icon
    }

    /** Now and next for a lineup channel from what the TV already has (never waits on the network). */
    fun nowNext(ch: Channel): NowNext? {
        if (ch.type != SourceType.STREAM) return null
        val m = match(ch)
        val providerName = ch.providerId?.let(providers::find)?.name
        return GuidePlan.nowNext(
            m.how, m.key, m.source, short[ch.id]?.second, providerName?.let { "$it's guide" },
            m.key?.let { lineupProgrammes[it] }, clock(),
        )
    }

    /**
     * The guide channel keys the Guide grid reads for each of [rows] (by [LiveChannel.key]), first with
     * programmes wins: a My channels entry as its banner reads it (GuidePlan.gridKeys), a subscription's
     * channel by its own guide and the free guides (GuideMatch.Scoped). YouTube and film or series
     * channels have none.
     */
    fun gridKeys(rows: List<LiveChannel>): Map<String, List<String>> {
        val lineup = channels.current().channels.associateBy { it.id }
        val sc = scoped
        val lineupKeys = { id: String ->
            lineup[id]?.takeIf { it.type == SourceType.STREAM }?.let { ch ->
                val m = match(ch)
                val shortKey = shortKeyFor(ch)?.takeIf { short[ch.id]?.second?.isNotEmpty() == true }
                GuidePlan.gridKeys(m.how, m.key, shortKey, fallback = if (m.how == "provider") guideKey(ch) else null)
            }.orEmpty()
        }
        val itemKey = { row: LiveChannel -> itemShortKey(row)?.takeIf { k -> synchronized(itemShort) { itemShort[k] }?.second?.isNotEmpty() == true } }
        return rows.associate { row -> row.key to GuideRows.keys(row, lineupKeys, sc, itemKey) }
    }

    /**
     * Whether a guide subscription [providerId]'s channels read was kept for My channels only (too big
     * to keep whole, ADR-038): its own guide or one of the free guides.
     */
    fun limited(providerId: String): Boolean {
        val own = GuidePlan.providerSources(providerId)
        return statuses.current().sources.any { (id, st) -> st.limited && (id in own || !GuidePlan.isProviderSource(id)) }
    }

    /** How far ahead the guide reaches: a day after the latest guide read that worked (GuidePlan.window). */
    fun keptUntil(): Long =
        (statuses.current().sources.values.filter { it.ok }.maxOfOrNull { it.fetchedAt } ?: clock()) + 24 * HOUR

    /** Programmes of [keys] overlapping [from] to [to], for the Guide grid. */
    suspend fun programmesIn(keys: Collection<String>, from: Long, to: Long): Map<String, List<Programme>> {
        // Short guides of subscription channels are in memory; the rest is in the database.
        val (mem, db) = keys.partition { it.startsWith(ITEM_SHORT) }
        val fromMem = synchronized(itemShort) {
            mem.associateWith { k -> itemShort[k]?.second.orEmpty().filter { it.stop > from && it.start < to } }
        }
        return if (db.isEmpty()) fromMem else withContext(Dispatchers.IO) { dao.programmesIn(db, from, to) } + fromMem
    }

    /**
     * The provider's short guide for [row], a subscription's channel outside My channels on the Guide's
     * screen (M6 slice 5): fetched when the one kept is old or has run out, through the gate the
     * lineup's sweep uses; whether it has programmes.
     */
    suspend fun shortGuide(row: LiveChannel): Boolean {
        if (row.lineupId != null) return false
        val pid = row.providerId ?: return false
        val itemId = row.itemId ?: return false
        // A playlist-loaded channel's id is made up: its stream id is at the end of its address (ADR-020).
        if (XtreamGuide.streamId(itemId, "") == null && !itemStreams.containsKey(row.key)) {
            val url = runCatching { catalogs.item(pid, CatalogType.LIVE, itemId)?.url }.getOrNull()
            XtreamGuide.streamId(null, url.orEmpty())?.let { itemStreams[row.key] = it }
        }
        val key = itemShortKey(row) ?: return false
        val provider = providers.find(pid) ?: return false
        val streamId = streamIdOf(row) ?: return false
        val list = shortGate.queued(GuidePlan.shortFrom(provider.url, provider.username, streamId)) {
            fetchShort(provider, streamId, ProviderLoader.agentsFor(provider).first())
        } ?: return false
        // The subscription's server or account changed while it was asked: the answer is not its.
        if (itemShortKey(row) != key) return false
        synchronized(itemShort) { itemShort[key] = clock() to list }
        return list.isNotEmpty()
    }

    /** A subscription row's Xtream stream id: its item id, or the one read off its address. */
    private fun streamIdOf(row: LiveChannel): String? = XtreamGuide.streamId(row.itemId, "") ?: itemStreams[row.key]

    /** Where [row]'s short guide is kept: by its key, and the server, account and stream it comes from. */
    private fun itemShortKey(row: LiveChannel): String? {
        if (row.lineupId != null) return null
        val provider = row.providerId?.let(providers::find)?.takeIf { it.kind == ProviderKind.XTREAM } ?: return null
        val streamId = streamIdOf(row) ?: return null
        return GuidePlan.shortKey(row.key, GuidePlan.shortFrom(provider.url, provider.username, streamId))
    }

    private suspend fun fetchShort(provider: Provider, streamId: String, agent: String): List<Programme>? = withContext(Dispatchers.IO) {
        fetcher.get(
            XtreamGuide.url(provider.url, provider.username.orEmpty(), provider.password.orEmpty(), streamId),
            mapOf("User-Agent" to agent),
        ).takeIf { it.ok }?.let { XtreamGuide.parse(it.body) }
    }

    /** Fetch the provider's now/next for [ch] when what the TV has is old or has run out. */
    suspend fun touch(ch: Channel) {
        if (ch.type != SourceType.STREAM) return
        // Matched by hand: the provider's guide is only wanted while that guide channel has nothing (Q3).
        overrides[ch.id]?.let { k -> if (k.isEmpty() || !lineupProgrammes[k].isNullOrEmpty()) return }
        val provider = ch.providerId?.let(providers::find) ?: return
        val streamId = XtreamGuide.streamId(ch.sourceId, ch.url) ?: return
        if (provider.kind != ProviderKind.XTREAM) return
        val cached = short[ch.id]
        val at = clock()
        if (cached != null && ShortGuideGate.fresh(cached.first, cached.second, at)) return
        val keyBefore = shortKeyFor(ch)
        val from = GuidePlan.shortFrom(provider.url, provider.username, streamId)
        // Shared with the Guide: a stream it has just read is not asked again (no back-off here, so
        // tuning asks as it always has, ADR-020).
        val list = shortGate.fetch(from) {
            fetchShort(provider, streamId, ch.headers["User-Agent"] ?: ProviderLoader.agentsFor(provider).first())
        } ?: return
        // The subscription's server or account changed while it was asked: the answer is not its.
        if (shortKeyFor(ch) != keyBefore) return
        short[ch.id] = (shortGate.kept(from)?.first ?: at) to list
        // Kept with the rest of the guide, so it is on screen straight away after a restart.
        runCatching { dao.replaceChannel(shortKeyFor(ch) ?: return@runCatching, list, GuidePlan.shortPrefix(ch.id)) }
        _version.value++
    }

    /** Where [ch]'s short guide is kept: named by the server, account and stream it comes from. */
    private fun shortKeyFor(ch: Channel): String? {
        val provider = ch.providerId?.let(providers::find) ?: return null
        val streamId = XtreamGuide.streamId(ch.sourceId, ch.url) ?: return null
        return GuidePlan.shortKey(ch.id, GuidePlan.shortFrom(provider.url, provider.username, streamId))
    }

    /** "Automatic" (null), "no guide" (""), or a guide channel key. */
    suspend fun setOverride(channelId: String, key: String?) {
        overridesLock.withLock {
            if (key == null) overrides.remove(channelId) else overrides[channelId] = key
            withContext(Dispatchers.IO) {
                AtomicWrite.write(overridesFile, json.encodeToString(MapSerializer(String.serializer(), String.serializer()), HashMap(overrides)).toByteArray())
            }
        }
        reloadLineup()
        // A guide kept for My channels only has no programmes for a channel picked by hand: read it again.
        if (!key.isNullOrEmpty() && status(key.substringBefore('|'))?.limited == true && lineupProgrammes[key].isNullOrEmpty()) {
            scope.launch { refresh(force = true) }
        }
    }

    /** Guide channels whose names contain every typed word, for the page's "pick the guide channel". */
    fun search(q: String, limit: Int = 30): List<GuideChannel> {
        val words = GuideMatch.normalise(q).split(' ').filter { it.isNotEmpty() }
        return guideChannels.values.asSequence().flatten().filter { c ->
            val n = c.names.joinToString(" ") { GuideMatch.normalise(it) } + " " + c.id.lowercase()
            words.all { n.contains(it) }
        }.take(limit).toList()
    }

    fun label(sourceId: String): String? = labelOf(sourceId)

    /** Sweeps the lineup's provider guides every 10 minutes and the XMLTV guides twice a day. */
    fun start() = scope.launch {
        delay(45_000)
        var lastLineup = channels.current().channels.map { it.id }.toSet()
        var lastXml = 0L
        while (true) {
            val lineup = channels.current().channels
            val ids = lineup.map { it.id }.toSet()
            // New channels in a guide kept for My channels only may need programmes it left out.
            val lineupChanged = ids != lastLineup && clock() - lastXml > 30 * MINUTE &&
                statuses.current().sources.values.any { it.limited }
            if (lineupChanged || clock() - lastXml > 12 * HOUR) {
                runCatching { refresh(force = lineupChanged) }
                lastXml = clock(); lastLineup = ids
            }
            for (ch in lineup) { runCatching { touch(ch) }; delay(150) }
            delay(10 * MINUTE)
        }
    }

    private companion object {
        const val TAG = "GuideService"
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        /** Key prefix of the provider's short guides (GuidePlan.shortKey). */
        const val SHORT = "short|"
        /** Key prefix of subscription channels' short guides, kept in memory (itemShort). */
        const val ITEM_SHORT = "short|item:"
        const val ITEM_SHORTS = 500
    }
}
