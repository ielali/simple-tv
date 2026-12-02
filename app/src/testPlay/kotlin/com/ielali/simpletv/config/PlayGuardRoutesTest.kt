package com.ielali.simpletv.config

import com.ielali.simpletv.data.AppSettings
import com.ielali.simpletv.guard.NoGuard
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/**
 * The play build's guard routes on a real engine, set up as ConfigServer sets up its own: GET
 * /api/guard says only that there is no guard, and the guard's other routes do not exist.
 */
class PlayGuardRoutesTest {

    private lateinit var engine: ApplicationEngine
    private var port = 0
    private var settings = AppSettings(guardEnabled = true, guardPausedUntil = 0L)

    @Before
    fun start() {
        val ctx = GuardRouteContext(NoGuard, { settings }, { change -> settings = change(settings); settings })
        engine = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }) }
            routing { with(GuardRoutes) { install(ctx) } }
        }.start(wait = false)
        port = runBlocking { engine.resolvedConnectors().first().port }
    }

    @After
    fun stop() = engine.stop(100, 500)

    private fun ask(method: String, path: String, body: String? = null): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 5_000
        c.readTimeout = 10_000
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val status = c.responseCode
        val text = (if (status < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() } ?: ""
        return (status to text).also { c.disconnect() }
    }

    @Test
    fun `api guard answers only that there is no guard`() {
        assertEquals(200 to """{"available":false}""", ask("GET", "/api/guard"))
    }

    @Test
    fun `the guard's other routes do not exist`() {
        assertEquals(404, ask("POST", "/api/guard/pause", """{"minutes":15}""").first)
        assertEquals(404, ask("POST", "/api/guard/resume").first)
        assertEquals(404, ask("POST", "/api/guard/youtube-picker/remember").first)
        assertEquals(404, ask("DELETE", "/api/guard/youtube-picker").first)
        assertEquals(404, ask("GET", "/api/debug/youtube-screen").first)
        assertEquals(0L, settings.guardPausedUntil)
    }
}
