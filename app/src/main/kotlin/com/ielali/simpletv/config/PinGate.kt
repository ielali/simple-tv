package com.ielali.simpletv.config

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respond

/**
 * The page's sign-in gate (ADR-015): every /api answer is never cached, and once a PIN is set every
 * /api route except GET /api/auth and POST /api/auth/login needs a session token
 * (`Authorization: Bearer …`). Its own file so route tests run behind the same gate as the TV.
 */
fun Application.pinGate(auth: PinAuth, pinSet: () -> Boolean) {
    intercept(ApplicationCallPipeline.Plugins) {
        val path = call.request.path()
        if (path.startsWith("/api/")) {
            // The page and its data must never be cached by the browser or a proxy.
            call.response.header(HttpHeaders.CacheControl, "no-store")
            if (pinSet() && !PinGate.isOpen(call.request.httpMethod, path) &&
                !auth.isValid(PinGate.tokenOf(call.request.headers[HttpHeaders.Authorization]))
            ) {
                call.respond(HttpStatusCode.Unauthorized, ConfigServer.ErrorBody("Enter the PIN shown on the TV.", "signin"))
                finish()
            }
        }
    }
}

object PinGate {
    fun tokenOf(header: String?): String? =
        header?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim()

    fun isOpen(method: HttpMethod, path: String) =
        (method == HttpMethod.Get && path == "/api/auth") || (method == HttpMethod.Post && path == "/api/auth/login")
}
