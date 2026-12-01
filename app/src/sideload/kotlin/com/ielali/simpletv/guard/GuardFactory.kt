package com.ielali.simpletv.guard

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** The sideload build carries the home guard (ADR-033, S7). */
object GuardFactory {
    fun create(context: Context): Guard = HomeGuard(context.applicationContext)
}

/** The accessibility-service guard: [HomeGuardService], switched on through [GuardSetup]. */
class HomeGuard(private val context: Context) : Guard {

    /** The remembered look of YouTube's account screen; the service compares the screen with it. */
    val pickerReference = PickerReferenceStore(context)

    override val available = true
    fun isServiceEnabled() = GuardSetup.isServiceEnabled(context)
    fun canSelfManage() = GuardSetup.canSelfManage(context)
    override fun apply(enabled: Boolean) = GuardSetup.apply(context, enabled)
    override fun ensureEnabledIfWanted(wanted: Boolean) = GuardSetup.ensureEnabledIfWanted(context, wanted)

    /** YouTube's "Who's watching?" screen: what the guard knows of it. */
    fun picker() = PickerStatus(
        lastActionAt = YouTubeScreenLog.snapshot.lastActionAt,
        lastAction = YouTubeScreenLog.snapshot.lastAction,
        learnedAt = pickerReference.current().savedAt,
        supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
    )

    /** Remembers the screen on the TV now as YouTube's account screen. */
    suspend fun rememberPicker(): RememberResult {
        val service = GuardBridge.service
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return RememberResult.NEEDS_ANDROID_13
        if (service == null) return RememberResult.NOT_RUNNING
        val shot = withContext(Dispatchers.Main) { service.captureFingerprint() }
        return when {
            shot == null -> RememberResult.NO_CAPTURE
            ScreenFingerprint.isBlank(shot) -> RememberResult.BLANK
            else -> {
                pickerReference.save(shot, System.currentTimeMillis())
                RememberResult.SAVED
            }
        }
    }

    suspend fun forgetPicker() { pickerReference.clear() }

    /** What the guard last saw on YouTube's screen (/api/debug/youtube-screen). */
    fun youtubeScreen(): JsonElement = json.encodeToJsonElement(YouTubeScreenLog.Snapshot.serializer(), YouTubeScreenLog.snapshot)

    private companion object {
        /** As the config server writes its answers. */
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    }
}

data class PickerStatus(
    /** Last automatic choice on YouTube's account screen; 0 if it never happened. */
    val lastActionAt: Long = 0L,
    val lastAction: String = "",
    /** When the account screen's look was remembered; 0 if never. */
    val learnedAt: Long = 0L,
    /** Recognising it needs screenshots (Android 11) and pressing OK (Android 13). */
    val supported: Boolean = false,
)

enum class RememberResult { SAVED, NEEDS_ANDROID_13, NOT_RUNNING, NO_CAPTURE, BLANK }
