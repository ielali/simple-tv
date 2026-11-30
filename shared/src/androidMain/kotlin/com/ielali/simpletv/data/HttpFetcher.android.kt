package com.ielali.simpletv.data

import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

internal actual fun platformTransport(connectTimeoutMs: Int, readTimeoutMs: Int): HttpTransport =
    UrlConnectionTransport(connectTimeoutMs, readTimeoutMs)

/** The TV's HTTP stack since before M1b, unchanged: HttpURLConnection. */
class UrlConnectionTransport(
    private val connectTimeoutMs: Int,
    private val readTimeoutMs: Int,
) : HttpTransport {
    override fun post(url: String, form: Map<String, String>, headers: Map<String, String>): HttpResult {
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

    /** Throws [IOException] only when the server cannot be reached at all. */
    override fun get(url: String, headers: Map<String, String>): HttpResult {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = true
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            return HttpResult(code, body)
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * A Ktor client on Android's engine, for testing [KtorTransport] here (and for a later, opt-in
 * switch of the TV).
 */
fun androidKtorClient(connectTimeoutMs: Int, readTimeoutMs: Int): HttpClient = HttpClient(Android) {
    engine {
        connectTimeout = connectTimeoutMs
        socketTimeout = readTimeoutMs
        // Ktor turns caching off, which adds Cache-Control and Pragma headers HttpURLConnection never sent.
        requestConfig = { useCaches = defaultUseCaches }
    }
}

/** What HttpURLConnection sends by itself: "Dalvik/…" on the TV, "Java/…" on a desktop JVM. */
fun androidDefaultUserAgent(): String = System.getProperty("http.agent") ?: ("Java/" + System.getProperty("java.version"))

/** HttpURLConnection's own exceptions are already what FetchErrors reads. */
internal actual fun platformNetworkError(e: Throwable): Throwable = e

internal actual fun <T> blockingIo(block: suspend () -> T): T = try {
    kotlinx.coroutines.runBlocking { block() }
} catch (e: InterruptedException) {
    Thread.currentThread().interrupt()
    throw java.io.InterruptedIOException(e.message)
}
