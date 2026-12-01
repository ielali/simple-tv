package com.ielali.simpletv.config

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.PathSegmentConstantRouteSelector
import io.ktor.server.routing.PathSegmentParameterRouteSelector
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingApplicationCall

/**
 * The page's sign-in gate (ADR-015): /api answers are never cached, and once a PIN is set every /api
 * route except GET /api/auth and POST /api/auth/login needs a session token (`Authorization: Bearer …`).
 *
 * Installed on the routing tree, not in front of it: it judges the route the router matched. Ktor
 * decodes each segment and skips empty ones before matching, so `/%61pi/erase` and `//api/erase` are
 * the erase route here too. The raw path is checked as well, so nothing that looks like /api slips
 * past either way.
 */
fun Route.pinGate(auth: PinAuth, pinSet: () -> Boolean) {
    intercept(ApplicationCallPipeline.Plugins) {
        val routed = (call as? RoutingApplicationCall)?.route?.let(PinGate::pathOf)
        val raw = call.request.path()
        if (routed?.startsWith("/api/") != true && !raw.startsWith("/api/")) return@intercept
        // The page and its data must never be cached by the browser or a proxy.
        call.response.header(HttpHeaders.CacheControl, "no-store")
        if (pinSet() && !PinGate.isOpen(call.request.httpMethod, routed ?: raw) &&
            !auth.isValid(PinGate.tokenOf(call.request.headers[HttpHeaders.Authorization]))
        ) {
            call.respond(HttpStatusCode.Unauthorized, ConfigServer.ErrorBody("Enter the PIN shown on the TV.", "signin"))
            finish()
        }
    }
}

object PinGate {
    fun tokenOf(header: String?): String? =
        header?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim()

    /** Only these answer without a session; matched on the route, so only their exact route and method. */
    fun isOpen(method: HttpMethod, path: String) =
        (method == HttpMethod.Get && path == "/api/auth") || (method == HttpMethod.Post && path == "/api/auth/login")

    /** The path a route was declared with, such as `/api/channels/{id}`. */
    fun pathOf(route: Route): String {
        val parts = ArrayList<String>()
        var r: Route? = route
        while (r != null) {
            when (val s = r.selector) {
                is PathSegmentConstantRouteSelector -> parts += s.value
                is PathSegmentParameterRouteSelector -> parts += "{${s.name}}"
                else -> Unit
            }
            r = r.parent
        }
        return "/" + parts.asReversed().joinToString("/")
    }
}
