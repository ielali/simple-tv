package com.ielali.simpletv.config

import com.ielali.simpletv.data.AppSettings
import com.ielali.simpletv.data.Backup
import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.data.ChannelList
import com.ielali.simpletv.data.JsonStore
import com.ielali.simpletv.data.PlaylistMode
import com.ielali.simpletv.data.PlaylistSpec
import com.ielali.simpletv.data.Provider
import com.ielali.simpletv.data.ProviderKind
import com.ielali.simpletv.data.ProviderList
import com.ielali.simpletv.data.SecretsStore
import com.ielali.simpletv.data.SourceType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

/**
 * Export and import end to end (ADR-037): a real config-server engine with the PIN gate in front of
 * the backup routes, and the household's stores on files in a temporary directory.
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
    private val queue = JsonStore(File(dir, "queue_progress.json"), JsonObject.serializer()) { JsonObject(emptyMap()) }
    private val ytPlaylists = JsonStore(File(dir, "youtube_playlists.json"), JsonObject.serializer()) { JsonObject(emptyMap()) }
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
        ytPlaylists.backup("youtube_playlists.json"),
        secrets.backup("secrets.json"),
        overrides.backup("guide/overrides.json"),
    )

    private val auth = PinAuth()
    private var now = 1_764_547_200_000L // 2025-12-01T00:00:00Z
    private val restoredNames = mutableListOf<Set<String>>()
    private val routes = BackupRoutes(
        files = slots,
        pin = { secrets.current().pin },
        auth = auth,
        appVersion = { "0.1.130" },
        restoring = { names, write -> write(); restoredNames += names },
        clock = { now },
        zone = TimeZone.getTimeZone("Australia/Sydney"),
    )
    private lateinit var engine: ApplicationEngine
    private var port = 0

    private val passphrase = "correct horse battery"
    private val providerPassword = "pa55-word-xyz"
    private val streamHost = "secret-host.example"

    private val live = Channel(id = "c1", number = 1, name = "News", url = "http://$streamHost/live/alice/$providerPassword/1.ts", providerId = "p1")
    private val yt = Channel(id = "c2", number = 2, name = "Clips", type = SourceType.YOUTUBE, url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
    private val films = Channel(id = "c3", number = 3, name = "Films", type = SourceType.FILMS, url = "", playlist = PlaylistSpec(PlaylistMode.FILM, "p1"))
    private val series = Channel(id = "c4", number = 4, name = "Series", type = SourceType.SERIES, url = "", playlist = PlaylistSpec(PlaylistMode.SERIES, "p1"))
    private val provider = Provider(id = "p1", name = "Sub", kind = ProviderKind.XTREAM, url = "http://$streamHost", username = "alice", password = providerPassword)

    @Before
    fun start() {
        engine = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }) }
            routing {
                pinGate(auth) { !secrets.current().pin.isNullOrEmpty() }
                with(routes) { install() }
            }
        }.start(wait = false)
        port = runBlocking { engine.resolvedConnectors().first().port }
    }

    @After
    fun stop() {
        engine.stop(100, 500)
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

    private fun export(pass: String, confirm: String = pass, token: String? = null) =
        ask("POST", "/api/backup/export", """{"passphrase":${Json.encodeToString(String.serializer(), pass)},"confirm":${Json.encodeToString(String.serializer(), confirm)}}""".toByteArray(), token = token)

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
        queue.replace(json.decodeFromString(JsonObject.serializer(), """{"byChannel":{"c3":{"itemId":"9","positionMs":1000}}}"""))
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
            "youtube_playlists.json" to """{"c2":{"index":3,"videoId":"abc","seconds":40}}""",
            "secrets.json" to """{"pin":"4321","tmdbKey":"tmdb-key-123","ytRefreshToken":"refresh-tok-456"}""",
            "guide/overrides.json" to """{"c1":"bbc.uk|BBC","c2":"","c3":"x|Y"}""",
        )
    }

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
    fun `export refuses a passphrase typed differently, too short or blank`() {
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
            if (head != null) assertTrue(head, head.startsWith("HTTP/1.1 413"))
        }
        // Still answering afterwards.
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
    fun `apply replaces the files the backup has and leaves the rest and the caches alone`() {
        setUpTv(pin = "1234")
        val session = auth.issue()
        val ytBefore = """{"c9":{"index":1}}"""
        runBlocking { ytPlaylists.backup("youtube_playlists.json").restore(ytBefore.toByteArray()) }
        File(dir, "catalog").mkdirs(); File(dir, "catalog/catalog_p1.json").writeText("cached catalog")
        File(dir, "preview_checks.json").writeText("cached checks")
        File(dir, "guide/src_x.json").writeText("cached guide")
        val files = sampleBackup - "youtube_playlists.json"
        val token = summary(inspect(backupOf(files), token = session)).token

        val a = apply(token, session)
        assertEquals(200, a.status)
        assertTrue(applied(a).ok)
        for ((name, text) in files) assertEquals(name, text, File(dir, name).readText())
        assertEquals(ytBefore, File(dir, "youtube_playlists.json").readText())
        assertEquals("cached catalog", File(dir, "catalog/catalog_p1.json").readText())
        assertEquals("cached checks", File(dir, "preview_checks.json").readText())
        assertEquals("cached guide", File(dir, "guide/src_x.json").readText())
        // No temporary files left beside them.
        assertTrue(dir.walk().none { it.name.endsWith(".tmp") })
        assertEquals(listOf(files.keys), restoredNames)
    }

    @Test
    fun `after apply the running stores hold the backup`() {
        setUpTv(pin = "1234")
        val session = auth.issue()
        val imported = ChannelList(channels = listOf(live.copy(id = "n1", number = 7, name = "Imported")))
        val files = mapOf(
            "channels.json" to json.encodeToString(ChannelList.serializer(), imported),
            "settings.json" to """{"guardEnabled":true,"previewMinutes":5}""",
            "secrets.json" to """{"pin":"1234","tmdbKey":"new-key"}""",
        )
        val token = summary(inspect(backupOf(files), token = session)).token
        assertEquals(200, apply(token, session).status)
        assertEquals(listOf("Imported"), channels.current().channels.map { it.name })
        assertEquals(listOf("Imported"), channels.value.value.channels.map { it.name })
        assertEquals(5, settings.current().previewMinutes)
        assertTrue(settings.current().guardEnabled)
        assertEquals("new-key", secrets.current().tmdbKey)
        // The PIN did not change: the page stays signed in.
        assertFalse(applied(apply(summary(inspect(backupOf(files), token = session)).token, session)).signIn)
        assertTrue(auth.isValid(session))
    }

    @Test
    fun `a new PIN in the backup signs everyone out`() {
        setUpTv(pin = "1234")
        val session = auth.issue()
        val token = summary(inspect(backupOf(sampleBackup), token = session)).token
        val a = apply(token, session)
        assertEquals(200, a.status)
        assertTrue(applied(a).signIn)
        assertEquals("4321", secrets.current().pin)
        assertFalse(auth.isValid(session))
        assertEquals(401, inspect(backupOf(sampleBackup), token = session).status)
    }

    @Test
    fun `apply refuses an unknown, used or expired check`() {
        setUpTv(pin = null)
        assertEquals(400, apply("0123456789abcdef0123456789abcdef").status)
        assertEquals(400, apply("").status)

        val files = mapOf("settings.json" to """{"previewMinutes":9}""")
        val first = summary(inspect(backupOf(files))).token
        assertEquals(200, apply(first).status)
        val reused = apply(first)
        assertEquals(400, reused.status)
        assertTrue(error(reused), error(reused).contains("Check the file again"))

        val late = summary(inspect(backupOf(files))).token
        now += 5 * 60_000L + 1
        assertEquals(400, apply(late).status)
        assertEquals(9, settings.current().previewMinutes)
    }

    @Test
    fun `only the latest check can be applied`() {
        val older = summary(inspect(backupOf(mapOf("settings.json" to """{"previewMinutes":1}""")))).token
        val newer = summary(inspect(backupOf(mapOf("settings.json" to """{"previewMinutes":2}""")))).token
        assertEquals(400, apply(older).status)
        assertEquals(200, apply(newer).status)
        assertEquals(2, settings.current().previewMinutes)
    }

    @Test
    fun `a bad file leaves everything as it was`() {
        setUpTv(pin = null)
        val before = Backup.FILES.associateWith { File(dir, it).takeIf(File::exists)?.readText() }
        assertEquals(400, inspect(backupOf(sampleBackup), "wrong horse battery").status)
        assertEquals(400, inspect("TELLYBAK".toByteArray() + ByteArray(80)).status)
        assertEquals(before, Backup.FILES.associateWith { File(dir, it).takeIf(File::exists)?.readText() })
        assertTrue(restoredNames.isEmpty())
    }

    // ---- Who may import ----

    @Test
    fun `a fresh install imports without a PIN, then asks for the backup's`() {
        // Nothing set up: no files at all, as on a new install.
        val token = summary(inspect(backupOf(sampleBackup))).token
        val a = apply(token)
        assertEquals(200, a.status)
        assertTrue(applied(a).signIn)
        assertEquals(4, channels.current().channels.size)
        assertEquals(401, inspect(backupOf(sampleBackup)).status)
    }

    @Test
    fun `with a PIN set, import needs the session`() {
        setUpTv(pin = "1234")
        assertEquals(401, inspect(backupOf(sampleBackup)).status)
        val token = summary(inspect(backupOf(sampleBackup), token = auth.issue())).token
        assertEquals(401, apply(token).status)
        assertNotNull(channels.current())
        assertEquals("1234", secrets.current().pin)
    }
}
