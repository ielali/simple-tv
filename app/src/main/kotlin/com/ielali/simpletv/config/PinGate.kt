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
 * From M7 the PIN is required (ADR-033): once first run is over ([setupDone]), a TV without one answers
 * every /api route but the few the page needs to set one with 403 `setpin`. During first run the page
 * stays open without a PIN, as it always was, since first run sets the PIN last. So does a TV whose
 * restore waits ([restorePending]): the restore gate refuses every write but cancelling, and the page's
 * Backup card is how the household sees and cancels a restore that could not finish (ADR-037).
 *
 * Installed on the routing tree, not in front of it: it judges the route the router matched, whose
 * segments Ktor has already decoded, so `/%61pi/backup/export` is the export route here too. The raw
 * path is checked as well, so nothing that looks like /api slips past either way.
 */
fun Route.pinGate(auth: PinAuth, pinSet: () -> Boolean, setupDone: () -> Boolean, restorePending: () -> Boolean) {
    intercept(ApplicationCallPipeline.Plugins) {
        val routed = (call as? RoutingApplicationCall)?.route?.let(PinGate::pathOf)
        val raw = call.request.path()
        if (routed?.startsWith("/api/") != true && !raw.startsWith("/api/")) return@intercept
        // The page and its data must never be cached by the browser or a proxy.
        call.response.header(HttpHeaders.CacheControl, "no-store")
        val path = routed ?: raw
        if (!pinSet()) {
            if (setupDone() && !restorePending() && !PinGate.isOpen(call.request.httpMethod, path) && !PinGate.setsPin(call.request.httpMethod, path)) {
                call.respond(HttpStatusCode.Forbidden, ConfigServer.ErrorBody(SET_PIN_FIRST, "setpin"))
                finish()
            }
            return@intercept
        }
        if (!PinGate.isOpen(call.request.httpMethod, path) &&
            !auth.isValid(PinGate.tokenOf(call.request.headers[HttpHeaders.Authorization]))
        ) {
            call.respond(HttpStatusCode.Unauthorized, ConfigServer.ErrorBody("Sign in with the PIN first.", "signin"))
            finish()
        }
    }
}

/**
 * While an imported backup waits to be put in place (ADR-037), every /api route that writes answers 409:
 * the restart would replace what it wrote, and nothing written may be lost silently. Reads still work,
 * and so do signing in and out.
 */
fun Route.restoreGate(restorePending: () -> Boolean) {
    intercept(ApplicationCallPipeline.Plugins) {
        if (call.request.httpMethod == HttpMethod.Get || !restorePending()) return@intercept
        val routed = (call as? RoutingApplicationCall)?.route?.let(PinGate::pathOf) ?: call.request.path()
        if (!routed.startsWith("/api/") && !call.request.path().startsWith("/api/")) return@intercept
        // Signing in and out change nothing kept; cancelling is how the household lifts this.
        if (routed == "/api/auth/login" || routed == "/api/auth/logout" || routed == "/api/auth/forgot" ||
            routed == "/api/backup/cancel"
        ) return@intercept
        call.respond(HttpStatusCode.Conflict, ConfigServer.ErrorBody(RESTORE_WAITING, "restoring"))
        finish()
    }
}

/** What the page is told on a TV without a PIN, once first run is over (M7). */
const val SET_PIN_FIRST = "Choose a PIN for this TV first."

/** What the page says of any change while a restore waits for Telly to restart. */
const val RESTORE_WAITING = "A restore is waiting for Telly to restart on the TV."

object PinGate {
    fun tokenOf(header: String?): String? =
        header?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim()

    /**
     * Only these answer without a session; matched on the route, so only their exact route and method.
     * A restore's result says only "pending", "ok" or "failed" for an id only its page knows, and the
     * page must read it after the restart that ended its session.
     */
    fun isOpen(method: HttpMethod, path: String) =
        (method == HttpMethod.Get && path == "/api/auth") || (method == HttpMethod.Post && path == "/api/auth/login") ||
            // "Forgot PIN?" only makes the TV show a code to whoever is in the room (ADR-033).
            (method == HttpMethod.Post && path == "/api/auth/forgot") ||
            (method == HttpMethod.Get && path == "/api/backup/result") ||
            // Typing on the TV (M7): the form's own token, from the QR code on the TV, is the key.
            ((method == HttpMethod.Get || method == HttpMethod.Post) && path == TvFormRoutes.PATH)

    /**
     * With no PIN after first run, besides [isOpen]: the page's status (the address and what the TV
     * holds, to draw Set a PIN) and setting the PIN.
     */
    fun setsPin(method: HttpMethod, path: String) =
        (method == HttpMethod.Get && path == "/api/status") || (method == HttpMethod.Put && path == "/api/auth/pin")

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
