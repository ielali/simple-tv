package com.ielali.simpletv.config

import com.ielali.simpletv.config.ConfigServer.ErrorBody
import com.ielali.simpletv.data.AppSettings
import com.ielali.simpletv.guard.HomeGuard
import com.ielali.simpletv.guard.unwrapped
import com.ielali.simpletv.guard.PickerStatus
import com.ielali.simpletv.guard.RememberResult
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable

/**
 * The home guard's routes (sideload build, ADR-033 S7): its state, pausing it, and teaching it
 * YouTube's account screen. The play build's GuardRoutes, under the same name, has only
 * GET /api/guard saying it is not available.
 */
object GuardRoutes {

    @Serializable
    data class KeyName(val code: Int, val name: String)

    @Serializable
    data class GuardStatus(
        val guardEnabled: Boolean,
        val serviceEnabled: Boolean,
        val canSelfManage: Boolean,
        val pausedUntil: Long,
        val now: Long,
        val blockedKeys: List<KeyName>,
        /** Last automatic choice on YouTube's account screen; 0 if it never happened. */
        val youtubePickerAt: Long = 0L,
        val youtubePickerAction: String = "",
        /** When the account screen's look was remembered; 0 if never. */
        val youtubePickerLearnedAt: Long = 0L,
        /** Recognising it needs screenshots (Android 11) and pressing OK (Android 13). */
        val youtubePickerSupported: Boolean = false,
        /** The play build says false (and nothing else): the page then leaves the guard card out. */
        val available: Boolean = true,
    )

    @Serializable
    data class PauseRequest(val minutes: Int = 15)

    /** Pure, so the answer's shape is unit tested. */
    fun status(
        s: AppSettings, now: Long, serviceEnabled: Boolean, canSelfManage: Boolean, picker: PickerStatus,
        keyName: (Int) -> String,
    ) = GuardStatus(
        guardEnabled = s.guardEnabled,
        serviceEnabled = serviceEnabled,
        canSelfManage = canSelfManage,
        pausedUntil = s.guardPausedUntil,
        now = now,
        blockedKeys = s.guardBlockedKeys.map { KeyName(it, keyName(it)) },
        youtubePickerAt = picker.lastActionAt,
        youtubePickerAction = picker.lastAction,
        youtubePickerLearnedAt = picker.learnedAt,
        youtubePickerSupported = picker.supported,
    )

    fun Route.install(ctx: GuardRouteContext) {
        // GuardFactory builds a HomeGuard in this build; nothing else reaches here.
        val guard = ctx.guard.unwrapped() as HomeGuard
        val settingsRepo = object {
            fun current() = ctx.settings()
            suspend fun replace(s: AppSettings) = ctx.saveSettings(s)
        }
        fun guardStatus() = status(
            settingsRepo.current(), ctx.clock(), guard.isServiceEnabled(), guard.canSelfManage(), guard.picker(),
        ) { android.view.KeyEvent.keyCodeToString(it) }

        get("/api/guard") { call.respond(guardStatus()) }
        post("/api/guard/pause") {
            val minutes = call.receive<PauseRequest>().minutes.coerceIn(1, 240)
            val until = ctx.clock() + minutes * 60_000L
            settingsRepo.replace(settingsRepo.current().copy(guardPausedUntil = until))
            call.respond(guardStatus())
        }
        post("/api/guard/resume") {
            settingsRepo.replace(settingsRepo.current().copy(guardPausedUntil = 0L))
            call.respond(guardStatus())
        }
        get("/api/debug/youtube-screen") { call.respond(guard.youtubeScreen()) }
        post("/api/guard/youtube-picker/remember") {
            when (guard.rememberPicker()) {
                RememberResult.SAVED -> call.respond(guardStatus())
                RememberResult.NEEDS_ANDROID_13 ->
                    call.respond(HttpStatusCode.Conflict, ErrorBody("This needs Android 13 or newer on the TV."))
                RememberResult.NOT_RUNNING ->
                    call.respond(HttpStatusCode.Conflict, ErrorBody("The home guard is not running on the TV. Turn it on first."))
                RememberResult.NO_CAPTURE ->
                    call.respond(HttpStatusCode.BadGateway, ErrorBody("The TV did not allow a screen capture. Try again in a moment."))
                RememberResult.BLANK -> call.respond(
                    HttpStatusCode.Conflict,
                    ErrorBody("The TV screen looks blank. Press this while YouTube's account screen is showing."),
                )
            }
        }
        delete("/api/guard/youtube-picker") {
            guard.forgetPicker()
            call.respond(guardStatus())
        }
    }
}
