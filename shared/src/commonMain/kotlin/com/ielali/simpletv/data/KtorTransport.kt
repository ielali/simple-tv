package com.ielali.simpletv.data

import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.readBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.OutgoingContent
import io.ktor.http.encodedPath
import io.ktor.http.takeFrom
import io.ktor.util.AttributeKey
import kotlinx.coroutines.CancellationException
import okio.IOException

/**
 * HTTP on a Ktor client (ADR-035): Apple's transport, and the one Android's tests run against
 * HttpURLConnection. It follows the rules Android's HttpURLConnection follows, because those are
 * also the safe ones:
 * - only the caller's headers and [userAgent] (when the caller gives none), none of Ktor's own;
 * - the address sent as written, query order included (signed links cover the raw query);
 * - redirects within one protocol, at most 20 (a 21st follow-up is an error); a POST follows
 *   300 to 303 as a GET without its body and stops at 307 and 308; the Authorization header is
 *   dropped when a redirect leaves the host, port or protocol, and the new address keeps only its
 *   own query;
 * - bodies read as UTF-8, and only for a 2xx or a code from 400 up;
 * - every failure to reach the server is an [IOException]: [TimedOutException] for timeouts.
 *
 * The client must run on threads of its own: [get] and [post] block their caller.
 */
class KtorTransport(client: HttpClient, private val userAgent: String?) : HttpTransport {

    private val client = client.config {
        followRedirects = false
        expectSuccess = false
        install(OnlyCallerHeaders)
    }

    override fun get(url: String, headers: Map<String, String>): HttpResult = blockingIo {
        follow(Req(HttpMethod.Get, url, headers, null))
    }

    override fun post(url: String, form: Map<String, String>, headers: Map<String, String>): HttpResult = blockingIo {
        val body = form.entries.joinToString("&") { Portable.formEncode(it.key) + "=" + Portable.formEncode(it.value) }
        follow(Req(HttpMethod.Post, url, headers, body.encodeToByteArray()))
    }

    private class Req(val method: HttpMethod, val url: String, val headers: Map<String, String>, val body: ByteArray?)
    private class Res(val code: Int, val location: String?, val body: String)

    private suspend fun follow(first: Req): HttpResult {
        var req = first
        var followUps = 0
        while (true) {
            val res = send(req)
            val next = followUp(req, res) ?: return HttpResult(res.code, res.body)
            followUps++
            if (followUps > MAX_FOLLOW_UPS) throw IOException("Too many follow-up requests: $followUps")
            req = next
        }
    }

    /** The request HttpURLConnection would send next, or null to stop here. */
    private fun followUp(req: Req, res: Res): Req? {
        if (res.code !in REDIRECTS) return null
        val location = res.location ?: return null
        val target = resolve(req.url, location) ?: return null
        val from = UriParts.parse(req.url) ?: return null
        val to = UriParts.parse(target) ?: return null
        if (!from.scheme.equals(to.scheme, ignoreCase = true)) return null
        val asGet = req.method == HttpMethod.Post
        if (asGet && res.code in 307..308) return null
        val sameServer = from.host != null && to.host != null && from.host.equals(to.host, ignoreCase = true) &&
            effectivePort(from) == effectivePort(to)
        val headers = req.headers.filterKeys { k ->
            (sameServer || (!k.equals(HttpHeaders.Authorization, ignoreCase = true) && !k.equals(HttpHeaders.Cookie, ignoreCase = true))) &&
                (!asGet || !k.startsWith("Content-", ignoreCase = true))
        }
        return Req(if (asGet) HttpMethod.Get else req.method, target, headers, if (asGet) null else req.body)
    }

    private suspend fun send(req: Req): Res = try {
        val parts = UriParts.parse(req.url)
        if (parts?.host == null || (parts.scheme?.lowercase() != "http" && parts.scheme?.lowercase() != "https")) {
            throw IOException("Not an http or https address")
        }
        val (base, rawQuery) = splitQuery(onTheWire(req.url))
        val callerType = req.headers.entries.firstOrNull { it.key.equals(HttpHeaders.ContentType, ignoreCase = true) }?.value
        client.prepareRequest {
            method = req.method
            url.takeFrom(base)
            // Sent as written: Ktor's own query handling groups repeated keys.
            if (rawQuery != null) url.encodedPath = url.encodedPath + "?" + rawQuery
            attributes.put(CallerHeaders, req.headers.keys.map { it.lowercase() }.toSet())
            if (userAgent != null && req.headers.keys.none { it.equals(HttpHeaders.UserAgent, ignoreCase = true) }) {
                header(HttpHeaders.UserAgent, userAgent)
            }
            req.headers.forEach { (k, v) ->
                if (!k.equals(HttpHeaders.ContentType, ignoreCase = true) && !k.equals(HttpHeaders.ContentLength, ignoreCase = true)) header(k, v)
            }
            setBody(
                if (req.body != null) ByteArrayContent(req.body, ContentType.parse(callerType ?: "application/x-www-form-urlencoded"))
                else NoBody(callerType?.let(ContentType::parse)),
            )
        }.execute { r ->
            val code = r.status.value
            Res(code, r.headers[HttpHeaders.Location], if (code in 200..299 || code >= 400) r.readBytes().decodeToString() else "")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw asNetworkError(e)
    }

    private fun asNetworkError(e: Throwable): IOException {
        val mapped = platformNetworkError(e)
        return when {
            mapped is IOException && isTimeout(mapped) -> mapped
            "Timeout" in (e::class.simpleName ?: "") -> TimedOutException(e.message)
            mapped is IOException -> mapped
            else -> IOException(e.message ?: e::class.simpleName, e)
        }
    }

    /**
     * A GET's body: none, and no length either (Ktor's EmptyContent would send "Content-Length: 0");
     * a caller's Content-Type still goes out, as HttpURLConnection sent it.
     */
    private class NoBody(override val contentType: ContentType?) : OutgoingContent.NoContent() {
        override val contentLength: Long? = null
    }

    companion object {
        private const val MAX_FOLLOW_UPS = 20
        private val REDIRECTS = setOf(300, 301, 302, 303, 307, 308)
        private val CallerHeaders = AttributeKey<Set<String>>("CallerHeaders")

        /** Drops the Accept and Accept-Charset Ktor adds by itself; a caller's own stay. */
        private val OnlyCallerHeaders = createClientPlugin("OnlyCallerHeaders") {
            on(Send) { request: HttpRequestBuilder ->
                val own = request.attributes.getOrNull(CallerHeaders).orEmpty()
                if ("accept" !in own) request.headers.remove(HttpHeaders.Accept)
                if ("accept-charset" !in own) request.headers.remove(HttpHeaders.AcceptCharset)
                proceed(request)
            }
        }

        private const val WIRE_SAFE = "-._~!$&'()*+,;=:@/?%#"

        /**
         * Percent-encodes what may not appear in an address as sent (non-ASCII, brackets, spaces),
         * so every engine sends it as written: Darwin rebuilds any other address and moves the query.
         */
        internal fun onTheWire(url: String): String = buildString {
            for (b in url.encodeToByteArray()) {
                val c = b.toInt() and 0xFF
                if (c < 0x80 && (c.toChar().isLetterOrDigit() || c.toChar() in WIRE_SAFE)) append(c.toChar())
                else { append('%'); append("0123456789ABCDEF"[c shr 4]); append("0123456789ABCDEF"[c and 0xF]) }
            }
        }

        private fun splitQuery(url: String): Pair<String, String?> {
            val noFragment = url.substringBefore('#')
            val q = noFragment.indexOf('?')
            return if (q < 0) noFragment to null else noFragment.substring(0, q) to noFragment.substring(q + 1)
        }

        private fun effectivePort(u: UriParts): Int =
            if (u.port != -1) u.port else if (u.scheme.equals("https", ignoreCase = true)) 443 else 80

        /** [location] against [base], as RFC 3986 reads a reference; the result has no fragment. */
        internal fun resolve(base: String, location: String): String? {
            val loc = location.trim().substringBefore('#')
            val absolute = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*:)?//[^/?#]*").find(loc)
            if (absolute != null && (absolute.groups[1] != null || loc.startsWith("//"))) {
                val origin = absolute.value
                val withScheme = if (absolute.groups[1] != null) origin else (UriParts.parse(base)?.scheme ?: return null) + ":" + origin
                return withScheme + removeDots(loc.removePrefix(origin))
            }
            if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(loc)) return loc // opaque, such as mailto:
            val (baseNoQuery, _) = splitQuery(base)
            val origin = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://[^/?#]*").find(baseNoQuery)?.value ?: return null
            return when {
                loc.startsWith("/") -> origin + removeDots(loc)
                loc.startsWith("?") -> baseNoQuery + loc
                loc.isEmpty() -> base.substringBefore('#')
                else -> {
                    val path = baseNoQuery.removePrefix(origin).ifEmpty { "/" }
                    origin + removeDots(path.substringBeforeLast('/') + "/" + loc)
                }
            }
        }

        /** RFC 3986's remove_dot_segments on the path, leaving any query alone. */
        private fun removeDots(pathAndQuery: String): String {
            val path = pathAndQuery.substringBefore('?')
            val query = if ('?' in pathAndQuery) "?" + pathAndQuery.substringAfter('?') else ""
            val out = ArrayDeque<String>()
            val parts = path.split('/')
            for ((i, p) in parts.withIndex()) {
                when (p) {
                    "." -> if (i == parts.lastIndex) out.addLast("")
                    ".." -> { if (out.size > 1) out.removeLast(); if (i == parts.lastIndex) out.addLast("") }
                    else -> out.addLast(p)
                }
            }
            if (path.isEmpty()) return "/$query".takeIf { query.isNotEmpty() } ?: ""
            return out.joinToString("/").let { if (it.startsWith("/")) it else "/$it" } + query
        }
    }
}

/** The platform's own exceptions, as the IOExceptions TextFetcher promises. */
internal expect fun platformNetworkError(e: Throwable): Throwable

/** Runs [block] to completion on the calling thread; TextFetcher stays a blocking interface. */
internal expect fun <T> blockingIo(block: suspend () -> T): T
