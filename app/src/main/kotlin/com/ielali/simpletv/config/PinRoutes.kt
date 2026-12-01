package com.ielali.simpletv.config

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Setting, changing or removing the page's PIN (ADR-015). Setting the first PIN needs no sign-in (there
 * was nothing to sign in with); changing or removing one does. Either way everyone else is signed out.
 *
 * Signing in is here too, for the same lock. Runs under [authLock], the lock export and an import's commit take too, and checks the sign-in again
 * inside it: a PIN saved a moment ago (by another phone) is never overwritten by a request the gate let
 * in before it existed, and an export or import that passed the gate then cannot slip past it.
 */
class PinRoutes(
    private val auth: PinAuth,
    private val pin: () -> String?,
    private val setPin: suspend (String?) -> Unit,
    private val authLock: Mutex,
    /** True while an imported backup waits to be put in place: the PIN it carries would replace any saved now. */
    private val restorePending: () -> Boolean,
    /** For tests: runs inside the lock before the PIN is saved, to order a race on purpose. */
    private val whileLocked: suspend () -> Unit = {},
    /** For tests: runs just before signing in waits for the lock. */
    private val beforeAuthLock: suspend () -> Unit = {},
) {
    fun Route.install() {
        // The PIN is read and the session issued under the lock: a sign-in with a PIN being changed
        // is judged against the new one, and no session outlives the change.
        post("/api/auth/login") {
            val entered = call.receive<ConfigServer.LoginRequest>().pin.trim()
            beforeAuthLock()
            when (val r = authLock.withLock { auth.login(entered, pin()) }) {
                is PinAuth.LoginResult.Ok -> call.respond(ConfigServer.LoginResponse(r.token))
                is PinAuth.LoginResult.NoPin -> call.respond(ConfigServer.LoginResponse(""))
                is PinAuth.LoginResult.Wrong -> call.respond(
                    HttpStatusCode.Unauthorized,
                    ConfigServer.LoginProblem(
                        "That PIN didn't match. You have ${r.triesLeft} ${if (r.triesLeft == 1) "try" else "tries"} left.",
                        "wrong", triesLeft = r.triesLeft,
                    ),
                )
                is PinAuth.LoginResult.Locked -> call.respond(
                    HttpStatusCode.TooManyRequests,
                    ConfigServer.LoginProblem(
                        "Too many tries. You can try again in ${(r.retryAfterSeconds + 59) / 60} minutes.",
                        "locked", retryAfterSeconds = r.retryAfterSeconds,
                    ),
                )
            }
        }

        put("/api/auth/pin") {
            val requested = call.receive<ConfigServer.PinRequest>().pin.trim()
            if (requested.isNotEmpty() && !PinAuth.isValidPin(requested)) {
                call.respond(HttpStatusCode.BadRequest, ConfigServer.ErrorBody("Use 4 to 6 digits."))
                return@put
            }
            val session = PinGate.tokenOf(call.request.headers[HttpHeaders.Authorization])
            // Null when refused; otherwise the answer, with a new session when a PIN was set.
            val saved: ConfigServer.PinResponse? = authLock.withLock {
                whileLocked()
                // "Replace" staged a restore since the gate let this in: its PIN would win at the restart.
                if (restorePending()) return@put call.respond(HttpStatusCode.Conflict, ConfigServer.ErrorBody(RESTORE_WAITING, "restoring"))
                if (!pin().isNullOrEmpty() && !auth.isValid(session)) return@withLock null
                setPin(requested.ifEmpty { null })
                auth.reset()
                ConfigServer.PinResponse(pinSet = requested.isNotEmpty(), token = if (requested.isNotEmpty()) auth.issue() else null)
            }
            if (saved == null) {
                call.respond(HttpStatusCode.Unauthorized, ConfigServer.ErrorBody("Enter the PIN shown on the TV.", "signin"))
                return@put
            }
            call.respond(saved)
        }
    }
}
