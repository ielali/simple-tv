package com.ielali.simpletv.config

import com.ielali.simpletv.data.AppSettings
import com.ielali.simpletv.data.Backup
import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.data.ChannelList
import com.ielali.simpletv.data.JsonStore
import com.ielali.simpletv.data.OpenedBackup
import com.ielali.simpletv.data.PlaylistMode
import com.ielali.simpletv.data.PlaylistSpec
import com.ielali.simpletv.data.Provider
import com.ielali.simpletv.data.ProviderKind
import com.ielali.simpletv.data.ProviderList
import com.ielali.simpletv.data.QueuePlayback
import com.ielali.simpletv.data.RestoreJournal
import com.ielali.simpletv.data.SecretsStore
import com.ielali.simpletv.data.SourceType
import com.ielali.simpletv.data.WatchFile
import com.ielali.simpletv.data.WatchPlace
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.YouTubeProgress
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.nio.file.Files
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Export and import end to end (ADR-037): a real config-server engine with the PIN gate in front of
 * the backup routes, and the household's stores on files in a temporary directory. "Replace" only
 * stages the backup for the next start; [RestoreJournal.complete] stands in for that start.
 */
class BackupRoutesTest {

    private class Answer(val status: Int, val type: String?, val disposition: String?, val body: ByteArray) {
        val text: String get() = body.toString(Charsets.UTF_8)
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val dir = Files.createTempDirectory("backup").toFile()

    // The stores as the app has them, on this directory.
    private val channels = JsonStore(File(dir, "channels.json"), ChannelList.serializer()) { ChannelList() }
    private val providers = JsonStore(File(dir, "providers.json"), ProviderList.serializer()) { ProviderList() }
    private val settings = JsonStore(File(dir, "settings.json"), AppSettings.serializer()) { AppSettings() }
    private val queue = JsonStore(File(dir, "queue_progress.json"), QueuePlayback.ProgressFile.serializer()) { QueuePlayback.ProgressFile() }
    private val watch = JsonStore(File(dir, "watch_progress.json"), WatchFile.serializer()) { WatchFile() }
    private val ytPlaylists = JsonStore(
        File(dir, "youtube_playlists.json"),
        MapSerializer(String.serializer(), YouTubeProgress.Spot.serializer()),
    ) { emptyMap() }
    private val secrets = JsonStore(File(dir, "secrets.json"), SecretsStore.Secrets.serializer()) { SecretsStore.Secrets() }
    private val overrides = JsonStore(
        File(dir, "guide/overrides.json").also { it.parentFile.mkdirs() },
        MapSerializer(String.serializer(), String.serializer()),
    ) { emptyMap() }

    private val slots = listOf(
        channels.backup("channels.json"),
        providers.backup("providers.json"),
        settings.backup("settings.json"),
        queue.backup("queue_progress.json"),
        watch.backup("watch_progress.json"),
        ytPlaylists.backup("youtube_playlists.json"),
        secrets.backup("secrets.json"),
        overrides.backup("guide/overrides.json"),
    )

    private val auth = PinAuth()
    /** Renames into these targets fail, and with [fullDisk] a rollback cannot write. */
    @Volatile private var failRename: Set<String> = emptySet()
    @Volatile private var fullDisk = false
    private val journal = RestoreJournal(
        dir,
        rename = { f, t -> if (t.name in failRename) false else RestoreJournal.defaultRename(f, t) },
        write = { f, b ->
            if (fullDisk && f.name.endsWith(".rollback")) throw IOException("No space left on device")
            RestoreJournal.writeSynced(f, b)
        },
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var now = 1_764_547_200_000L // 2025-12-01T00:00:00Z
    @Volatile private var restarts = 0
    /** Whether Telly's screen is in front, so "Replace" restarts it now. */
    @Volatile private var inFront = true
    private val authLock = Mutex()
    private val engines = ArrayList<ApplicationEngine>()
    private var port = 0

    private fun routes(
        pendingMs: Long = BackupRoutes.PENDING_MS,
        open: (ByteArray, String) -> OpenedBackup = Backup::open,
        seal: (Map<String, ByteArray>, String, String, Long) -> ByteArray = Backup::seal,
        beforeAuthLock: suspend () -> Unit = {},
        exported: suspend (Long) -> Unit = {},
    ) = BackupRoutes(
        files = slots,
        pin = { secrets.current().pin },
        auth = auth,
        appVersion = { "0.1.130" },
        journal = journal,
        restart = { if (inFront) restarts++; inFront },
        scope = scope,
        authLock = authLock,
        clock = { now },
        zone = TimeZone.getTimeZone("Australia/Sydney"),
        pendingMs = pendingMs,
        open = open,
        seal = seal,
        beforeAuthLock = beforeAuthLock,
        exported = exported,
    )

    /** The PIN's own route, as ConfigServer has it, sharing the lock. [whileLocked] lets a test hold it mid-save. */
    @Volatile private var pinWhileLocked: suspend () -> Unit = {}
    @Volatile private var loginBeforeLock: suspend () -> Unit = {}
    private val pinRoutes = PinRoutes(
        auth = auth,
        pin = { secrets.current().pin },
        setPin = { p -> secrets.update { it.copy(pin = p) } },
        authLock = authLock,
        restorePending = journal::pending,
        whileLocked = { pinWhileLocked() },
        beforeAuthLock = { loginBeforeLock() },
    )

    private val passphrase = "correct horse battery"
    private val providerPassword = "pa55-word-xyz"
    private val streamHost = "secret-host.example"

    private val live = Channel(id = "c1", number = 1, name = "News", url = "http://$streamHost/live/alice/$providerPassword/1.ts", providerId = "p1")
    private val yt = Channel(id = "c2", number = 2, name = "Clips", type = SourceType.YOUTUBE, url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
    private val films = Channel(id = "c3", number = 3, name = "Films", type = SourceType.FILMS, url = "", playlist = PlaylistSpec(PlaylistMode.FILM, "p1"))
    private val series = Channel(id = "c4", number = 4, name = "Series", type = SourceType.SERIES, url = "", playlist = PlaylistSpec(PlaylistMode.SERIES, "p1"))
    private val provider = Provider(id = "p1", name = "Sub", kind = ProviderKind.XTREAM, url = "http://$streamHost", username = "alice", password = providerPassword)

    /** The routes the last [serve] serves. */
    private lateinit var current: BackupRoutes

    @Before
    fun start() = serve(routes())

    /** Serves [r] behind the gate, as ConfigServer does (or, for one test, without it), and points [ask] at it. */
    private fun serve(r: BackupRoutes, gate: Boolean = true) {
        current = r
        val engine = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }) }
            routing {
                if (gate) {
                    pinGate(auth, pinSet = { !secrets.current().pin.isNullOrEmpty() }, setupDone = { false }, restorePending = journal::pending)
                    restoreGate(journal::pending)
                }
                with(pinRoutes) { install() }
                with(r) { install() }
            }
        }.start(wait = false)
        engines += engine
        port = runBlocking { engine.resolvedConnectors().first().port }
    }

    @After
    fun stop() {
        engines.forEach { it.stop(100, 500) }
        scope.cancel()
        dir.deleteRecursively()
    }

    private fun ask(
        method: String,
        path: String,
        body: ByteArray? = null,
        type: String = "application/json",
        token: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): Answer {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 5_000
        c.readTimeout = 30_000
        if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", type)
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
        }
        val status = c.responseCode
        val bytes = (if (status < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
        return Answer(status, c.contentType, c.getHeaderField("Content-Disposition"), bytes).also { c.disconnect() }
    }

    private fun quote(s: String) = Json.encodeToString(String.serializer(), s)

    private fun export(pass: String, confirm: String = pass, token: String? = null) =
        ask("POST", "/api/backup/export", """{"passphrase":${quote(pass)},"confirm":${quote(confirm)}}""".toByteArray(), token = token)

    private fun encode(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun inspect(file: ByteArray, pass: String = passphrase, token: String? = null) =
        ask("POST", "/api/backup/inspect", file, "application/octet-stream", token, mapOf("X-Telly-Passphrase" to encode(pass)))

    private fun apply(token: String, session: String? = null) = ask("POST", "/api/backup/apply", """{"token":"$token"}""".toByteArray(), token = session)

    private fun error(a: Answer) = json.decodeFromString(BackupRoutes.Problem.serializer(), a.text).error
    private fun summary(a: Answer) = json.decodeFromString(BackupRoutes.Summary.serializer(), a.text)
    private fun applied(a: Answer) = json.decodeFromString(BackupRoutes.Applied.serializer(), a.text)

    private fun setUpTv(pin: String?) = runBlocking {
        channels.replace(ChannelList(channels = listOf(live, yt, films, series)))
        providers.replace(ProviderList(providers = listOf(provider)))
        settings.replace(AppSettings(guardEnabled = false))
        queue.replace(QueuePlayback.ProgressFile(mapOf("c3" to QueuePlayback.Progress("9", 1000))))
        watch.replace(WatchFile(places = listOf(WatchPlace("p1", CatalogType.FILM, "9", positionMs = 600_000, updatedAt = 1))))
        secrets.replace(SecretsStore.Secrets(pin = pin, tmdbKey = "tmdb-key-123", ytRefreshToken = "refresh-tok-456"))
        overrides.replace(mapOf("c1" to "bbc.uk|BBC", "c2" to ""))
        // youtube_playlists.json is left out: this TV never played a YouTube playlist.
    }

    /** A backup made the way export makes one, from the given files. */
    private fun backupOf(files: Map<String, String>, pass: String = passphrase) =
        Backup.seal(files.mapValues { it.value.toByteArray() }, pass, "0.1.130", now)

    private val sampleBackup: Map<String, String> by lazy {
        mapOf(
            "channels.json" to json.encodeToString(ChannelList.serializer(), ChannelList(channels = listOf(live, yt, films, series))),
            "providers.json" to json.encodeToString(ProviderList.serializer(), ProviderList(providers = listOf(provider, provider.copy(id = "p2", name = "Other")))),
            "settings.json" to """{"guardEnabled":true}""",
            "queue_progress.json" to """{"byChannel":{"c3":{"itemId":"9","positionMs":1000},"c4":{"itemId":"e2"}}}""",
            // Two films to resume, one watched to its end, and two episodes of one series (counted once, not as films).
            "watch_progress.json" to """{"version":1,"places":[""" +
                """{"provider":"p1","type":"FILM","id":"9","positionMs":600000,"durationMs":6000000,"watched":false,"updatedAt":30},""" +
                """{"provider":"p2","type":"FILM","id":"4","positionMs":0,"durationMs":5000000,"watched":true,"updatedAt":20},""" +
                """{"provider":"p1","type":"FILM","id":"5","positionMs":90000,"durationMs":0,"watched":false,"updatedAt":10},""" +
                """{"provider":"p1","type":"SERIES","id":"s2","episode":"e7","positionMs":90000,"durationMs":0,"watched":false,"updatedAt":7},""" +
                """{"provider":"p1","type":"SERIES","id":"s2","positionMs":90000,"durationMs":0,"watched":false,"updatedAt":5,"episode":"e6"}]}""",
            "youtube_playlists.json" to """{"c2":{"index":3,"videoId":"abc","seconds":40}}""",
            "secrets.json" to """{"pin":"4321","tmdbKey":"tmdb-key-123","ytRefreshToken":"refresh-tok-456"}""",
            "guide/overrides.json" to """{"c1":"bbc.uk|BBC","c2":"","c3":"x|Y"}""",
        )
    }

    private fun liveFiles() = Backup.FILES.associateWith { File(dir, it).takeIf(File::exists)?.readText() }

    // ---- Export ----

    @Test
    fun `export needs the PIN session`() {
        setUpTv(pin = "1234")
        assertEquals(401, export(passphrase).status)
        assertEquals(401, export(passphrase, token = "not-a-session").status)
    }

    @Test
    fun `export is refused while no PIN is set, because the file carries the passwords`() {
        setUpTv(pin = null)
        val a = export(passphrase)
        assertEquals(403, a.status)
        assertEquals("Set a PIN first", error(a))
    }

    @Test
    fun `export refuses a passphrase typed differently, too short, blank or too long`() {
        setUpTv(pin = "1234")
        val session = auth.issue()
        val mismatch = export(passphrase, "$passphrase!", session)
        assertEquals(400, mismatch.status)
        assertTrue(error(mismatch), error(mismatch).contains("not the same"))
        val short = export("short", token = session)
        assertEquals(400, short.status)
        assertTrue(error(short), error(short).contains("10"))
        val blank = export("            ", token = session)
        assertEquals(400, blank.status)
        assertTrue(error(blank), error(blank).contains("spaces"))
        assertEquals(400, export("", token = session).status)
        val long = export("🔑".repeat(257), token = session)
        assertEquals(400, long.status)
        assertTrue(error(long), error(long).contains("256"))
    }

    @Test
    fun `export downloads the files the TV has, sealed with the passphrase`() {
        setUpTv(pin = "1234")
        val a = export(passphrase, token = auth.issue())
        assertEquals(200, a.status)
        assertTrue(a.type!!, a.type!!.startsWith("application/octet-stream"))
        // The TV's own date: 1 December 2025 at 11 in the morning in Sydney.
        assertEquals("attachment; filename=\"telly-2025-12-01.tellybackup\"", a.disposition)
        val opened = Backup.open(a.body, passphrase)
        assertEquals("0.1.130", opened.info.appVersion)
        assertEquals(now, opened.info.createdAtMillis)
        val expected = Backup.FILES - "youtube_playlists.json"
        assertEquals(expected, opened.files.keys.toList())
        for (name in expected) assertArrayEquals(name, File(dir, name).readBytes(), opened.files.getValue(name))
    }

    @Test
    fun `export refuses to copy a damaged file, which would wipe the lineup on import`() {
        setUpTv(pin = "1234")
        File(dir, "channels.json").writeText("{\"channels\":[{\"broken")
        val a = export(passphrase, token = auth.issue())
        assertEquals(500, a.status)
        assertTrue(error(a), error(a).contains("channel list"))
    }

    @Test
    fun `the longest passphrase export allows round-trips through inspect`() {
        setUpTv(pin = "1234")
        val session = auth.issue()
        // 256 four-byte characters: 3 KB once percent-encoded, inside CIO's 8 KB header line.
        val longest = "🔑".repeat(256)
        val file = export(longest, token = session)
        assertEquals(200, file.status)
        val a = inspect(file.body, longest, session)
        assertEquals(a.text, 200, a.status)
        assertEquals(4, summary(a).channels)
    }

    // ---- Inspect ----

    @Test
    fun `inspect summarises the backup without a password, key or address`() {
        setUpTv(pin = "1234")
        val a = inspect(backupOf(sampleBackup), token = auth.issue())
        assertEquals(200, a.status)
        val s = summary(a)
        assertEquals(1, s.format)
        assertEquals("0.1.130", s.appVersion)
        assertEquals(now, s.createdAt)
        assertEquals(Backup.FILES, s.files)
        assertEquals(4, s.channels)
        assertEquals(2, s.filmChannels)
        assertEquals(2, s.subscriptions)
        assertEquals(2, s.filmResumePoints)
        assertEquals(2, s.filmPlaces)
        assertEquals(1, s.seriesPlaces)
        assertEquals(1, s.youtubeResumePoints)
        assertEquals(3, s.guideMatches)
        assertTrue(s.hasPin)
        assertTrue(s.token, Regex("[0-9a-f]{32}").matches(s.token))
        for (secret in listOf(providerPassword, streamHost, "alice", "4321", "tmdb-key-123", "refresh-tok-456", "bbc.uk")) {
            assertFalse("$secret in ${a.text}", a.text.contains(secret))
        }
    }

    @Test
    fun `inspect counts only the files a backup has`() {
        val a = inspect(backupOf(mapOf("settings.json" to "{}")))
        assertEquals(200, a.status)
        val s = summary(a)
        assertEquals(listOf("settings.json"), s.files)
        assertEquals(0, s.channels)
        assertFalse(s.hasPin)
    }

    @Test
    fun `inspect refuses a backup with a file its store cannot read`() {
        val cases = mapOf(
            "channels.json" to "a damaged channel list",
            "providers.json" to "a damaged subscription list",
            "settings.json" to "damaged settings",
            "queue_progress.json" to "damaged film and series places",
            "watch_progress.json" to "damaged places where films and episodes stopped",
            "youtube_playlists.json" to "damaged YouTube playlist places",
            "secrets.json" to "damaged keys",
            "guide/overrides.json" to "damaged guide matches",
        )
        for ((name, what) in cases) {
            val a = inspect(backupOf(sampleBackup + (name to "[1, 2, ")))
            assertEquals(name, 400, a.status)
            assertEquals(name, "This backup contains $what.", error(a))
        }
        // A lineup entry without its required fields is damage too, not an empty lineup.
        assertEquals(400, inspect(backupOf(sampleBackup + ("channels.json" to """{"channels":[{"name":"x"}]}"""))).status)
        // Not JSON at all.
        assertEquals("This backup contains damaged keys.", error(inspect(backupOf(sampleBackup + ("secrets.json" to "PIN=4321")))))
        // A PIN the page could never have set.
        val badPin = inspect(backupOf(sampleBackup + ("secrets.json" to """{"pin":"abc"}""")))
        assertEquals(400, badPin.status)
        assertEquals("This backup contains damaged keys.", error(badPin))
        assertFalse(journal.pending())
    }

    @Test
    fun `an import keeps the rules an edit on the page keeps`() {
        val files = sampleBackup + mapOf(
            "settings.json" to """{"firstRunDone":false,"firstRunStep":"PIN","firstRunMode":"SIMPLE","previewMinutes":99999,"guardPausedUntil":9999999999999,"guideSources":["ftp://x","https://a","https://a"],"catalogRefreshTime":"99:99"}""",
            "channels.json" to """{"channels":[{"id":"","number":0,"name":"Tom &amp; Jerry","url":" http://x "},{"id":"b","number":0,"name":"","url":"u"}]}""",
            "providers.json" to """{"providers":[{"id":"p","name":"  ","url":" http://h ","password":"pw"}]}""",
            "secrets.json" to """{"pin":""}""",
            // The same film twice (the first listed is the newest), a live channel, a place past the end,
            // a time below zero, an address for an id.
            "watch_progress.json" to """{"places":[""" +
                """{"provider":"p1","type":"FILM","id":"9","positionMs":120000,"updatedAt":5},""" +
                """{"provider":"p1","type":"FILM","id":"9","positionMs":60000,"updatedAt":1},""" +
                """{"provider":"p1","type":"FILM","id":"http://h/x","positionMs":60000,"updatedAt":1},""" +
                """{"provider":"p1","type":"LIVE","id":"c","positionMs":60000,"updatedAt":4},""" +
                """{"provider":"p1","type":"FILM","id":"past","positionMs":7000000,"durationMs":6000000,"updatedAt":3},""" +
                """{"provider":"p1","type":"FILM","id":"neg","positionMs":-1,"updatedAt":2}]}""",
        )
        val a = inspect(backupOf(files))
        assertEquals(a.text, 200, a.status)
        assertFalse(summary(a).hasPin)
        assertEquals(200, apply(summary(a).token).status)
        journal.complete()

        val st = JsonStore(File(dir, "settings.json"), AppSettings.serializer()) { AppSettings() }.current()
        assertEquals(AppSettings.MAX_PREVIEW_MINUTES, st.previewMinutes)
        assertEquals(0L, st.guardPausedUntil)
        assertEquals(true, st.firstRunDone)
        // A backup taken mid first run brings none of it back.
        assertEquals(null, st.firstRunStep)
        assertEquals(null, st.firstRunMode)
        assertEquals(listOf("https://a"), st.guideSources)
        val lineup = JsonStore(File(dir, "channels.json"), ChannelList.serializer()) { ChannelList() }.current().channels
        assertEquals(listOf(1, 2), lineup.map { it.number })
        assertTrue(lineup.all { it.id.isNotBlank() })
        assertEquals("Tom & Jerry", lineup[0].name)
        assertEquals("http://x", lineup[0].url)
        assertEquals("Channel 2", lineup[1].name)
        val subs = JsonStore(File(dir, "providers.json"), ProviderList.serializer()) { ProviderList() }.current().providers
        assertEquals("Provider", subs.single().name)
        assertEquals("http://h", subs.single().url)
        assertEquals("pw", subs.single().password)
        assertEquals(null, JsonStore(File(dir, "secrets.json"), SecretsStore.Secrets.serializer()) { SecretsStore.Secrets() }.current().pin)
        val places = JsonStore(File(dir, "watch_progress.json"), WatchFile.serializer()) { WatchFile() }.current().places
        assertEquals(listOf("9" to 120_000L, "past" to 0L), places.map { it.id to it.positionMs })
        assertTrue(places[1].watched)
    }

    @Test
    fun `a backup without places where films stopped leaves the TVs own`() {
        setUpTv(pin = "1234")
        val session = auth.issue()
        val mine = """{"version":1,"places":[{"provider":"p1","type":"FILM","id":"1","positionMs":60000,"updatedAt":1}]}"""
        File(dir, "watch_progress.json").writeText(mine)
        val token = summary(inspect(backupOf(sampleBackup - "watch_progress.json"), token = session)).token
        assertEquals(200, apply(token, session).status)
        journal.complete()
        assertEquals(mine, File(dir, "watch_progress.json").readText())
    }

    @Test
    fun `inspect says what is wrong with a file`() {
        val file = backupOf(sampleBackup)
        val wrong = inspect(file, "wrong horse battery")
        assertEquals(400, wrong.status)
        assertTrue(error(wrong), error(wrong).startsWith("Wrong passphrase"))
        val notOne = inspect("hello, this is a holiday photo".toByteArray())
        assertEquals(400, notOne.status)
        assertTrue(error(notOne), error(notOne).contains("not a Telly backup"))
        val newer = inspect("TELLYBAK".toByteArray() + byteArrayOf(2) + ByteArray(60))
        assertEquals(400, newer.status)
        assertTrue(error(newer), error(newer).contains("newer Telly"))
        assertTrue(error(newer), error(newer).contains("update this TV first"))
        val noPass = inspect(file, "")
        assertEquals(400, noPass.status)
    }

    @Test
    fun `one file is checked at a time`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        serve(routes(open = { b, p -> entered.countDown(); release.await(10, TimeUnit.SECONDS); Backup.open(b, p) }))
        var first: Answer? = null
        val t = thread { first = inspect(backupOf(sampleBackup)) }
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        val second = inspect(backupOf(sampleBackup))
        assertEquals(409, second.status)
        assertTrue(error(second), error(second).contains("Another file is being checked"))
        release.countDown()
        t.join(10_000)
        assertEquals(200, first!!.status)
        // Free again afterwards.
        assertEquals(200, inspect(backupOf(sampleBackup)).status)
    }

    @Test
    fun `a checked backup is dropped from memory when its time is up`() {
        val r = routes(pendingMs = 300)
        serve(r)
        assertEquals(200, inspect(backupOf(sampleBackup)).status)
        assertTrue(r.hasPending())
        val deadline = System.currentTimeMillis() + 5_000
        while (r.hasPending() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertFalse(r.hasPending())
    }

    @Test
    fun `inspect refuses a file over the size limit from its stated length`() {
        val c = URL("http://127.0.0.1:$port/api/backup/inspect").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/octet-stream")
        c.setRequestProperty("X-Telly-Passphrase", encode(passphrase))
        c.setFixedLengthStreamingMode(Backup.MAX_FILE_BYTES.toLong() + 1)
        // The answer comes before the body: the TV does not wait for 16 MB it would refuse anyway.
        val sent = runCatching { c.outputStream.use { it.write(ByteArray(64 * 1024)); it.flush() } }
        val status = runCatching { c.responseCode }.getOrNull()
        c.disconnect()
        assertTrue("sent=$sent status=$status", status == 413 || sent.isFailure)
        if (status != null) assertEquals(413, status)
    }

    @Test
    fun `inspect stops reading a body with no stated length at the limit`() {
        // Chunked, so the TV only learns the size by reading; it answers once it has read past the cap.
        Socket(InetAddress.getLoopbackAddress(), port).use { s ->
            s.soTimeout = 30_000
            val out = s.getOutputStream()
            out.write(
                ("POST /api/backup/inspect HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/octet-stream\r\n" +
                    "X-Telly-Passphrase: ${encode(passphrase)}\r\nTransfer-Encoding: chunked\r\n\r\n").toByteArray(),
            )
            val chunk = ByteArray(64 * 1024)
            var sent = 0L
            try {
                while (sent <= Backup.MAX_FILE_BYTES + chunk.size) {
                    out.write("${Integer.toHexString(chunk.size)}\r\n".toByteArray()); out.write(chunk); out.write("\r\n".toByteArray())
                    sent += chunk.size
                }
                out.flush()
            } catch (e: IOException) {
                // The TV answered and hung up before the rest arrived: also fine.
            }
            val head = runCatching { s.getInputStream().bufferedReader().readLine() }.getOrNull()
            // Some systems reset the connection before the answer is read; readCapped's own test holds the cap.
            // Stopping the read cancels the chunked body, and CIO's decoder may then answer its own
            // "HTTP/1.0 400" before the route's 413 goes out. Either way the upload is refused.
            if (head != null) assertTrue("head=[$head]", Regex("""HTTP/1\.[01] (413|400) .*""").matches(head))
        }
        // Still answering afterwards, and free for the next check once that one has let go. The
        // server may answer 413 before its handler has finished: wait for it rather than guess.
        val deadline = System.currentTimeMillis() + 10_000
        while (current.busy() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertFalse("the check never let go", current.busy())
        assertEquals(400, inspect("x".toByteArray()).status)
    }

    @Test
    fun `an upload is read up to the limit and no further`() = runBlocking {
        // An endless body: reading it all would never end, so the reader must stop at the cap.
        val body = ByteChannel(autoFlush = true)
        var written = 0L
        val writer = launch(Dispatchers.IO) {
            val chunk = ByteArray(8 * 1024)
            while (true) { body.writeFully(chunk); written += chunk.size }
        }
        val read = withTimeout(10_000) { BackupRoutes.readCapped(body, 100_000) }
        writer.cancel()
        assertEquals(null, read)
        assertTrue("written=$written", written < 100_000 + 256 * 1024)

        val small = ByteChannel(autoFlush = true)
        launch { small.writeFully(ByteArray(100_000) { 7 }); small.close(null) }
        assertArrayEquals(ByteArray(100_000) { 7 }, BackupRoutes.readCapped(small, 100_000))
    }

    // ---- Apply ----

    @Test
    fun `apply stages the backup, restarts, and the next start puts it in place`() {
        setUpTv(pin = "1234")
        val session = auth.issue()
        val ytBefore = """{"c9":{"index":1}}"""
        File(dir, "youtube_playlists.json").writeText(ytBefore)
        File(dir, "catalog").mkdirs(); File(dir, "catalog/catalog_p1.json").writeText("cached catalog")
        File(dir, "preview_checks.json").writeText("cached checks")
        File(dir, "guide/src_x.json").writeText("cached guide")
        val files = sampleBackup - "youtube_playlists.json"
        val token = summary(inspect(backupOf(files), token = session)).token
        val before = liveFiles()

        val a = apply(token, session)
        assertEquals(200, a.status)
        val done = applied(a)
        assertTrue(done.ok)
        assertTrue(done.signIn)
        assertEquals(files.keys, done.restored.toSet())
        assertTrue(done.restartsNow)
        assertTrue(done.restoreId, Regex("[0-9a-f]{32}").matches(done.restoreId))
        assertEquals(1, restarts)
        assertEquals("pending", result(done.restoreId))
        // Nothing live has changed yet: the running app could only write the old state back.
        assertEquals(before, liveFiles())
        assertTrue(journal.pending())
        // The page's session is gone; the TV is about to restart in any case.
        assertFalse(auth.isValid(session))

        // The next start, before any store opens its file.
        journal.complete()
        // Each file as the store reads it now: the backup's values.
        fun <T> stored(name: String, ser: kotlinx.serialization.KSerializer<T>, default: T) = JsonStore(File(dir, name), ser) { default }.current()
        fun <T> sent(name: String, ser: kotlinx.serialization.KSerializer<T>) = json.decodeFromString(ser, files.getValue(name))
        assertEquals(sent("channels.json", ChannelList.serializer()), stored("channels.json", ChannelList.serializer(), ChannelList()))
        assertEquals(sent("providers.json", ProviderList.serializer()), stored("providers.json", ProviderList.serializer(), ProviderList()))
        assertEquals(sent("settings.json", AppSettings.serializer()).copy(firstRunDone = true), stored("settings.json", AppSettings.serializer(), AppSettings()))
        assertEquals(sent("queue_progress.json", QueuePlayback.ProgressFile.serializer()), stored("queue_progress.json", QueuePlayback.ProgressFile.serializer(), QueuePlayback.ProgressFile()))
        assertEquals(sent("watch_progress.json", WatchFile.serializer()), stored("watch_progress.json", WatchFile.serializer(), WatchFile()))
        // Every key from the backup, but the TV's own PIN (M7: a restore keeps it).
        assertEquals(sent("secrets.json", SecretsStore.Secrets.serializer()).copy(pin = "1234"), stored("secrets.json", SecretsStore.Secrets.serializer(), SecretsStore.Secrets()))
        val matches = MapSerializer(String.serializer(), String.serializer())
        assertEquals(sent("guide/overrides.json", matches), stored("guide/overrides.json", matches, emptyMap()))
        assertEquals(ytBefore, File(dir, "youtube_playlists.json").readText())
        assertEquals("cached catalog", File(dir, "catalog/catalog_p1.json").readText())
        assertEquals("cached checks", File(dir, "preview_checks.json").readText())
        assertEquals("cached guide", File(dir, "guide/src_x.json").readText())
        assertFalse(File(dir, RestoreJournal.STAGING).exists())
        val reopened = JsonStore(File(dir, "channels.json"), ChannelList.serializer()) { ChannelList() }
        assertEquals(4, reopened.current().channels.size)
        // The page learns how it ended, by the id it was given, and nothing else.
        assertEquals("ok", result(done.restoreId))
        assertEquals("pending", result("0123456789abcdef0123456789abcdef"))
    }

    private fun result(id: String) =
        json.parseToJsonElement(ask("GET", "/api/backup/result?id=$id").text).let { (it as kotlinx.serialization.json.JsonObject)["state"].toString().trim('"') }

    @Test
    fun `the page hears when a restore failed and the TV kept what it had`() {
        setUpTv(pin = null)
        val before = liveFiles()
        val done = applied(apply(summary(inspect(backupOf(sampleBackup))).token))
        File(dir, "${RestoreJournal.STAGING}/channels.json").delete()
        journal.complete()
        assertEquals("failed", result(done.restoreId))
        assertEquals(before, liveFiles())
    }

    @Test
    fun `the result needs no sign-in and says only how it ended`() {
        setUpTv(pin = "1234")
        val done = applied(apply(summary(inspect(backupOf(sampleBackup), token = auth.issue())).token, auth.issue()))
        journal.complete()
        val a = ask("GET", "/api/backup/result?id=${done.restoreId}")
        assertEquals(200, a.status)
        assertEquals("""{"state":"ok"}""", a.text)
    }

    @Test
    fun `with Telly not in front, the restore waits for it to be opened`() {
        // The YouTube app is in front, or the TV is asleep: Telly is not restarted behind its back.
        inFront = false
        setUpTv(pin = "1234")
        val session = auth.issue()
        val done = applied(apply(summary(inspect(backupOf(sampleBackup), token = session)).token, session))
        assertFalse(done.restartsNow)
        assertEquals(0, restarts)
        assertTrue(journal.pending())
        // The page stays signed in to read; changes wait for the restart.
        assertTrue(auth.isValid(session))
    }

    @Test
    fun `while a restore is staged, nothing else is written or staged`() {
        setUpTv(pin = null)
        inFront = false
        val token = summary(inspect(backupOf(sampleBackup))).token
        assertEquals(200, apply(token).status)
        val staged = File(dir, RestoreJournal.MARKER).readText()
        // The TV now has the backup's PIN only once the restore is in place; sessions are new ones.
        val session = auth.issue()
        for (a in listOf(
            inspect(backupOf(sampleBackup), token = session),
            apply(token, session),
            export(passphrase, token = session),
            ask("PUT", "/api/auth/pin", """{"pin":"9999"}""".toByteArray(), token = session),
        )) {
            assertEquals(a.text, 409, a.status)
            assertTrue(a.text, a.text.contains("A restore is waiting for Telly to restart on the TV"))
        }
        // Reads still work, and the staged restore is the same one.
        assertEquals("pending", result("x"))
        assertEquals(staged, File(dir, RestoreJournal.MARKER).readText())
        assertEquals(null, secrets.current().pin)
    }

    @Test
    fun `a first PIN saved while an unsigned export waits keeps the export out`() {
        setUpTv(pin = null)
        val pinHeld = CountDownLatch(1); val releasePin = CountDownLatch(1); val exportWaits = CountDownLatch(1)
        pinWhileLocked = { pinHeld.countDown(); releasePin.await(10, TimeUnit.SECONDS) }
        serve(routes(beforeAuthLock = { exportWaits.countDown() }))
        // Someone saves the first PIN; it holds the lock while saving.
        var saved: Answer? = null
        val pinThread = thread { saved = ask("PUT", "/api/auth/pin", """{"pin":"2468"}""".toByteArray()) }
        assertTrue(pinHeld.await(10, TimeUnit.SECONDS))
        // Meanwhile an unsigned export passes the gate (no PIN yet) and waits for the lock.
        var exported: Answer? = null
        val exportThread = thread { exported = export(passphrase) }
        assertTrue(exportWaits.await(10, TimeUnit.SECONDS))
        Thread.sleep(100)
        releasePin.countDown()
        pinThread.join(10_000); exportThread.join(30_000)
        assertEquals(200, saved!!.status)
        assertEquals("2468", secrets.current().pin)
        // The export, checked again under the lock, finds a PIN and no session.
        assertEquals(exported!!.text, 401, exported!!.status)
    }

    @Test
    fun `a first PIN saved while an unsigned apply waits keeps the apply out`() {
        setUpTv(pin = null)
        val pinHeld = CountDownLatch(1); val releasePin = CountDownLatch(1); val applyWaits = CountDownLatch(1)
        serve(routes(beforeAuthLock = { applyWaits.countDown() }))
        val token = summary(inspect(backupOf(sampleBackup))).token
        pinWhileLocked = { pinHeld.countDown(); releasePin.await(10, TimeUnit.SECONDS) }
        var saved: Answer? = null
        val pinThread = thread { saved = ask("PUT", "/api/auth/pin", """{"pin":"2468"}""".toByteArray()) }
        assertTrue(pinHeld.await(10, TimeUnit.SECONDS))
        var applying: Answer? = null
        val applyThread = thread { applying = apply(token) }
        assertTrue(applyWaits.await(10, TimeUnit.SECONDS))
        Thread.sleep(100)
        releasePin.countDown()
        pinThread.join(10_000); applyThread.join(30_000)
        assertEquals(200, saved!!.status)
        assertEquals(applying!!.text, 401, applying!!.status)
        assertFalse(journal.pending())
        assertEquals(0, restarts)
    }

    private fun <T> restored(name: String, ser: kotlinx.serialization.KSerializer<T>, default: T) = JsonStore(File(dir, name), ser) { default }.current()

    @Test
    fun `a restore keeps the TV's PIN and takes the rest of the keys`() {
        setUpTv(pin = "1234")
        val session = auth.issue()
        val files = sampleBackup + ("secrets.json" to """{"pin":"9999","tmdbKey":"other-key"}""") +
            ("settings.json" to """{"mode":"FULL","pageServer":false}""")
        val token = summary(inspect(backupOf(files), token = session)).token
        val a = apply(token, session)
        assertEquals(a.text, 200, a.status)
        assertTrue(applied(a).signIn)
        journal.complete()
        val keys = restored("secrets.json", SecretsStore.Secrets.serializer(), SecretsStore.Secrets())
        assertEquals("1234", keys.pin)
        assertEquals("other-key", keys.tmdbKey)
        // A restore is finished from the page: it always comes back on.
        assertEquals(true, restored("settings.json", AppSettings.serializer(), AppSettings()).pageServer)
    }

    @Test
    fun `a TV without a PIN takes the backup's`() {
        setUpTv(pin = null)
        val token = summary(inspect(backupOf(sampleBackup + ("secrets.json" to """{"pin":"9999"}""")))).token
        val a = apply(token)
        assertEquals(a.text, 200, a.status)
        assertTrue(applied(a).signIn)
        journal.complete()
        assertEquals("9999", restored("secrets.json", SecretsStore.Secrets.serializer(), SecretsStore.Secrets()).pin)
    }

    @Test
    fun `a restore that cannot remove the PIN cannot bring an empty one either`() {
        setUpTv(pin = "1234")
        val session = auth.issue()
        val token = summary(inspect(backupOf(sampleBackup + ("secrets.json" to """{"pin":""}""")), token = session)).token
        assertEquals(200, apply(token, session).status)
        journal.complete()
        assertEquals("1234", restored("secrets.json", SecretsStore.Secrets.serializer(), SecretsStore.Secrets()).pin)
    }

    @Test
    fun `a backup without settings still ends first run and keeps the TV's settings`() {
        setUpTv(pin = null)
        runBlocking { settings.replace(AppSettings(guardEnabled = false, firstRunDone = false, pageServer = false)) }
        val token = summary(inspect(backupOf(sampleBackup - "settings.json"))).token
        assertEquals(200, apply(token).status)
        journal.complete()
        val s = restored("settings.json", AppSettings.serializer(), AppSettings())
        assertEquals(true, s.firstRunDone)
        assertEquals(true, s.pageServer)
        assertEquals(false, s.guardEnabled)
    }

    @Test
    fun `downloading a backup records when`() {
        var at: Long? = null
        serve(routes(exported = { at = it }))
        setUpTv(pin = "1234")
        assertEquals(null, at)
        assertEquals(200, export(passphrase, token = auth.issue()).status)
        assertEquals(now, at)
    }

    @Test
    fun `a refused export records nothing`() {
        var at: Long? = null
        serve(routes(exported = { at = it }))
        setUpTv(pin = "1234")
        assertEquals(401, export(passphrase).status)
        assertEquals(null, at)
    }

    @Test
    fun `the PIN can be changed but not removed`() {
        setUpTv(pin = "1234")
        serve(routes())
        val session = auth.issue()
        val removed = ask("PUT", "/api/auth/pin", """{"pin":""}""".toByteArray(), token = session)
        assertEquals(removed.text, 400, removed.status)
        assertTrue(removed.text, removed.text.contains("can be changed but not removed"))
        assertEquals("1234", secrets.current().pin)
        val changed = ask("PUT", "/api/auth/pin", """{"pin":"5678"}""".toByteArray(), token = session)
        assertEquals(changed.text, 200, changed.status)
        assertEquals("5678", secrets.current().pin)
        // Everyone else is signed out; the phone that changed it gets a new session.
        assertFalse(auth.isValid(session))
        assertTrue(auth.isValid(json.decodeFromString(ConfigServer.PinResponse.serializer(), changed.text).token))
    }

    @Test
    fun `no PIN cannot be saved as a PIN`() {
        setUpTv(pin = null)
        serve(routes())
        val answer = ask("PUT", "/api/auth/pin", """{"pin":"  "}""".toByteArray())
        assertEquals(answer.text, 400, answer.status)
        assertEquals(null, secrets.current().pin)
    }

    @Test
    fun `a PIN saved by one phone cannot be overwritten unsigned by another`() {
        setUpTv(pin = null)
        val firstHeld = CountDownLatch(1); val releaseFirst = CountDownLatch(1)
        var calls = 0
        pinWhileLocked = { if (calls++ == 0) { firstHeld.countDown(); releaseFirst.await(10, TimeUnit.SECONDS) } }
        var first: Answer? = null
        val t1 = thread { first = ask("PUT", "/api/auth/pin", """{"pin":"1111"}""".toByteArray()) }
        assertTrue(firstHeld.await(10, TimeUnit.SECONDS))
        var second: Answer? = null
        val t2 = thread { second = ask("PUT", "/api/auth/pin", """{"pin":"2222"}""".toByteArray()) }
        Thread.sleep(200)
        releaseFirst.countDown()
        t1.join(10_000); t2.join(10_000)
        assertEquals(200, first!!.status)
        assertEquals(401, second!!.status)
        assertEquals("1111", secrets.current().pin)
    }

    @Test
    fun `one export at a time`() {
        setUpTv(pin = "1234")
        val sealing = CountDownLatch(1); val release = CountDownLatch(1)
        serve(routes(seal = { f, p, v, t -> sealing.countDown(); release.await(10, TimeUnit.SECONDS); Backup.seal(f, p, v, t) }))
        val session = auth.issue()
        var first: Answer? = null
        val t = thread { first = export(passphrase, token = session) }
        assertTrue(sealing.await(10, TimeUnit.SECONDS))
        val second = export(passphrase, token = session)
        assertEquals(409, second.status)
        release.countDown()
        t.join(30_000)
        assertEquals(200, first!!.status)
    }

    @Test
    fun `without a PIN before or after, the page need not sign in`() {
        val token = summary(inspect(backupOf(mapOf("settings.json" to """{"previewMinutes":5}""")))).token
        val a = apply(token)
        assertEquals(200, a.status)
        assertFalse(applied(a).signIn)
    }

    @Test
    fun `apply refuses an unknown, used or expired check`() {
        setUpTv(pin = null)
        assertEquals(400, apply("0123456789abcdef0123456789abcdef").status)
        assertEquals(400, apply("").status)

        val files = mapOf("settings.json" to """{"previewMinutes":9}""")
        val first = summary(inspect(backupOf(files))).token
        assertEquals(200, apply(first).status)
        journal.complete() // the restart
        val reused = apply(first)
        assertEquals(400, reused.status)
        assertTrue(error(reused), error(reused).contains("Check the file again"))

        val late = summary(inspect(backupOf(files))).token
        now += 5 * 60_000L + 1
        assertEquals(400, apply(late).status)
        assertEquals(1, restarts)
    }

    @Test
    fun `only the latest check can be applied`() {
        val older = summary(inspect(backupOf(mapOf("settings.json" to """{"previewMinutes":1}""")))).token
        val newer = summary(inspect(backupOf(mapOf("settings.json" to """{"previewMinutes":2}""")))).token
        assertEquals(400, apply(older).status)
        assertEquals(200, apply(newer).status)
        journal.complete()
        assertTrue(File(dir, "settings.json").readText().contains("2"))
    }

    @Test
    fun `a bad file leaves everything as it was`() {
        setUpTv(pin = null)
        val before = liveFiles()
        assertEquals(400, inspect(backupOf(sampleBackup), "wrong horse battery").status)
        assertEquals(400, inspect("TELLYBAK".toByteArray() + ByteArray(80)).status)
        assertEquals(400, inspect(backupOf(sampleBackup + ("secrets.json" to "{"))).status)
        assertEquals(before, liveFiles())
        assertFalse(journal.pending())
        assertEquals(0, restarts)
    }

    // ---- Who may import ----

    @Test
    fun `a fresh install imports without a PIN, then asks for the backup's`() {
        // Nothing set up: no files at all, as on a new install.
        val token = summary(inspect(backupOf(sampleBackup))).token
        val a = apply(token)
        assertEquals(200, a.status)
        assertTrue(applied(a).signIn)
        journal.complete()
        assertTrue(File(dir, "secrets.json").readText().contains("4321"))
    }

    @Test
    fun `with a PIN set, import needs the session`() {
        setUpTv(pin = "1234")
        assertEquals(401, inspect(backupOf(sampleBackup)).status)
        val token = summary(inspect(backupOf(sampleBackup), token = auth.issue())).token
        assertEquals(401, apply(token).status)
        assertFalse(journal.pending())
        assertEquals(0, restarts)
    }

    @Test
    fun `apply checks the sign-in again when it commits`() {
        // Checked on a TV with no PIN; then a PIN is set (from another phone) before "Replace". The
        // gate let the request in a moment ago; the commit itself must still refuse it. Served
        // without the gate here, so only the commit's own check stands.
        setUpTv(pin = null)
        serve(routes(), gate = false)
        val token = summary(inspect(backupOf(sampleBackup))).token
        runBlocking { secrets.update { it.copy(pin = "5555") } }
        val refused = apply(token)
        assertEquals(401, refused.status)
        assertFalse(journal.pending())
        assertEquals(0, restarts)
        // The same check, signed in, goes through.
        assertEquals(200, apply(token, auth.issue()).status)
        assertTrue(journal.pending())
    }

    private fun cancel(session: String? = null) = ask("POST", "/api/backup/cancel", "{}".toByteArray(), token = session)

    @Test
    fun `a restore still waiting can be cancelled, and the page can write again`() {
        setUpTv(pin = "1234")
        inFront = false
        val session = auth.issue()
        val before = liveFiles()
        val done = applied(apply(summary(inspect(backupOf(sampleBackup), token = session)).token, session))
        assertEquals(409, inspect(backupOf(sampleBackup), token = session).status)
        // Signed out: no.
        assertEquals(401, cancel().status)
        assertTrue(journal.pending())
        val a = cancel(session)
        assertEquals(a.text, 200, a.status)
        assertFalse(journal.pending())
        assertEquals(before, liveFiles())
        assertEquals("pending", result(done.restoreId))
        // Writes and checks work again.
        assertEquals(200, inspect(backupOf(sampleBackup), token = session).status)
        assertEquals(404, cancel(session).status)
    }

    @Test
    fun `a restore under way cannot be cancelled`() {
        setUpTv(pin = null)
        inFront = false
        apply(summary(inspect(backupOf(sampleBackup))).token)
        // The TV began putting it in place (phase forward) and lost power.
        val crashing = RestoreJournal(dir, step = { if (it == "verified") throw IllegalStateException("power cut") })
        runCatching { crashing.complete() }
        val a = cancel()
        assertEquals(409, a.status)
        assertTrue(error(a), error(a).contains("already started"))
        assertTrue(journal.pending())
    }

    @Test
    fun `a restore the TV cannot finish is reported, and changes stay refused`() {
        setUpTv(pin = null)
        val done = applied(apply(summary(inspect(backupOf(sampleBackup))).token))
        // The next start: secrets.json cannot go in place, and the disk is too full to roll back.
        failRename = setOf("secrets.json"); fullDisk = true
        val outcome = journal.complete()!!
        assertFalse(outcome.done)
        assertEquals("stuck", result(done.restoreId))
        assertEquals(409, inspect(backupOf(sampleBackup)).status)
        assertEquals(409, cancel().status)
        // The start after that, with room again: it ends, with the old files.
        failRename = emptySet(); fullDisk = false
        assertFalse(journal.complete()!!.ok)
        assertEquals("failed", result(done.restoreId))
    }

    @Test
    fun `a PIN save that waited while a restore was staged is refused`() {
        setUpTv(pin = null)
        // Between the gate letting the save in and the save taking the lock, "Replace" staged a restore.
        pinWhileLocked = { if (!journal.pending()) journal.stage("r-meanwhile", mapOf("settings.json" to "{}".toByteArray())) }
        val a = ask("PUT", "/api/auth/pin", """{"pin":"2468"}""".toByteArray())
        assertEquals(a.text, 409, a.status)
        assertEquals(null, secrets.current().pin)
    }

    @Test
    fun `signing in while the PIN is being changed checks the new PIN`() {
        setUpTv(pin = "1234")
        val owner = auth.issue()
        val held = CountDownLatch(1); val release = CountDownLatch(1); val loginWaits = CountDownLatch(1)
        pinWhileLocked = { held.countDown(); release.await(10, TimeUnit.SECONDS) }
        loginBeforeLock = { loginWaits.countDown() }
        var changed: Answer? = null
        val t1 = thread { changed = ask("PUT", "/api/auth/pin", """{"pin":"5678"}""".toByteArray(), token = owner) }
        assertTrue(held.await(10, TimeUnit.SECONDS))
        // Someone signs in with the old PIN while it is being changed.
        var login: Answer? = null
        val t2 = thread { login = ask("POST", "/api/auth/login", """{"pin":"1234"}""".toByteArray()) }
        assertTrue(loginWaits.await(10, TimeUnit.SECONDS))
        Thread.sleep(100)
        release.countDown()
        t1.join(10_000); t2.join(10_000)
        assertEquals(200, changed!!.status)
        assertEquals("5678", secrets.current().pin)
        // The old PIN no longer opens the page: no session outlives the change.
        assertEquals(login!!.text, 401, login!!.status)
    }

    // "Forgot PIN?" (ADR-033): the TV shows a one-time code; the page signs in with it once and then sets a new PIN.

    @Test
    fun `forgot PIN shows a code on the TV without a session and the code signs in once`() {
        setUpTv(pin = "1234")
        serve(routes())
        val first = ask("POST", "/api/auth/forgot", "{}".toByteArray())
        assertEquals(200, first.status)
        assertTrue(first.text.contains("\"state\":\"shown\""))
        val code = auth.code.value!!.code
        // Asking again keeps the same code on the TV.
        assertTrue(ask("POST", "/api/auth/forgot", "{}".toByteArray()).text.contains("\"state\":\"showing\""))
        assertEquals(code, auth.code.value!!.code)

        val wrong = ask("POST", "/api/auth/login", """{"code":"${if (code == "000000") "111111" else "000000"}"}""".toByteArray())
        assertEquals(401, wrong.status)

        val ok = ask("POST", "/api/auth/login", """{"code":"$code"}""".toByteArray())
        assertEquals(200, ok.status)
        val answer = json.decodeFromString(ConfigServer.LoginResponse.serializer(), ok.text)
        assertTrue(answer.changePin)
        assertTrue(auth.isValid(answer.token))
        assertEquals(null, auth.code.value)
        assertEquals(401, ask("POST", "/api/auth/login", """{"code":"$code"}""".toByteArray()).status)

        // The code's session may set the new PIN.
        assertEquals(200, ask("PUT", "/api/auth/pin", """{"pin":"5678"}""".toByteArray(), token = answer.token).status)
        assertEquals("5678", secrets.current().pin)
    }

    @Test
    fun `forgot PIN with no PIN set shows nothing`() {
        setUpTv(pin = null)
        serve(routes())
        assertTrue(ask("POST", "/api/auth/forgot", "{}".toByteArray()).text.contains("\"state\":\"nopin\""))
        assertEquals(null, auth.code.value)
    }

    @Test
    fun `a PIN sign-in never says to change the PIN`() {
        setUpTv(pin = "1234")
        serve(routes())
        val ok = ask("POST", "/api/auth/login", """{"pin":"1234"}""".toByteArray())
        assertFalse(json.decodeFromString(ConfigServer.LoginResponse.serializer(), ok.text).changePin)
    }
}
