package com.ielali.simpletv.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * KtorTransport (Apple's HTTP) against the HttpURLConnection fetcher the TV uses: the same requests
 * on the wire and the same results, recorded by a local server; and the rules where Ktor on its
 * own would differ (redirects, raw queries, errors, load). JVM only, so it lives here.
 */
class HttpFetcherParityTest {
    /**
     * Calls at once in the load test, more than Dispatchers.IO's 64 threads. Before slice 3b
     * KtorTransport blocked its callers while Ktor's Android engine read bodies on Dispatchers.IO,
     * so 64 blocked callers starved it; TextFetcher now suspends, and callers wait without a thread.
     */
    private val N = 96


    /** The HttpFetcher as it was before slice 3, kept as the reference. */
    private class LegacyHttpFetcher(private val connectTimeoutMs: Int, private val readTimeoutMs: Int) {
        fun post(url: String, form: Map<String, String>, headers: Map<String, String>): HttpResult {
            val body = form.entries.joinToString("&") { URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8") }
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            try {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                return HttpResult(code, stream?.bufferedReader()?.use { it.readText() }.orEmpty())
            } finally {
                conn.disconnect()
            }
        }

        fun get(url: String, headers: Map<String, String>): HttpResult {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = true
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            try {
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                return HttpResult(code, stream?.bufferedReader()?.use { it.readText() }.orEmpty())
            } finally {
                conn.disconnect()
            }
        }
    }

    /** What one request looked like on the wire, with the server's own port taken out. */
    private data class Seen(val line: String, val headers: List<String>, val body: String)

    /** Serves scripted raw responses, one connection at a time, and records each request. */
    private class Server(private val respond: (path: String, port: Int) -> ByteArray) : AutoCloseable {
        private val socket = ServerSocket(0, 200, InetAddress.getLoopbackAddress())
        val port = socket.localPort
        val seen = mutableListOf<Seen>()

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val c = runCatching { socket.accept() }.getOrNull() ?: break
                    c.use {
                        val input = c.getInputStream()
                        val head = readHead(input)
                        val lines = head.split("\r\n").filter { it.isNotEmpty() }
                        val length = lines.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
                        val body = ByteArray(length).also { b -> var n = 0; while (n < length) n += input.read(b, n, length - n) }
                        val headers = lines.drop(1).map { it.replace(":$port", ":PORT") }.sortedBy { it.lowercase() }
                        synchronized(seen) { seen += Seen(lines.first(), headers, String(body)) }
                        val path = lines.first().split(' ')[1]
                        c.getOutputStream().apply { write(respond(path, port)); flush() }
                    }
                }
            }
        }

        private fun readHead(input: InputStream): String {
            val out = ByteArrayOutputStream()
            var last4 = 0
            while (true) {
                val b = input.read()
                if (b < 0) break
                out.write(b)
                last4 = (last4 shl 8) or b
                if (last4 == 0x0D0A0D0A) break
            }
            return out.toString("UTF-8")
        }

        override fun close() = socket.close()
    }

    private fun response(status: String, body: ByteArray = ByteArray(0), vararg headers: String): ByteArray =
        ("HTTP/1.1 $status\r\n" + headers.joinToString("") { "$it\r\n" } +
            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray() + body

    private fun script(path: String, port: Int): ByteArray = when {
        path == "/ok" -> response("200 OK", "#EXTM3U\nم".toByteArray())
        path == "/forbidden" -> response("403 Forbidden", "blocked".toByteArray())
        path == "/missing" -> response("404 Not Found")
        path == "/latin" -> response("200 OK", "café".toByteArray(), "Content-Type: text/plain; charset=ISO-8859-1")
        path == "/moved" -> response("302 Found", "go".toByteArray(), "Location: /ok")
        path == "/moved-abs" -> response("301 Moved Permanently", ByteArray(0), "Location: http://127.0.0.1:$port/ok")
        path == "/twice" -> response("302 Found", ByteArray(0), "Location: /moved")
        path == "/to-https" -> response("302 Found", "secure".toByteArray(), "Location: https://127.0.0.1:$port/ok")
        path == "/json" -> response("200 OK", """{"a":1}""".toByteArray(), "Content-Type: application/json")
        path == "/token-moved" -> response("302 Found", ByteArray(0), "Location: /token-result")
        path == "/token-result" -> response("200 OK", "done".toByteArray())
        path == "/token-307" -> response("307 Temporary Redirect", ByteArray(0), "Location: /token-result")
        path == "/loop" -> response("302 Found", ByteArray(0), "Location: /loop")
        path.startsWith("/playlist") -> response("200 OK", path.toByteArray())
        path.startsWith("/token") -> response("400 Bad Request", """{"error":"authorization_pending"}""".toByteArray())
        else -> response("500 Internal Server Error", "oops".toByteArray())
    }

    private fun ktor(connect: Int = 2_000, read: Int = 5_000) = KtorTransport(androidKtorClient(connect, read), androidDefaultUserAgent())

    private suspend fun bothGet(path: String, headers: Map<String, String>) {
        val (oldResult, oldSeen) = Server(::script).use { s -> LegacyHttpFetcher(2_000, 5_000).get("http://127.0.0.1:${s.port}$path", headers) to s.seen.toList() }
        val (newResult, newSeen) = Server(::script).use { s -> ktor().get("http://127.0.0.1:${s.port}$path", headers) to s.seen.toList() }
        assertEquals(oldResult, newResult, path)
        assertEquals(oldSeen, newSeen, path)
    }

    @Test
    fun `gets send the same requests and give the same results`() = runBlocking<Unit> {
        val ua = mapOf("User-Agent" to "IPTVSmartersPlayer")
        for (path in listOf("/ok", "/forbidden", "/missing", "/latin", "/json", "/other")) {
            bothGet(path, ua)
            bothGet(path, emptyMap())
        }
        bothGet("/ok", mapOf("Authorization" to "Basic dTpw", "Accept" to "application/json", "X-Extra" to "1"))
    }

    @Test
    fun `redirects are followed the same way`() = runBlocking<Unit> {
        for (path in listOf("/moved", "/moved-abs", "/twice", "/to-https")) bothGet(path, mapOf("User-Agent" to "UA"))
    }

    @Test
    fun `form posts send the same requests and give the same results`() = runBlocking<Unit> {
        val form = mapOf("client_id" to "abc.apps", "device_code" to "x y+z/=", "grant_type" to "urn:ietf:params:oauth:grant-type:device_code")
        val (oldResult, oldSeen) = Server(::script).use { s -> LegacyHttpFetcher(2_000, 5_000).post("http://127.0.0.1:${s.port}/token", form, mapOf("Accept" to "application/json")) to s.seen.toList() }
        val (newResult, newSeen) = Server(::script).use { s -> ktor().post("http://127.0.0.1:${s.port}/token", form, mapOf("Accept" to "application/json")) to s.seen.toList() }
        assertEquals(oldResult, newResult)
        assertEquals(oldSeen, newSeen)
    }

    @Test
    fun `an unreachable server throws an IOException`() = runBlocking<Unit> {
        val free = ServerSocket(0).use { it.localPort }
        assertFailsWith<IOException> { ktor(1_000, 1_000).get("http://127.0.0.1:$free/", emptyMap()) }
    }

    @Test
    fun `an unknown host and a silent server read as such`() = runBlocking<Unit> {
        val e = assertFailsWith<IOException> { ktor(2_000, 2_000).get("http://no-such-host.invalid/", emptyMap()) }
        assertTrue(FetchErrors.forNetwork(e).contains("could not be found"), FetchErrors.forNetwork(e))
        val silent = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        silent.use {
            val t = assertFailsWith<IOException> { ktor(1_000, 500).get("http://127.0.0.1:${silent.localPort}/", emptyMap()) }
            assertTrue(FetchErrors.forNetwork(t).contains("did not answer in time"), FetchErrors.forNetwork(t))
        }
    }

    @Test
    fun `the TV's fetcher is the HttpURLConnection one`() = runBlocking<Unit> {
        val (oldResult, oldSeen) = Server(::script).use { s -> LegacyHttpFetcher(2_000, 5_000).get("http://127.0.0.1:${s.port}/moved", emptyMap()) to s.seen.toList() }
        val (newResult, newSeen) = Server(::script).use { s -> HttpFetcher(2_000, 5_000).get("http://127.0.0.1:${s.port}/moved", emptyMap()) to s.seen.toList() }
        assertEquals(oldResult, newResult)
        assertEquals(oldSeen, newSeen)
    }

    @Test
    fun `the query goes out as written`() = runBlocking<Unit> {
        bothGet("/playlist?item=1&mode=m&item=2&sig=a%2Fb", emptyMap())
    }

    @Test
    fun `posts follow 302 as a get and stop at 307 like HttpURLConnection`() = runBlocking<Unit> {
        // 307 and 308: Android's own stack stops (the desktop JDK resends the POST), so the answer is pinned.
        Server(::script).use { s -> assertEquals(HttpResult(307, ""), ktor().post("http://127.0.0.1:${s.port}/token-307", mapOf("a" to "b"), emptyMap())) }
        for (path in listOf("/token-moved")) {
            val (o, oSeen) = Server(::script).use { s -> LegacyHttpFetcher(2_000, 5_000).post("http://127.0.0.1:${s.port}$path", mapOf("a" to "b"), emptyMap()) to s.seen.toList() }
            val (n, nSeen) = Server(::script).use { s -> ktor().post("http://127.0.0.1:${s.port}$path", mapOf("a" to "b"), emptyMap()) to s.seen.toList() }
            assertEquals(o, n, path)
            assertEquals(oSeen.map { it.line }, nSeen.map { it.line }, path)
        }
    }

    @Test
    fun `a redirect to another server keeps only its own query and drops Authorization`() = runBlocking<Unit> {
        Server { _, _ -> response("200 OK", "elsewhere".toByteArray()) }.use { other ->
            Server { _, _ -> response("302 Found", ByteArray(0), "Location: http://localhost:${other.port}/playlist?id=2") }.use { first ->
                val r = ktor().get("http://127.0.0.1:${first.port}/get.php?username=u&password=p", mapOf("Authorization" to "Bearer t", "User-Agent" to "UA"))
                assertEquals(HttpResult(200, "elsewhere"), r)
                val seen = other.seen.single()
                assertEquals("GET /playlist?id=2 HTTP/1.1", seen.line)
                assertTrue(seen.headers.none { it.startsWith("Authorization", true) }, seen.headers.toString())
                assertTrue(seen.headers.contains("User-Agent: UA"), seen.headers.toString())
            }
        }
    }

    @Test
    fun `a 21st follow-up is an error`() = runBlocking<Unit> {
        Server(::script).use { s -> assertFailsWith<IOException> { ktor().get("http://127.0.0.1:${s.port}/loop", emptyMap()) } }
    }

    @Test
    fun `a bad address is an IOException`() = runBlocking<Unit> {
        assertFailsWith<IOException> { ktor().get("http://provider.test:bogus/list.m3u", emptyMap()) }
        assertFailsWith<IOException> { LegacyHttpFetcher(2_000, 2_000).get("http://provider.test:bogus/list.m3u", emptyMap()) }
    }

    @Test
    fun `a caller's content type wins over the form default`() = runBlocking<Unit> {
        val headers = mapOf("Content-Type" to "application/example")
        val (_, oSeen) = Server(::script).use { s -> LegacyHttpFetcher(2_000, 5_000).post("http://127.0.0.1:${s.port}/token", mapOf("a" to "b"), headers) to s.seen.toList() }
        val (_, nSeen) = Server(::script).use { s -> ktor().post("http://127.0.0.1:${s.port}/token", mapOf("a" to "b"), headers) to s.seen.toList() }
        assertEquals(oSeen, nSeen)
    }

    // A deadline of its own, enforced by JUnit from another thread: a starved transport blocks its
    // threads, which ignore coroutine cancellation, so only this fails the test instead of the build.
    @org.junit.Test(timeout = 90_000)
    fun `many calls at once from the IO pool all finish`() = runBlocking<Unit> {
        Server(::script).use { s ->
            val t = ktor(2_000, 5_000)
            val results = (1..N).map { async(Dispatchers.IO) { t.get("http://127.0.0.1:${s.port}/ok", emptyMap()).code } }.awaitAll()
            assertEquals(List(N) { 200 }, results)
        }
    }

    @Test
    fun `only http and https addresses with a host are fetched`() = runBlocking<Unit> {
        assertFailsWith<IOException> { ktor().get("file:///tmp/playlist.m3u", emptyMap()) }
        Server(::script).use { s -> assertFailsWith<IOException> { ktor().get("http:///127.0.0.1:${s.port}/ok", emptyMap()) } }
    }

    @Test
    fun `cookies and authorization stay with their server and a get keeps a caller's content type`() = runBlocking<Unit> {
        Server { _, _ -> response("200 OK", "b".toByteArray()) }.use { other ->
            Server { _, _ -> response("302 Found", ByteArray(0), "Location: http://localhost:${other.port}/next") }.use { first ->
                ktor().get("http://127.0.0.1:${first.port}/start", mapOf("Cookie" to "s=1", "Authorization" to "Bearer t", "Content-Type" to "text/plain"))
                val h = other.seen.single().headers
                assertTrue(h.none { it.startsWith("Cookie", true) || it.startsWith("Authorization", true) }, h.toString())
                assertTrue(h.contains("Content-Type: text/plain"), h.toString())
            }
        }
    }

    @Test
    fun `a post redirected to a get drops its content headers`() = runBlocking<Unit> {
        Server(::script).use { s ->
            ktor().post("http://127.0.0.1:${s.port}/token-moved", mapOf("a" to "b"), mapOf("Content-Encoding" to "gzip", "Content-Language" to "en"))
            val get = s.seen.last()
            assertEquals("GET /token-result HTTP/1.1", get.line)
            assertTrue(get.headers.none { it.startsWith("Content-", true) }, get.headers.toString())
        }
    }

    @Test
    fun `a redirect between hosts nobody can name drops authorization`() = runBlocking<Unit> {
        Server { _, _ -> response("200 OK", "b".toByteArray()) }.use { other ->
            Server { _, _ -> response("302 Found", ByteArray(0), "Location: http://%6cocalhost:${other.port}/next") }.use { first ->
                runCatching { ktor().get("http://127.0.0.1:${first.port}/start", mapOf("Authorization" to "Bearer t")) }
                assertTrue(other.seen.all { seen -> seen.headers.none { it.startsWith("Authorization", true) } })
            }
        }
    }
}
