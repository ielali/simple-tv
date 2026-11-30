package com.ielali.simpletv.data

import okio.IOException

/** One HTTP GET's outcome. Non-2xx responses are results, not exceptions, so callers can explain them. */
data class HttpResult(val code: Int, val body: String) {
    val ok: Boolean get() = code in 200..299
}

/** Fetches text over HTTP, suspending the caller. An interface so provider loading can be tested against fakes or a local server. */
fun interface TextFetcher {
    /** Throws [IOException] only when the server cannot be reached at all. */
    suspend fun get(url: String, headers: Map<String, String>): HttpResult
}

/** Sends a form POST (OAuth sign-in). Credentials go in the body, never in the address. */
fun interface FormPoster {
    suspend fun post(url: String, form: Map<String, String>, headers: Map<String, String>): HttpResult
}

/** Both halves of an HTTP stack. */
interface HttpTransport : TextFetcher, FormPoster

/**
 * HTTP for the shared core (ADR-035). On Android it is HttpURLConnection, exactly as the TV has
 * always fetched, so its requests cannot change; on Apple it is [KtorTransport] on the Darwin
 * engine. Android's tests run KtorTransport against the HttpURLConnection one on every build.
 */
class HttpFetcher(
    connectTimeoutMs: Int = 10_000,
    readTimeoutMs: Int = 45_000,
) : HttpTransport {
    private val transport = platformTransport(connectTimeoutMs, readTimeoutMs)
    override suspend fun get(url: String, headers: Map<String, String>): HttpResult = transport.get(url, headers)
    override suspend fun post(url: String, form: Map<String, String>, headers: Map<String, String>): HttpResult =
        transport.post(url, form, headers)
}

internal expect fun platformTransport(connectTimeoutMs: Int, readTimeoutMs: Int): HttpTransport
