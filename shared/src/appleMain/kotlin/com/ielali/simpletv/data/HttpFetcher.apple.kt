package com.ielali.simpletv.data

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.engine.darwin.DarwinHttpRequestException
import io.ktor.client.engine.darwin.KtorNSURLSessionDelegate
import kotlinx.coroutines.runBlocking
import okio.IOException
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration

internal actual fun platformTransport(connectTimeoutMs: Int, readTimeoutMs: Int): HttpTransport =
    KtorTransport(darwinClient(readTimeoutMs), USER_AGENT)

/** Sent when a caller gives none; NSURLSession's own would be replaced by Ktor's anyway. */
private const val USER_AGENT = "Telly"

/**
 * NSURLSession on a delegate queue of its own: the blocking callers must never wait on the queue
 * that delivers their answer. NSURLSession has no separate connect timeout; the read timeout
 * (time without data) covers both.
 */
private fun darwinClient(readTimeoutMs: Int): HttpClient {
    val delegate = KtorNSURLSessionDelegate()
    val config = NSURLSessionConfiguration.defaultSessionConfiguration().apply {
        timeoutIntervalForRequest = readTimeoutMs / 1000.0
    }
    val session = NSURLSession.sessionWithConfiguration(config, delegate, NSOperationQueue())
    return HttpClient(Darwin) { engine { usePreconfiguredSession(session, delegate) } }
}

/** NSURLSession's errors as the IOExceptions TextFetcher promises, by kind (NSURLError codes). */
internal actual fun platformNetworkError(e: Throwable): Throwable = when {
    e is IOException -> e
    e is DarwinHttpRequestException -> when (e.origin.code) {
        -1003L, -1006L -> HostNotFoundException(e.message)
        -1001L -> TimedOutException(e.message)
        else -> IOException(e.message, e)
    }
    else -> e
}

internal actual fun <T> blockingIo(block: suspend () -> T): T = runBlocking { block() }
