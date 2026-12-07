package com.ielali.simpletv.config

import com.ielali.simpletv.tv.FormField
import com.ielali.simpletv.tv.FormKind
import com.ielali.simpletv.tv.TvForm
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class TvFormRoutesTest {
    private var n = 0
    private val form = TvForm(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), newToken = { "tok${++n}-0123456789abcdef" }, submit = { _, _ -> null })
    private lateinit var engine: ApplicationEngine
    private var port = 0

    @Before
    fun start() {
        val routes = TvFormRoutes { form }
        engine = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
            install(ContentNegotiation) { json() }
            routing { with(routes) { install() } }
        }.start(wait = false)
        port = runBlocking { engine.resolvedConnectors().first().port }
    }

    @After
    fun stop() = engine.stop(100, 500)

    private fun call(method: String, token: String? = null, body: String? = null): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port${TvFormRoutes.PATH}").openConnection() as HttpURLConnection
        c.requestMethod = method
        token?.let { c.setRequestProperty(TvFormRoutes.TOKEN_HEADER, it) }
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream).bufferedReader().readText()
        return code to text
    }

    private fun token() = form.state.value!!.token

    @Test
    fun `the phone with the token reads the form without its password`() {
        form.open(FormKind.ADD_SUBSCRIPTION, mapOf(FormField.ADDRESS to "http://tv.example", FormField.PASSWORD to "hunter22"))
        val (code, text) = call("GET", token())
        assertEquals(200, code)
        assertTrue(text, text.contains("\"kind\":\"add_subscription\""))
        assertTrue(text, text.contains("http://tv.example"))
        assertFalse(text, text.contains("hunter22"))
        assertTrue(text, text.contains("\"secret\":true,\"value\":null,\"set\":true"))
    }

    @Test
    fun `no token or a wrong one reads nothing`() {
        form.open(FormKind.ADD_SUBSCRIPTION)
        assertEquals(404, call("GET").first)
        assertEquals(404, call("GET", "tok9-0123456789abcdef").first)
    }

    @Test
    fun `the phone fills the form once`() {
        form.open(FormKind.ADD_SUBSCRIPTION)
        val t = token()
        val body = """{"token":"$t","values":{"address":"http://tv.example","username":"u","password":"p"}}"""
        assertEquals(200, call("POST", body = body).first)
        assertEquals("p", form.state.value!!.values[FormField.PASSWORD])
        assertTrue(form.state.value!!.fromPhone)
        assertEquals(404, call("POST", body = body).first)
    }

    @Test
    fun `a closed form takes nothing`() {
        form.open(FormKind.ADD_SUBSCRIPTION)
        val t = token()
        form.close()
        assertEquals(404, call("POST", body = """{"token":"$t","values":{"address":"x"}}""").first)
        assertEquals(404, call("GET", t).first)
    }
}
