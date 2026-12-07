package com.ielali.simpletv.config

import com.ielali.simpletv.data.PageRefusal
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

/**
 * This setup page on or off (M7, ADR-033). Off only in Full mode; the answer goes out before the
 * server stops, so the phone that turned it off hears that it worked. Refused while a restore waits,
 * checked again as the choice is saved: one staged after the gate let this request in still wins.
 */
class PageRoutes(
    /** Saves the choice; why not when it is refused (ModeRules.pageSwitch). */
    private val save: suspend (Boolean) -> PageRefusal?,
    /** Stops the server once the answer has gone. */
    private val stopSoon: () -> Unit,
) {
    @Serializable data class PageRequest(val on: Boolean = true)
    @Serializable data class PageResponse(val pageServer: Boolean)

    fun Route.install() {
        put("/api/page") {
            val on = call.receive<PageRequest>().on
            when (save(on)) {
                PageRefusal.SIMPLE -> return@put call.respond(HttpStatusCode.Conflict, ConfigServer.ErrorBody(SIMPLE_KEEPS_PAGE, "simple"))
                PageRefusal.RESTORING -> return@put call.respond(HttpStatusCode.Conflict, ConfigServer.ErrorBody(RESTORING, "restoring"))
                PageRefusal.FAILED -> return@put call.respond(HttpStatusCode.InternalServerError, ConfigServer.ErrorBody("The setup page could not be changed.", "failed"))
                null -> Unit
            }
            call.respond(PageResponse(on))
            if (!on) stopSoon()
        }
    }

    companion object {
        const val RESTORING = "A restore is waiting. The page stays on until it has finished or been cancelled."
        const val SIMPLE_KEEPS_PAGE = "The page can't be turned off in Simple mode. It is the only way to change channels and settings on a Simple mode TV."
    }
}
