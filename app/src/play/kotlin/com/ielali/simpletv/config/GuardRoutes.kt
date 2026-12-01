package com.ielali.simpletv.config

import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.Serializable

/**
 * The play build has no home guard (ADR-033, S7): GET /api/guard says so and nothing more, and the
 * guard's other routes (pause, resume, YouTube's account screen) do not exist here.
 */
object GuardRoutes {

    @Serializable
    data class NoGuardStatus(val available: Boolean = false)

    fun Route.install(@Suppress("UNUSED_PARAMETER") ctx: GuardRouteContext) {
        get("/api/guard") { call.respond(NoGuardStatus()) }
    }
}
