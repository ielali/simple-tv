package com.ielali.simpletv.config

import com.ielali.simpletv.tv.FillResult
import com.ielali.simpletv.tv.TvForm
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable

/**
 * The phone's half of typing on the TV (M7, F1): the QR code beside a form on the TV opens the page
 * at `#/tv-form?t=<token>`, and the page reads and fills that form here. The token is the only key:
 * these routes need no PIN (PinGate.isOpen), since whoever can read the TV's screen can also type on
 * it with the remote. It travels in a header, never a URL the server logs, is used up by one fill, and
 * dies with the form. A secret field's value is never sent back, only whether it is set.
 */
class TvFormRoutes(private val form: () -> TvForm) {

    @Serializable data class Field(val name: String, val secret: Boolean, val value: String? = null, val set: Boolean)
    @Serializable data class FormView(val kind: String, val fields: List<Field>)
    @Serializable data class FillRequest(val token: String = "", val values: Map<String, String> = emptyMap())
    @Serializable data class Filled(val ok: Boolean = true)

    fun Route.install() {
        get(PATH) {
            val token = call.request.headers[TOKEN_HEADER].orEmpty()
            val v = form().view(token) ?: return@get call.respond(HttpStatusCode.NotFound, ConfigServer.ErrorBody(CLOSED, "closed"))
            call.respond(FormView(v.kind.name.lowercase(), v.fields.map { Field(it.field.key, it.secret, it.value, it.set) }))
        }
        post(PATH) {
            val req = call.receive<FillRequest>()
            when (form().fill(req.token, req.values)) {
                FillResult.FILLED -> call.respond(Filled())
                FillResult.BUSY -> call.respond(HttpStatusCode.Conflict, ConfigServer.ErrorBody(BUSY, "busy"))
                FillResult.REFUSED -> call.respond(HttpStatusCode.NotFound, ConfigServer.ErrorBody(CLOSED, "closed"))
            }
        }
    }

    companion object {
        const val PATH = "/api/tv/form"
        const val TOKEN_HEADER = "X-Telly-Form"
        const val CLOSED = "This form is no longer open on the TV. Scan the code on the TV again."
        const val BUSY = "The TV is trying what was sent. Wait a moment, then try again."
    }
}
