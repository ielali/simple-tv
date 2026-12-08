package com.ielali.simpletv.config

import com.ielali.simpletv.data.ModeRules
import com.ielali.simpletv.data.TvMode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class PageRoutesTest {
    @Volatile private var simple = false
    @Volatile private var restoring = false
    @Volatile private var saved: Boolean? = null
    @Volatile private var stops = 0
    private lateinit var engine: ApplicationEngine
    private var port = 0

    @Before
    fun start() {
        // The app's own rule decides, as SimpleTvApp.savePageServer does.
        val routes = PageRoutes(
            save = { on -> ModeRules.pageSwitch(if (simple) TvMode.SIMPLE else TvMode.FULL, on, restoring).also { if (it == null) saved = on } },
            stopSoon = { stops++ },
        )
        engine = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
            install(ContentNegotiation) { json() }
            routing { with(routes) { install() } }
        }.start(wait = false)
        port = runBlocking { engine.resolvedConnectors().first().port }
    }

    @After
    fun stop() = engine.stop(100, 500)

    private fun put(body: String): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port/api/page").openConnection() as HttpURLConnection
        c.requestMethod = "PUT"; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream).bufferedReader().readText()
        return code to text
    }

    @Test
    fun `turning the page off in Full mode saves it and stops the server after answering`() {
        val (code, text) = put("""{"on":false}""")
        assertEquals(200, code)
        assertTrue(text, text.contains("\"pageServer\":false"))
        assertEquals(false, saved)
        // The stop comes after the answer has gone, so the client may read it first.
        val until = System.currentTimeMillis() + 2_000
        while (stops == 0 && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals(1, stops)
    }

    @Test
    fun `Simple mode refuses to turn the page off`() {
        simple = true
        val (code, text) = put("""{"on":false}""")
        assertEquals(409, code)
        assertTrue(text, text.contains("Simple mode"))
        assertEquals(null, saved)
        assertEquals(0, stops)
    }

    @Test
    fun `a waiting restore keeps the page as it is`() {
        restoring = true
        val (code, text) = put("""{"on":false}""")
        assertEquals(409, code)
        assertTrue(text, text.contains("restoring"))
        assertEquals(null, saved)
        assertEquals(0, stops)
    }

    @Test
    fun `turning it on never stops the server`() {
        assertEquals(200, put("""{"on":true}""").first)
        assertEquals(true, saved)
        assertEquals(0, stops)
    }
}
