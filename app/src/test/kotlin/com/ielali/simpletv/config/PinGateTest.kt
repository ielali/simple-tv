package com.ielali.simpletv.config

import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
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
 * segment before matching, so `/%61pi/backup/export` reaches the export route and must meet the gate.
 */
class PinGateTest {

    private val auth = PinAuth()
    @Volatile private var pin: String? = "1234"
    @Volatile private var restoring = false
    @Volatile private var setupDone = false
    private lateinit var engine: ApplicationEngine
    private var port = 0

    @Before
    fun start() {
        engine = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
            install(ContentNegotiation) { json() }
            routing {
                pinGate(auth, pinSet = { !pin.isNullOrEmpty() }, setupDone = { setupDone }, restorePending = { restoring })
                restoreGate { restoring }
                get("/") { call.respondText("page") }
                get("/api/auth") { call.respondText("auth") }
                post("/api/auth/login") { call.respondText("login") }
                post("/api/auth/forgot") { call.respondText("code shown") }
                get("/api/auth/forgot") { call.respondText("not a route the page uses") }
                get("/api/status") { call.respondText("status") }
                post("/api/status") { call.respondText("not a route the page uses") }
                post("/api/backup/export") { call.respondText("exported") }
                put("/api/auth/pin") { call.respondText("pin set") }
                post("/api/erase") { call.respondText("erased") }
                get("/api/channels/{id}") { call.respondText("channel") }
                get("/api/catalog/{pid}/visibility") { call.respondText("categories") }
                put("/api/catalog/{pid}/visibility") { call.respondText("hidden or shown") }
                get("/preview/{token}/{name}") { call.respondText("preview") }
                post("/api/auth/logout") { call.respondText("out") }
                post("/api/backup/cancel") { call.respondText("cancelled") }
                get("/api/backup/result") { call.respondText("pending") }
                post("/preview/{token}") { call.respondText("not api") }
                get("/api/tv/form") { call.respondText("form") }
                post("/api/tv/form") { call.respondText("filled") }
                put("/api/tv/form") { call.respondText("not a route the page uses") }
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
        assertEquals(401, status("POST", "/api/backup/export"))
        assertEquals(401, status("GET", "/api/status"))
        assertEquals(401, status("GET", "/api/channels/7"))
        assertEquals(401, status("POST", "/api/backup/export", token = "made-up"))
        assertEquals(200, status("POST", "/api/backup/export", token = auth.issue()))
        // Which categories the TV hides (F4) is the household's to change.
        assertEquals(401, status("GET", "/api/catalog/p1/visibility"))
        assertEquals(401, status("PUT", "/api/catalog/p1/visibility"))
        assertEquals(401, status("PUT", "/%61pi/catalog/p1/visibility"))
        assertEquals(200, status("PUT", "/api/catalog/p1/visibility", token = auth.issue()))
    }

    @Test
    fun `encoded spellings of a protected route meet the gate too`() {
        for (path in listOf("/%61pi/backup/export", "/%61%70%69/backup/export", "/api/backup/%65xport", "/api/%62ackup/export", "/%61pi/backup/%65xport")) {
            assertEquals(path, 401, status("POST", path))
        }
        assertEquals(401, status("GET", "/%61pi/status"))
        assertEquals(401, status("GET", "/%61pi/channels/7"))
        // The router skips empty segments, so a doubled slash reaches the route: the gate must see it too.
        for (path in listOf("//api/backup/export", "/api//backup/export", "//api//backup//export", "//%61pi/backup/export")) {
            assertEquals(path, 401, status("POST", path))
        }
        assertEquals(401, status("PUT", "//api/auth/pin"))
        assertEquals(401, status("POST", "//api/erase"))
        assertEquals(401, status("POST", "/%61pi/erase"))
        // Whatever the router makes of dots, they never get through.
        for (path in listOf("/./api/backup/export", "/x/../api/backup/export")) {
            assertNotEquals(path, 200, status("POST", path))
        }
    }

    @Test
    fun `every spelling of an api route is never cached`() {
        for ((method, path) in listOf("POST" to "/api/backup/export", "POST" to "//api/backup/export", "POST" to "/%61pi/backup/export", "GET" to "/api/auth", "GET" to "//api/auth")) {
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
    fun `the TV's form is open to its token alone, also with no PIN after first run`() {
        // TvFormRoutes checks the QR code's token; the PIN gate lets the phone reach it.
        assertEquals(200, status("GET", "/api/tv/form"))
        assertEquals(200, status("POST", "/api/tv/form"))
        assertEquals(401, status("PUT", "/api/tv/form"))
        pin = null; setupDone = true
        assertEquals(200, status("POST", "/api/tv/form"))
        // A restore waiting: the fill is a write like any other.
        restoring = true
        assertEquals(409, status("POST", "/api/tv/form"))
    }

    @Test
    fun `without a PIN everything is open during first run`() {
        pin = null
        assertEquals(200, status("POST", "/api/backup/export"))
        assertEquals(200, status("POST", "/%61pi/backup/export"))
        assertEquals(200, status("GET", "/api/status"))
    }

    @Test
    fun `while a restore waits, every api write is refused and reads still work`() {
        restoring = true
        val session = auth.issue()
        for ((method, path) in listOf("POST" to "/api/backup/export", "PUT" to "/api/auth/pin", "PUT" to "/api/catalog/p1/visibility", "POST" to "/api/erase", "POST" to "//api/erase", "POST" to "/%61pi/erase")) {
            assertEquals("$method $path", 409, status(method, path, session))
        }
        assertEquals(200, status("GET", "/api/status", session))
        assertEquals(200, status("GET", "/api/auth"))
        assertEquals(200, status("POST", "/api/auth/login"))
        assertEquals(200, status("POST", "/api/auth/logout", session))
        assertEquals(200, status("POST", "/preview/abc"))
        // Cancelling the waiting restore is how it is lifted; it still needs the session.
        assertEquals(200, status("POST", "/api/backup/cancel", session))
        assertEquals(401, status("POST", "/api/backup/cancel"))
        // Signed out is still signed out.
        assertEquals(401, status("POST", "/api/backup/export"))
        restoring = false
        assertEquals(200, status("POST", "/api/backup/export", session))
    }

    @Test
    fun `forgot PIN is open without a session only as a POST and is never cached`() {
        assertEquals(200, status("POST", "/api/auth/forgot"))
        assertEquals(401, status("GET", "/api/auth/forgot"))
        assertTrue(noStore("POST", "/api/auth/forgot"))
    }

    @Test
    fun `forgot PIN still answers while a restore waits`() {
        restoring = true
        assertEquals(200, status("POST", "/api/auth/forgot"))
    }

    @Test
    fun `after first run a TV without a PIN only lets the page set one`() {
        pin = null
        setupDone = true
        for ((method, path) in listOf("POST" to "/api/backup/export", "GET" to "/api/channels/7", "PUT" to "/api/catalog/p1/visibility",
            "POST" to "/api/erase", "POST" to "//api/erase", "POST" to "/%61pi/erase", "POST" to "/api/backup/cancel")) {
            val answer = head(method, path)
            assertEquals("$method $path", "403", answer[0].split(' ')[1])
        }
        // What the page needs to show Set a PIN, and setting it.
        assertEquals(200, status("GET", "/api/auth"))
        assertEquals(200, status("GET", "/api/status"))
        assertEquals(200, status("PUT", "/api/auth/pin"))
        assertEquals(200, status("POST", "/api/auth/login"))
        assertEquals(200, status("POST", "/api/auth/forgot"))
        assertEquals(200, status("GET", "/"))
        assertEquals(200, status("GET", "/preview/abc/0.ts"))
        // Only the open methods: these spellings are not the open routes.
        assertEquals(403, status("GET", "/api/auth/forgot"))
        assertEquals(403, status("POST", "/api/auth/logout"))
        assertEquals(403, status("POST", "/api/status"))
        // A restore's result stays readable: it says only pending, ok or failed for an id its page knows (ADR-037).
        assertEquals(200, status("GET", "/api/backup/result"))
        // A session from before does not get round it: there is no PIN to have signed in with.
        assertEquals(403, status("POST", "/api/backup/export", token = auth.issue()))
    }

    @Test
    fun `a TV without a PIN whose restore waits can still cancel it`() {
        pin = null
        setupDone = true
        restoring = true
        assertEquals(200, status("POST", "/api/backup/cancel"))
        assertEquals(200, status("GET", "/api/channels/7"))
        // Every other write still waits for the restart.
        assertEquals(409, status("POST", "/api/erase"))
        restoring = false
        assertEquals(403, status("POST", "/api/backup/cancel"))
    }

    @Test
    fun `the set a PIN answer says so`() {
        pin = null
        setupDone = true
        val body = Socket(InetAddress.getLoopbackAddress(), port).use { s ->
            s.getOutputStream().write("GET /api/channels/7 HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".toByteArray())
            s.getInputStream().bufferedReader().readText()
        }
        assertTrue(body, body.contains("\"setpin\""))
    }

    @Test
    fun `once the PIN is set the ordinary gate takes over`() {
        setupDone = true
        assertEquals(401, status("POST", "/api/backup/export"))
        assertEquals(200, status("POST", "/api/backup/export", token = auth.issue()))
    }
}
