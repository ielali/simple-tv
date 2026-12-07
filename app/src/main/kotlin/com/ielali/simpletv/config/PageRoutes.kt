package com.ielali.simpletv.config

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

/**
 * This setup page on or off (M7, ADR-033). Off only in Full mode; the answer goes out before the
 * server stops, so the phone that turned it off hears that it worked. While a restore waits the
 * restore gate refuses this as any write.
 */
class PageRoutes(
    /** Saves the choice; false when it is refused (Simple mode). */
    private val save: suspend (Boolean) -> Boolean,
    /** Stops the server once the answer has gone. */
    private val stopSoon: () -> Unit,
) {
    @Serializable data class PageRequest(val on: Boolean = true)
    @Serializable data class PageResponse(val pageServer: Boolean)

    fun Route.install() {
        put("/api/page") {
            val on = call.receive<PageRequest>().on
            if (!save(on)) {
                call.respond(HttpStatusCode.Conflict, ConfigServer.ErrorBody(SIMPLE_KEEPS_PAGE, "simple"))
                return@put
            }
            call.respond(PageResponse(on))
            if (!on) stopSoon()
        }
    }

    companion object {
        const val SIMPLE_KEEPS_PAGE = "The page can't be turned off in Simple mode. It is the only way to change channels and settings on a Simple mode TV."
    }
}
