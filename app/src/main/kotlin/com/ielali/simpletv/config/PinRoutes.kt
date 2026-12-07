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
 * Setting or changing the page's PIN (ADR-015). Setting the first PIN needs no sign-in (there was
 * nothing to sign in with); changing one does. Either way everyone else is signed out. From M7 the PIN
 * can be changed but not removed (ADR-033).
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
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun Route.install() {
        // The PIN is read and the session issued under the lock: a sign-in with a PIN being changed
        // is judged against the new one, and no session outlives the change.
        post("/api/auth/login") {
            val req = call.receive<ConfigServer.LoginRequest>()
            // The TV's one-time code signs in once, and the page then asks for a new PIN.
            val code = req.code.trim()
            beforeAuthLock()
            val result = authLock.withLock { if (code.isNotEmpty()) auth.loginWithCode(code, pin()) else auth.login(req.pin.trim(), pin()) }
            when (val r = result) {
                is PinAuth.LoginResult.Ok -> call.respond(ConfigServer.LoginResponse(r.token, changePin = code.isNotEmpty()))
                is PinAuth.LoginResult.NoPin -> call.respond(ConfigServer.LoginResponse(""))
                is PinAuth.LoginResult.Wrong -> call.respond(
                    HttpStatusCode.Unauthorized,
                    ConfigServer.LoginProblem(
                        (if (code.isNotEmpty()) "That code didn't match, or it ran out. " else "That PIN didn't match. ") + "You have ${r.triesLeft} ${if (r.triesLeft == 1) "try" else "tries"} left.",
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

        // "Forgot PIN?" (ADR-033): the TV shows a 6-digit code for 2 minutes. Open without a session;
        // one code at a time, so asking again cannot keep changing what is on the TV.
        post("/api/auth/forgot") {
            val now = clock()
            val answer = when (val r = authLock.withLock { auth.requestCode(!pin().isNullOrEmpty()) }) {
                is PinAuth.CodeRequest.Shown -> ConfigServer.ForgotResponse("shown", expiresInSeconds = (r.expiresAt - now + 999) / 1000)
                is PinAuth.CodeRequest.AlreadyShowing -> ConfigServer.ForgotResponse("showing", expiresInSeconds = (r.expiresAt - now + 999) / 1000)
                is PinAuth.CodeRequest.Locked -> ConfigServer.ForgotResponse("locked", retryAfterSeconds = r.retryAfterSeconds)
                PinAuth.CodeRequest.NoPin -> ConfigServer.ForgotResponse("nopin")
            }
            call.respond(answer)
        }

        put("/api/auth/pin") {
            val requested = call.receive<ConfigServer.PinRequest>().pin.trim()
            if (!PinAuth.isValidPin(requested)) {
                val why = if (requested.isEmpty() && !pin().isNullOrEmpty()) "The PIN can be changed but not removed." else "Use 4 to 6 digits."
                call.respond(HttpStatusCode.BadRequest, ConfigServer.ErrorBody(why))
                return@put
            }
            val session = PinGate.tokenOf(call.request.headers[HttpHeaders.Authorization])
            // Null when refused; otherwise the answer, with a new session when a PIN was set.
            val saved: ConfigServer.PinResponse? = authLock.withLock {
                whileLocked()
                // "Replace" staged a restore since the gate let this in: its PIN would win at the restart.
                if (restorePending()) return@put call.respond(HttpStatusCode.Conflict, ConfigServer.ErrorBody(RESTORE_WAITING, "restoring"))
                if (!pin().isNullOrEmpty() && !auth.isValid(session)) return@withLock null
                setPin(requested)
                auth.reset()
                ConfigServer.PinResponse(pinSet = true, token = auth.issue())
            }
            if (saved == null) {
                call.respond(HttpStatusCode.Unauthorized, ConfigServer.ErrorBody("Sign in with the PIN first.", "signin"))
                return@put
            }
            call.respond(saved)
        }
    }
}
