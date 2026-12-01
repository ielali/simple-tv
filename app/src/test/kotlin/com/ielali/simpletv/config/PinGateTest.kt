package com.ielali.simpletv.config

import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.Socket

/**
 * The sign-in gate guards what the router matches, not the raw text of the path: Ktor decodes each
 * segment and skips empty ones before matching, so `/%61pi/erase` and `//api/erase` reach the erase
 * route and must meet the gate.
 */
class PinGateTest {

    private val auth = PinAuth()
    @Volatile private var pin: String? = "1234"
    private lateinit var engine: ApplicationEngine
    private var port = 0

    @Before
    fun start() {
        engine = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
            install(ContentNegotiation) { json() }
            routing {
                pinGate(auth) { !pin.isNullOrEmpty() }
                get("/") { call.respondText("page") }
                get("/api/auth") { call.respondText("auth") }
                post("/api/auth/login") { call.respondText("login") }
                get("/api/status") { call.respondText("status") }
                put("/api/auth/pin") { call.respondText("pin set") }
                post("/api/erase") { call.respondText("erased") }
                post("/api/import/m3u") { call.respondText("imported") }
                get("/api/channels/{id}") { call.respondText("channel") }
                get("/preview/{token}/{name}") { call.respondText("preview") }
            }
        }.start(wait = false)
        port = runBlocking { engine.resolvedConnectors().first().port }
    }

    @After
    fun stop() = engine.stop(100, 500)

    /** Sends [path] exactly as written (HttpURLConnection may tidy it); answers the status line and headers. */
    private fun head(method: String, path: String, token: String? = null): List<String> =
        Socket(InetAddress.getLoopbackAddress(), port).use { s ->
            s.soTimeout = 10_000
            val auth = token?.let { "Authorization: Bearer $it\r\n" } ?: ""
            s.getOutputStream().write("$method $path HTTP/1.1\r\nHost: 127.0.0.1\r\n${auth}Content-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            s.getInputStream().bufferedReader().lineSequence().takeWhile { it.isNotEmpty() }.toList()
        }

    private fun status(method: String, path: String, token: String? = null): Int = head(method, path, token)[0].split(' ')[1].toInt()

    private fun noStore(method: String, path: String) =
        head(method, path).any { it.equals("Cache-Control: no-store", ignoreCase = true) }

    @Test
    fun `with a PIN set, protected routes need the session`() {
        assertEquals(401, status("POST", "/api/erase"))
        assertEquals(401, status("GET", "/api/status"))
        assertEquals(401, status("GET", "/api/channels/7"))
        assertEquals(401, status("POST", "/api/erase", token = "made-up"))
        assertEquals(200, status("POST", "/api/erase", token = auth.issue()))
    }

    @Test
    fun `encoded spellings of a protected route meet the gate too`() {
        for (path in listOf("/%61pi/import/m3u", "/%61%70%69/import/m3u", "/api/import/%6D3u", "/api/%69mport/m3u", "/%61pi/import/%6D3u")) {
            assertEquals(path, 401, status("POST", path))
        }
        assertEquals(401, status("GET", "/%61pi/status"))
        assertEquals(401, status("GET", "/%61pi/channels/7"))
        // The router skips empty segments, so a doubled slash reaches the route: the gate must see it too.
        for (path in listOf("//api/import/m3u", "/api//import/m3u", "//api//import//m3u", "//%61pi/import/m3u")) {
            assertEquals(path, 401, status("POST", path))
        }
        assertEquals(401, status("PUT", "//api/auth/pin"))
        assertEquals(401, status("POST", "//api/erase"))
        assertEquals(401, status("POST", "/%61pi/erase"))
        // Whatever the router makes of dots, they never get through.
        for (path in listOf("/./api/erase", "/x/../api/erase")) {
            assertNotEquals(path, 200, status("POST", path))
        }
    }

    @Test
    fun `every spelling of an api route is never cached`() {
        for ((method, path) in listOf("POST" to "/api/erase", "POST" to "//api/erase", "POST" to "/%61pi/erase", "GET" to "/api/auth", "GET" to "//api/auth", "GET" to "/%61pi/auth")) {
            assertTrue("$method $path", noStore(method, path))
        }
    }

    @Test
    fun `the open routes stay open`() {
        assertEquals(200, status("GET", "/api/auth"))
        assertEquals(200, status("POST", "/api/auth/login"))
        assertEquals(200, status("GET", "/"))
        assertEquals(200, status("GET", "/preview/abc/0.ts"))
        // Only the method that is open: posting to /api/auth is not signing in.
        assertNotEquals(200, status("POST", "/api/auth"))
    }

    @Test
    fun `without a PIN everything is open`() {
        pin = null
        assertEquals(200, status("POST", "/api/erase"))
        assertEquals(200, status("POST", "/%61pi/erase"))
        assertEquals(200, status("GET", "/api/status"))
    }
}
